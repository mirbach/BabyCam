package com.babycam.rtc

import android.content.Context
import android.util.Log
import com.babycam.net.LanUtils
import com.babycam.net.Msg
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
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
 */
class CameraStreamer(ctx: Context) {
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

    init {
        val enumerator = Camera2Enumerator(ctx)
        val names = enumerator.deviceNames
        val name = names.firstOrNull { enumerator.isBackFacing(it) } ?: names.firstOrNull()
            ?: throw IllegalStateException("No camera found on this device")
        capturer = enumerator.createCapturer(name, null)
        capturer.initialize(surfaceHelper, ctx.applicationContext, videoSource.capturerObserver)
        capturer.startCapture(1280, 720, 30)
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
                video.sender.limitBitrate(2_500_000)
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

    fun switchCamera() {
        capturer.switchCamera(null)
    }

    fun close() {
        scope.launch {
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

    private fun RtpSender.limitBitrate(bps: Int) {
        runCatching {
            val p = parameters
            p.encodings.forEach { it.maxBitrateBps = bps }
            setParameters(p)
        }
    }

    private companion object {
        const val TAG = "BabyCamStreamer"
        const val STREAM_ID = "babycam"
    }
}
