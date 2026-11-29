package com.babycam.rtc

import android.util.Log
import com.babycam.L10n
import com.babycam.R
import com.babycam.net.LanUtils
import com.babycam.net.Msg
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.webrtc.AudioTrack
import org.webrtc.IceCandidate
import org.webrtc.PeerConnection
import org.webrtc.RtpTransceiver
import org.webrtc.SessionDescription
import org.webrtc.VideoSink
import org.webrtc.VideoTrack
import java.util.concurrent.Executors

/** Receive-only WebRTC session on the viewer phone. */
class ViewerSession(
    private val sink: VideoSink,
    private val send: (Msg) -> Unit,
    private val listener: Listener,
    initiallyMuted: Boolean,
) {
    interface Listener {
        fun onConnected()
        fun onFailed(reason: String)
        fun onAudioLevel(level: Float)
        /** True when video frames stopped arriving although the connection is up; false once they resume. */
        fun onVideoStalled(stalled: Boolean) {}
    }

    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "BabyCamViewer") }
    private val scope = CoroutineScope(SupervisorJob() + executor.asCoroutineDispatcher())

    private var pc: PeerConnection? = null
    private var remoteSet = false
    private val pendingIce = ArrayList<IceCandidate>()
    private var remoteVideo: VideoTrack? = null
    private var remoteAudio: AudioTrack? = null
    private var muted = initiallyMuted
    private var disconnectJob: Job? = null
    private var connected = false

    // Frozen-video detection, only touched on [executor].
    private var lastFramesDecoded = -1L
    private var lastFrameProgressAt = 0L
    private var stalled = false

    private val observer = object : PcObserver() {
        override fun onIceCandidate(candidate: IceCandidate) {
            if (LanUtils.isLanCandidate(candidate.sdp)) send(Rtc.iceMsg(candidate))
        }

        override fun onTrack(transceiver: RtpTransceiver) {
            val track = transceiver.receiver.track()
            scope.launch {
                when (track) {
                    is VideoTrack -> {
                        remoteVideo = track
                        track.addSink(sink)
                    }
                    is AudioTrack -> {
                        remoteAudio = track
                        track.setVolume(if (muted) 0.0 else 1.0)
                    }
                }
            }
        }

        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
            scope.launch { handleIce(state) }
        }
    }

    init {
        scope.launch {
            pc = Rtc.factory.createPeerConnection(Rtc.rtcConfig(), observer)
            if (pc == null) listener.onFailed(L10n.str(R.string.rtc_create_failed))
        }
        // Without this, a network that lets TCP through but blocks UDP between devices only fails
        // after WebRTC's own ICE timeout (about 30 s), with a vague message.
        scope.launch {
            delay(NEGOTIATION_TIMEOUT_MS)
            if (!connected) {
                listener.onFailed(L10n.str(R.string.rtc_blocked))
            }
        }
        scope.launch {
            while (isActive) {
                delay(400)
                val p = pc ?: continue
                p.getStats { report ->
                    val inbound = report.statsMap.values.filter { it.type == "inbound-rtp" }
                    val level = inbound.firstOrNull { it.members["kind"] == "audio" }
                        ?.members?.get("audioLevel") as? Number
                    if (level != null) listener.onAudioLevel(level.toFloat())
                    val frames = (inbound.firstOrNull { it.members["kind"] == "video" }
                        ?.members?.get("framesDecoded") as? Number)?.toLong()
                    if (frames != null) scope.launch { checkFrames(frames) }
                }
            }
        }
    }

    /** Flags frozen video: connected, frames were flowing, and none decoded for [STALL_MS]. */
    private fun checkFrames(frames: Long) {
        val now = System.currentTimeMillis()
        if (frames != lastFramesDecoded) {
            val wasFlowing = lastFramesDecoded >= 0
            lastFramesDecoded = frames
            lastFrameProgressAt = now
            if (stalled && wasFlowing) {
                stalled = false
                listener.onVideoStalled(false)
            }
            return
        }
        if (!stalled && connected && frames > 0 && now - lastFrameProgressAt > STALL_MS) {
            stalled = true
            listener.onVideoStalled(true)
        }
    }

    private fun handleIce(state: PeerConnection.IceConnectionState) {
        Log.i(TAG, "ICE $state")
        when (state) {
            PeerConnection.IceConnectionState.CONNECTED,
            PeerConnection.IceConnectionState.COMPLETED -> {
                disconnectJob?.cancel()
                connected = true
                listener.onConnected()
            }
            PeerConnection.IceConnectionState.DISCONNECTED -> {
                disconnectJob?.cancel()
                disconnectJob = scope.launch {
                    delay(7000)
                    listener.onFailed(L10n.str(R.string.rtc_lost))
                }
            }
            PeerConnection.IceConnectionState.FAILED -> listener.onFailed(L10n.str(R.string.rtc_failed))
            else -> Unit
        }
    }

    fun onSignal(m: Msg) {
        scope.launch {
            val p = pc ?: return@launch
            try {
                when (m.t) {
                    Msg.OFFER -> {
                        val sdp = m.sdp ?: return@launch
                        p.awaitSetRemote(SessionDescription(SessionDescription.Type.OFFER, sdp))
                        remoteSet = true
                        pendingIce.forEach { p.addIceCandidate(it) }
                        pendingIce.clear()
                        val answer = p.awaitCreateAnswer()
                        p.awaitSetLocal(answer)
                        send(Msg(t = Msg.ANSWER, sdp = answer.description))
                    }
                    Msg.ICE -> {
                        val c = Rtc.iceFrom(m) ?: return@launch
                        if (remoteSet) p.addIceCandidate(c) else pendingIce += c
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "signal ${m.t} failed", e)
                listener.onFailed(L10n.str(R.string.rtc_negotiation_failed))
            }
        }
    }

    fun setMuted(value: Boolean) {
        scope.launch {
            muted = value
            remoteAudio?.setVolume(if (value) 0.0 else 1.0)
        }
    }

    fun close() {
        scope.launch {
            disconnectJob?.cancel()
            runCatching { remoteVideo?.removeSink(sink) }
            remoteVideo = null
            remoteAudio = null
            runCatching { pc?.dispose() }
            pc = null
        }.invokeOnCompletion {
            scope.cancel()
            executor.shutdown()
        }
    }

    private companion object {
        const val TAG = "BabyCamViewer"
        const val NEGOTIATION_TIMEOUT_MS = 15_000L
        const val STALL_MS = 5_000L
    }
}
