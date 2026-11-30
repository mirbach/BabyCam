package com.babycam.rtc

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaRecorder
import com.babycam.net.LanUtils
import com.babycam.net.Msg
import kotlinx.coroutines.suspendCancellableCoroutine
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import org.webrtc.audio.JavaAudioDeviceModule
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Process-wide WebRTC setup shared by the camera and viewer roles. */
object Rtc {
    private const val ADAPTER_TYPE_CELLULAR = 1 shl 2
    private const val ADAPTER_TYPE_VPN = 1 shl 3

    val eglBase: EglBase by lazy { EglBase.create() }

    /**
     * Gets the microphone samples WebRTC records for the stream (camera side, only while a viewer is connected),
     * e.g. for the sound of motion clips. Called on WebRTC's recording thread.
     */
    @Volatile
    var recordedAudio: ((JavaAudioDeviceModule.AudioSamples) -> Unit)? = null

    @Volatile
    private var _factory: PeerConnectionFactory? = null
    val factory: PeerConnectionFactory get() = _factory ?: error("Rtc.init() not called")

    @Synchronized
    fun init(ctx: Context) {
        if (_factory != null) return
        val app = ctx.applicationContext
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(app).createInitializationOptions()
        )
        val adm = JavaAudioDeviceModule.builder(app)
            // Camera side: raw-ish microphone so quiet baby sounds are not filtered away.
            .setAudioSource(MediaRecorder.AudioSource.MIC)
            .setUseHardwareAcousticEchoCanceler(false)
            .setUseHardwareNoiseSuppressor(false)
            .setSamplesReadyCallback { samples -> recordedAudio?.invoke(samples) }
            // Viewer side: play as media through the loudspeaker.
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .createAudioDeviceModule()
        val options = PeerConnectionFactory.Options().apply {
            // Never use mobile data or VPN tunnels: LAN only.
            // Values mirror rtc::AdapterType (the Java constants are package-private).
            networkIgnoreMask = ADAPTER_TYPE_CELLULAR or ADAPTER_TYPE_VPN
        }
        _factory = PeerConnectionFactory.builder()
            .setOptions(options)
            .setAudioDeviceModule(adm)
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext))
            .createPeerConnectionFactory()
    }

    /** No STUN/TURN servers: only host (LAN) candidates are gathered. */
    fun rtcConfig(): PeerConnection.RTCConfiguration =
        PeerConnection.RTCConfiguration(emptyList<PeerConnection.IceServer>()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
        }

    fun iceMsg(c: IceCandidate) = Msg(t = Msg.ICE, sdp = c.sdp, mid = c.sdpMid, idx = c.sdpMLineIndex)

    /** Converts a received ICE message, dropping anything that is not on the LAN. */
    fun iceFrom(m: Msg): IceCandidate? {
        val sdp = m.sdp ?: return null
        if (!LanUtils.isLanCandidate(sdp)) return null
        return IceCandidate(m.mid ?: "0", m.idx ?: 0, sdp)
    }
}

/** No-op PeerConnection observer to override selectively. */
open class PcObserver : PeerConnection.Observer {
    override fun onSignalingChange(state: PeerConnection.SignalingState) {}
    override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {}
    override fun onIceConnectionReceivingChange(receiving: Boolean) {}
    override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {}
    override fun onIceCandidate(candidate: IceCandidate) {}
    override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}
    override fun onAddStream(stream: MediaStream) {}
    override fun onRemoveStream(stream: MediaStream) {}
    override fun onDataChannel(channel: DataChannel) {}
    override fun onRenegotiationNeeded() {}
    override fun onTrack(transceiver: RtpTransceiver) {}
}

private open class SdpAdapter : SdpObserver {
    override fun onCreateSuccess(desc: SessionDescription?) {}
    override fun onSetSuccess() {}
    override fun onCreateFailure(error: String?) {}
    override fun onSetFailure(error: String?) {}
}

suspend fun PeerConnection.awaitCreateOffer(c: MediaConstraints = MediaConstraints()): SessionDescription =
    suspendCancellableCoroutine { cont ->
        createOffer(object : SdpAdapter() {
            override fun onCreateSuccess(desc: SessionDescription?) {
                if (desc != null) cont.resume(desc) else cont.resumeWithException(IllegalStateException("empty offer"))
            }
            override fun onCreateFailure(error: String?) = cont.resumeWithException(IllegalStateException(error))
        }, c)
    }

suspend fun PeerConnection.awaitCreateAnswer(c: MediaConstraints = MediaConstraints()): SessionDescription =
    suspendCancellableCoroutine { cont ->
        createAnswer(object : SdpAdapter() {
            override fun onCreateSuccess(desc: SessionDescription?) {
                if (desc != null) cont.resume(desc) else cont.resumeWithException(IllegalStateException("empty answer"))
            }
            override fun onCreateFailure(error: String?) = cont.resumeWithException(IllegalStateException(error))
        }, c)
    }

suspend fun PeerConnection.awaitSetLocal(d: SessionDescription): Unit =
    suspendCancellableCoroutine { cont ->
        setLocalDescription(object : SdpAdapter() {
            override fun onSetSuccess() = cont.resume(Unit)
            override fun onSetFailure(error: String?) = cont.resumeWithException(IllegalStateException(error))
        }, d)
    }

suspend fun PeerConnection.awaitSetRemote(d: SessionDescription): Unit =
    suspendCancellableCoroutine { cont ->
        setRemoteDescription(object : SdpAdapter() {
            override fun onSetSuccess() = cont.resume(Unit)
            override fun onSetFailure(error: String?) = cont.resumeWithException(IllegalStateException(error))
        }, d)
    }

/** Lets the UI attach/detach a renderer while the stream keeps running in a service. */
class ProxyVideoSink : VideoSink {
    private var target: VideoSink? = null

    @Synchronized
    fun setTarget(t: VideoSink?) {
        target = t
    }

    @Synchronized
    override fun onFrame(frame: VideoFrame) {
        target?.onFrame(frame)
    }
}
