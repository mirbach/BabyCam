package com.babycam.rtc

import android.content.Context
import android.util.Log
import com.babycam.L10n
import com.babycam.R
import com.babycam.net.LanUtils
import com.babycam.net.Msg
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.RtpParameters
import org.webrtc.RtpSender
import org.webrtc.RtpTransceiver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import java.util.concurrent.Executors

/**
 * Captures camera + microphone once and sends them to every authenticated viewer
 * (one send-only PeerConnection per viewer). Needs no on-screen preview, so it keeps
 * running with the screen off.
 *
 * If the camera is lost (another app takes it, an error, a freeze), capture is restarted with
 * backoff and [onProblem] reports a short text for the UI; it is called with null once frames flow again.
 */
class CameraStreamer(ctx: Context, private val onProblem: (String?) -> Unit = {}) {
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "BabyCamStreamer") }
    private val scope = CoroutineScope(SupervisorJob() + executor.asCoroutineDispatcher())
    private val factory = Rtc.factory

    private val surfaceHelper = SurfaceTextureHelper.create("BabyCamCapture", Rtc.eglBase.eglBaseContext)
    private val videoSource: VideoSource = factory.createVideoSource(false)
    private val capturer: CameraVideoCapturer
    val videoTrack: VideoTrack
    private val audioSource: AudioSource
    private val audioTrack: AudioTrack

    private class Peer(val pc: PeerConnection) {
        var remoteSet = false
        val pendingIce = ArrayList<IceCandidate>()
    }

    private val peers = HashMap<String, Peer>() // only touched on [executor]

    // Capture recovery state, only touched on [executor].
    @Volatile private var closing = false
    private var restartJob: Job? = null
    private var restartDelayMs = RESTART_MIN_MS

    private val cameraEvents = object : CameraVideoCapturer.CameraEventsHandler {
        override fun onCameraError(error: String?) = scheduleRestart(L10n.str(R.string.problem_camera_error))
        override fun onCameraDisconnected() = scheduleRestart(L10n.str(R.string.problem_camera_in_use))
        override fun onCameraFreezed(error: String?) = scheduleRestart(L10n.str(R.string.problem_camera_frozen))
        override fun onCameraOpening(cameraName: String?) {}
        override fun onFirstFrameAvailable() {
            scope.launch {
                restartDelayMs = RESTART_MIN_MS
                onProblem(null)
            }
        }
        override fun onCameraClosed() {}
    }

    init {
        val enumerator = Camera2Enumerator(ctx)
        val names = enumerator.deviceNames
        val name = names.firstOrNull { enumerator.isBackFacing(it) } ?: names.firstOrNull()
            ?: throw IllegalStateException(L10n.str(R.string.err_no_camera))
        capturer = enumerator.createCapturer(name, cameraEvents)
        capturer.initialize(surfaceHelper, ctx.applicationContext, videoSource.capturerObserver)
        capturer.startCapture(WIDTH, HEIGHT, FPS)
        videoTrack = factory.createVideoTrack("babycam-video", videoSource)

        val audioConstraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "false"))
            mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "false"))
            mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googHighpassFilter", "true"))
        }
        audioSource = factory.createAudioSource(audioConstraints)
        audioTrack = factory.createAudioTrack("babycam-audio", audioSource)
    }

    /** Creates a fresh PeerConnection for [viewerId] and sends it an offer via [send]. */
    fun addViewer(viewerId: String, send: (Msg) -> Unit) {
        scope.launch {
            peers.remove(viewerId)?.pc?.dispose()
            val pc = factory.createPeerConnection(Rtc.rtcConfig(), object : PcObserver() {
                override fun onIceCandidate(candidate: IceCandidate) {
                    if (LanUtils.isLanCandidate(candidate.sdp)) send(Rtc.iceMsg(candidate))
                }
                override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                    Log.i(TAG, "viewer $viewerId ICE $state")
                }
            }) ?: return@launch
            peers[viewerId] = Peer(pc)
            try {
                val init = { RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY, listOf(STREAM_ID)) }
                val video = pc.addTransceiver(videoTrack, init())
                video.sender.tuneForMonitoring()
                pc.addTransceiver(audioTrack, init())
                val offer = pc.awaitCreateOffer()
                pc.awaitSetLocal(offer)
                send(Msg(t = Msg.OFFER, sdp = offer.description))
            } catch (e: Exception) {
                Log.w(TAG, "offer failed", e)
            }
        }
    }

    fun onSignal(viewerId: String, m: Msg) {
        scope.launch {
            val peer = peers[viewerId] ?: return@launch
            try {
                when (m.t) {
                    Msg.ANSWER -> {
                        val sdp = m.sdp ?: return@launch
                        peer.pc.awaitSetRemote(SessionDescription(SessionDescription.Type.ANSWER, sdp))
                        peer.remoteSet = true
                        peer.pendingIce.forEach { peer.pc.addIceCandidate(it) }
                        peer.pendingIce.clear()
                    }
                    Msg.ICE -> {
                        val c = Rtc.iceFrom(m) ?: return@launch
                        if (peer.remoteSet) peer.pc.addIceCandidate(c) else peer.pendingIce += c
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "signal ${m.t} failed", e)
            }
        }
    }

    fun removeViewer(viewerId: String) {
        scope.launch { peers.remove(viewerId)?.pc?.dispose() }
    }

    /** Restarts capture after a camera problem, with backoff (2 s doubling to 30 s). */
    private fun scheduleRestart(problem: String) {
        scope.launch {
            if (closing) return@launch
            onProblem(problem)
            if (restartJob?.isActive == true) return@launch
            restartJob = scope.launch {
                delay(restartDelayMs)
                restartDelayMs = (restartDelayMs * 2).coerceAtMost(RESTART_MAX_MS)
                if (closing) return@launch
                Log.i(TAG, "restarting capture")
                runCatching { capturer.stopCapture() }
                runCatching { capturer.startCapture(WIDTH, HEIGHT, FPS) }
                    .onFailure { scheduleRestart(L10n.str(R.string.problem_camera_restart_failed)) }
            }
        }
    }

    /** Called after the camera was switched, e.g. so movement detection starts over. */
    @Volatile
    var onCameraSwitched: (() -> Unit)? = null

    fun switchCamera() {
        capturer.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
            override fun onCameraSwitchDone(isFrontCamera: Boolean) {
                onCameraSwitched?.invoke()
            }
            override fun onCameraSwitchError(errorDescription: String?) {}
        })
    }

    fun close() {
        closing = true
        scope.launch {
            restartJob?.cancel()
            peers.values.forEach { runCatching { it.pc.dispose() } }
            peers.clear()
            runCatching { capturer.stopCapture() }
            runCatching { capturer.dispose() }
            runCatching { videoTrack.dispose() }
            runCatching { audioTrack.dispose() }
            runCatching { videoSource.dispose() }
            runCatching { audioSource.dispose() }
            runCatching { surfaceHelper.dispose() }
        }.invokeOnCompletion {
            scope.cancel()
            executor.shutdown()
        }
    }

    /**
     * A sleeping baby barely moves: 15 fps at a capped bitrate looks the same and keeps the phone
     * much cooler overnight. Under bandwidth pressure, drop frames rather than resolution.
     */
    private fun RtpSender.tuneForMonitoring() {
        runCatching {
            val p = parameters
            p.encodings.forEach {
                it.maxBitrateBps = MAX_BITRATE_BPS
                it.maxFramerate = FPS
            }
            p.degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_RESOLUTION
            setParameters(p)
        }
    }

    private companion object {
        const val TAG = "BabyCamStreamer"
        const val STREAM_ID = "babycam"
        const val WIDTH = 1280
        const val HEIGHT = 720
        const val FPS = 15
        const val MAX_BITRATE_BPS = 1_200_000
        const val RESTART_MIN_MS = 2_000L
        const val RESTART_MAX_MS = 30_000L
    }
}
