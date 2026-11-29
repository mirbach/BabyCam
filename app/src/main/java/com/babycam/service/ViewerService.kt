package com.babycam.service

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import com.babycam.net.Discovery
import com.babycam.net.Msg
import com.babycam.net.SignalingClient
import com.babycam.net.ViewerHandshake
import com.babycam.pairing.Crypto
import com.babycam.pairing.PairingPayload
import com.babycam.pairing.PairingStore
import com.babycam.pairing.Peer
import com.babycam.rtc.ProxyVideoSink
import com.babycam.rtc.Rtc
import com.babycam.rtc.ViewerSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * Viewer role. Foreground service (mediaPlayback) so sound keeps playing with the phone locked.
 * Connects to a camera, authenticates, receives the WebRTC stream and reconnects automatically.
 */
class ViewerService : Service() {

    enum class Status { IDLE, CONNECTING, SEARCHING, AUTHENTICATING, NEGOTIATING, STREAMING, RECONNECTING, ERROR }

    data class State(
        val active: Boolean = false,
        val cameraId: String? = null,
        val cameraName: String? = null,
        val status: Status = Status.IDLE,
        val message: String? = null,
        val audioLevel: Float = 0f,
        val muted: Boolean = false,
        /** Camera phone battery in percent; null until the camera reports it (older cameras never do). */
        val cameraBattery: Int? = null,
        val cameraCharging: Boolean = false,
    )

