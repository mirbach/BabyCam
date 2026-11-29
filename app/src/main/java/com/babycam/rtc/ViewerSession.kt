package com.babycam.rtc

import android.util.Log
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
            if (pc == null) listener.onFailed("Could not create WebRTC connection")
        }
        scope.launch {
            while (isActive) {
                delay(400)
                val p = pc ?: continue
                p.getStats { report ->
                    val level = report.statsMap.values
                        .firstOrNull { it.type == "inbound-rtp" && it.members["kind"] == "audio" }
                        ?.members?.get("audioLevel") as? Number
                    if (level != null) listener.onAudioLevel(level.toFloat())
                }
            }
        }
    }

    private fun handleIce(state: PeerConnection.IceConnectionState) {
        Log.i(TAG, "ICE $state")
        when (state) {
            PeerConnection.IceConnectionState.CONNECTED,
            PeerConnection.IceConnectionState.COMPLETED -> {
                disconnectJob?.cancel()
                listener.onConnected()
            }
            PeerConnection.IceConnectionState.DISCONNECTED -> {
                disconnectJob?.cancel()
                disconnectJob = scope.launch {
                    delay(7000)
                    listener.onFailed("Connection to camera lost")
                }
            }
            PeerConnection.IceConnectionState.FAILED -> listener.onFailed("Connection to camera failed")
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
                listener.onFailed("Negotiation failed")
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
    }
}