    companion object {
        private const val TAG = "BabyCamViewerSvc"
        private const val NOTIF_ID = 2
        private const val ACTION_STOP = "com.babycam.action.STOP_VIEWER"
        private const val EXTRA_CAMERA_ID = "camera_id"
        private const val EXTRA_PAIR = "pair_payload"

        private val _state = MutableStateFlow(State())
        val state: StateFlow<State> = _state.asStateFlow()

        /** The watch screen attaches its renderer here. */
        val videoSink = ProxyVideoSink()

        @Volatile
        private var instance: ViewerService? = null

        fun watch(ctx: Context, cameraId: String) {
            _state.value = State(
                active = true, cameraId = cameraId, cameraName = PairingStore.camera(cameraId)?.name,
                status = Status.CONNECTING, muted = _state.value.muted,
            )
            ctx.startForegroundService(Intent(ctx, ViewerService::class.java).putExtra(EXTRA_CAMERA_ID, cameraId))
        }

        fun pair(ctx: Context, rawQr: String) {
            _state.value = State(active = true, status = Status.CONNECTING, muted = _state.value.muted)
            ctx.startForegroundService(Intent(ctx, ViewerService::class.java).putExtra(EXTRA_PAIR, rawQr))
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, ViewerService::class.java))
        }

        fun setMuted(muted: Boolean) {
            _state.update { it.copy(muted = muted) }
            instance?.session?.setMuted(muted)
        }
    }

    private class FatalError(message: String) : Exception(message)

    private class Target(val cameraId: String, var payload: PairingPayload?)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private val locks by lazy { StreamLocks(this, "BabyCam:viewer") }

    @Volatile
    private var session: ViewerSession? = null

    @Volatile
    private var streamedThisRound = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            startForeground(NOTIF_ID, notification("Connecting…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } catch (e: Exception) {
            Log.e(TAG, "startForeground failed", e)
            fatal("Could not start viewer: ${e.message}")
            return START_NOT_STICKY
        }

        val pairRaw = intent?.getStringExtra(EXTRA_PAIR)
        val cameraId = intent?.getStringExtra(EXTRA_CAMERA_ID)
        val target = when {
            pairRaw != null -> PairingPayload.parse(pairRaw).fold(
                onSuccess = { Target(it.id, it) },
                onFailure = { fatal(it.message ?: "Invalid QR code"); return START_NOT_STICKY },
            )
            cameraId != null -> Target(cameraId, null)
            else -> { stopSelf(); return START_NOT_STICKY }
        }

        instance = this
        Rtc.init(applicationContext)
        locks.acquire()
        _state.update {
            it.copy(
                active = true, cameraId = target.cameraId, status = Status.CONNECTING, message = null,
                cameraName = PairingStore.camera(target.cameraId)?.name ?: target.payload?.name,
            )
        }
        startLoop(target)
        return START_NOT_STICKY
    }

    private fun startLoop(target: Target) {
        job?.cancel()
        job = scope.launch {
            var backoff = 1000L
            while (isActive) {
                streamedThisRound = false
                try {
                    runOnce(target)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: FatalError) {
                    fatal(e.message ?: "Error")
                    return@launch
                } catch (e: Exception) {
                    Log.w(TAG, "connection ended", e)
                    _state.update { it.copy(message = e.message) }
                }
                if (streamedThisRound) backoff = 1000L
                setStatus(Status.RECONNECTING, "Camera unavailable – retrying in ${backoff / 1000}s")
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(15_000L)
            }
        }
    }

    /** One connection attempt; returns when the connection ends. */
    private suspend fun runOnce(target: Target) {
        val pairing = target.payload
        val key: ByteArray
        val addresses = ArrayList<Pair<String, Int>>()
        if (pairing != null) {
            key = pairing.secret()
            addresses += pairing.ip to pairing.port
        } else {
            val peer = PairingStore.camera(target.cameraId)
                ?: throw FatalError("This camera is not paired any more. Scan its QR code again.")
            key = peer.keyBytes
            if (peer.ip != null && peer.port != null) addresses += peer.ip to peer.port
        }

        setStatus(Status.CONNECTING, null)
        var ws: SignalingClient? = null
        var addr: Pair<String, Int>? = null
        for (a in addresses) {
            val c = SignalingClient(a.first, a.second)
            if (c.open(3000)) { ws = c; addr = a; break }
        }
        if (ws == null && pairing == null) {
            setStatus(Status.SEARCHING, "Looking for the camera on your network…")
            Discovery.find(this, target.cameraId, 5000)?.let { a ->
                val c = SignalingClient(a.first, a.second)
                if (c.open(3000)) { ws = c; addr = a }
            }
        }
        val client = ws ?: throw IOException("Camera not reachable. Is it running and on the same Wi-Fi?")
        val address = addr!!

        var viewerSession: ViewerSession? = null
        try {
            setStatus(Status.AUTHENTICATING, null)
            val hs = ViewerHandshake(PairingStore.deviceId, PairingStore.deviceName, target.cameraId, key, pairing != null)
            client.sendSafe(hs.hello().encode())
            val challenge = client.receiveMsg()
            if (challenge.t == Msg.ERR) throw FatalError(errorText(challenge.reason, pairing != null))
            val res = hs.onChallenge(challenge) ?: throw FatalError(
                if (pairing != null) "Pairing failed: this QR code is outdated. Scan the code currently shown on the camera."
                else "The camera could not prove its identity. Unpair and pair it again."
            )
            client.sendSafe(res.auth.encode())
            val ok = client.receiveMsg()
            if (ok.t != Msg.OK) throw FatalError(errorText(ok.reason, pairing != null))

            if (pairing != null) {
                PairingStore.upsertCamera(Peer(target.cameraId, res.cameraName, Crypto.b64(res.longKey), address.first, address.second))
                target.payload = null // later reconnects use the stored key
            } else {
                PairingStore.updateCameraAddress(target.cameraId, address.first, address.second, res.cameraName)
            }
            _state.update { it.copy(cameraName = res.cameraName) }
            setStatus(Status.NEGOTIATING, null)

            val channel = res.channel
            viewerSession = ViewerSession(
                sink = videoSink,
                send = { m -> client.sendSafe(channel.seal(m.encode())) },
                listener = object : ViewerSession.Listener {
                    override fun onConnected() {
                        streamedThisRound = true
                        setStatus(Status.STREAMING, null)
                    }
                    override fun onFailed(reason: String) {
                        _state.update { it.copy(message = reason) }
                        runCatching { client.close() }
                    }
                    override fun onAudioLevel(level: Float) {
                        _state.update { it.copy(audioLevel = level) }
                    }
                },
                initiallyMuted = _state.value.muted,
            )
            session = viewerSession

            for (raw in client.incoming) {
                val body = channel.open(raw) ?: throw IOException("Rejected unauthenticated message")
                val m = Msg.decode(body) ?: continue
                if (m.t == Msg.BYE) break
                if (m.t == Msg.BATTERY) {
                    val level = m.lvl ?: continue
                    _state.update { it.copy(cameraBattery = level.coerceIn(0, 100), cameraCharging = m.chg == true) }
                    continue
                }
                viewerSession.onSignal(m)
            }
        } finally {
            session = null
            viewerSession?.close()
            runCatching { client.close() }
            // Don't show a stale battery level while reconnecting.
            _state.update { it.copy(audioLevel = 0f, cameraBattery = null, cameraCharging = false) }
        }
    }

    private fun errorText(reason: String?, pairing: Boolean) = when (reason) {
        Msg.ERR_UNKNOWN -> "The camera does not know this phone any more. Pair it again by scanning its QR code."
        Msg.ERR_AUTH -> if (pairing) "Pairing failed: this QR code is outdated. Scan the current code." else "Authentication failed. Pair the camera again."
        else -> "The camera refused the connection (${reason ?: "unknown"})."
    }

    private fun setStatus(s: Status, message: String?) {
        _state.update { it.copy(status = s, message = message) }
        val text = when (s) {
            Status.STREAMING -> "Watching ${_state.value.cameraName ?: "camera"}"
            Status.RECONNECTING -> "Connection lost – reconnecting"
            else -> "Connecting…"
        }
        Notifications.update(this, NOTIF_ID, notification(text))
    }

    private fun fatal(message: String) {
        _state.update { it.copy(active = false, status = Status.ERROR, message = message, audioLevel = 0f) }
        stopSelf()
    }

    private fun notification(text: String) = Notifications.build(
        this, "BabyCam viewer", text,
        PendingIntent.getService(
            this, 2, Intent(this, ViewerService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        ),
    )

    override fun onDestroy() {
        instance = null
        job?.cancel()
        scope.cancel()
        session?.close()
        session = null
        locks.release()
        _state.update {
            if (it.status == Status.ERROR) it.copy(active = false)
            else it.copy(active = false, status = Status.IDLE, message = null, audioLevel = 0f)
        }
        super.onDestroy()
    }
}
