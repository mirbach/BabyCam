package com.babycam.service

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import com.babycam.L10n
import com.babycam.R
import com.babycam.motion.MotionConfig
import com.babycam.motion.RemoteClips
import com.babycam.net.Discovery
import com.babycam.net.Msg
import com.babycam.net.PROTOCOL_VERSION
import com.babycam.net.SignalingClient
import com.babycam.net.ViewerHandshake
import com.babycam.pairing.Crypto
import com.babycam.pairing.InvalidQrException
import com.babycam.pairing.PairingPayload
import com.babycam.pairing.PairingStore
import com.babycam.pairing.Peer
import com.babycam.rtc.ProxyVideoSink
import com.babycam.rtc.Rtc
import com.babycam.rtc.ViewerSession
import com.babycam.text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/**
 * Viewer role. Foreground service (mediaPlayback) so sound keeps playing with the phone locked.
 * Connects to a camera, authenticates, receives the WebRTC stream and reconnects automatically.
 * Sounds an alert when the camera has been unreachable or the picture frozen for a while.
 */
class ViewerService : Service() {

    enum class Status { IDLE, CONNECTING, SEARCHING, AUTHENTICATING, APPROVAL, NEGOTIATING, STREAMING, RECONNECTING, ERROR }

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
        /** Connected, but no new video frames for a few seconds. */
        val videoStalled: Boolean = false,
        /** A problem the camera phone reported, e.g. its microphone is taken by a call. */
        val cameraProblem: String? = null,
        /** While pairing waits for approval on the camera: the code both phones show. */
        val pairCode: String? = null,
        /** Movement at the camera right now. */
        val motion: Boolean = false,
        /** The camera's movement settings; null until it sends them (older cameras never do). */
        val cameraMotion: MotionConfig? = null,
    )

    companion object {
        private const val TAG = "BabyCamViewerSvc"
        private const val NOTIF_ID = 2
        private const val ALERT_ID = 3
        private const val PROBLEM_ALERT_ID = 4
        private const val MOTION_ID = 6
        private const val ACTION_STOP = "com.babycam.action.STOP_VIEWER"
        private const val EXTRA_CAMERA_ID = "camera_id"
        private const val EXTRA_PAIR = "pair_payload"

        private const val OPEN_TIMEOUT_MS = 3000L
        /** Longer than the camera's own approval timeout, so its "denied" arrives first. */
        private const val APPROVAL_TIMEOUT_MS = 75_000L
        private const val SEARCH_TIMEOUT_MS = 5000L
        private const val MAX_BACKOFF_MS = 15_000L
        private const val MAX_BACKOFF_NO_WIFI_MS = 30_000L
        /** How long the monitor may be down (or the picture frozen) before the alert sounds. */
        private const val ALERT_AFTER_MS = 30_000L
        /** Same, before the first picture arrived: the alert also sounds when it never connected at all. */
        private const val FIRST_CONNECT_ALERT_AFTER_MS = 60_000L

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
            WatchMarker.clear(ctx)
            ctx.stopService(Intent(ctx, ViewerService::class.java))
        }

        /**
         * Called when the app's screen opens: if the viewer was watching but its process was killed
         * and not restarted, say so loudly instead of leaving the parent with a silent monitor.
         */
        fun warnIfKilled(ctx: Context) {
            if (instance != null || WatchMarker.get(ctx) == null) return
            WatchMarker.clear(ctx)
            Notifications.alert(ctx, ALERT_ID, L10n.str(R.string.viewer_stopped_title), L10n.str(R.string.viewer_stopped_text))
        }

        /** Changes the movement settings of the connected camera. */
        fun setCameraMotion(cfg: MotionConfig) {
            instance?.cameraSend?.invoke(Msg(t = Msg.MOTION_CFG, cfg = cfg.sanitized()))
        }

        fun setMuted(muted: Boolean) {
            _state.update { it.copy(muted = muted) }
            instance?.session?.setMuted(muted)
        }
    }

    private class FatalError(message: String) : Exception(message)

    /** A different BabyCam camera answered at this address, so the address is stale. */
    private class WrongCamera : Exception("A different camera answered at the old address")

    private class Target(val cameraId: String, var payload: PairingPayload?)

    private class Connected(val client: SignalingClient, val address: Pair<String, Int>, val res: ViewerHandshake.Result)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private var watchdog: Job? = null
    private val locks by lazy { StreamLocks(this, "BabyCam:viewer") }

    /** Wakes the retry loop early when Wi-Fi comes back. */
    private val retryNow = Channel<Unit>(Channel.CONFLATED)
    private val network by lazy {
        LanNetworkWatcher(this) {
            if (instance != null && _state.value.status != Status.STREAMING) retryNow.trySend(Unit)
        }
    }

    @Volatile
    private var session: ViewerSession? = null

    @Volatile
    private var streamedThisRound = false

    /** Sends a sealed message to the camera while connected. */
    @Volatile
    private var cameraSend: ((Msg) -> Unit)? = null

    /** Start of the newest movement already reported (camera clock); 0 = none yet on this run. Main thread. */
    private var lastMotionTs = 0L

    /** Why the last stream ended, shown while retrying (e.g. the network blocks direct connections). */
    @Volatile
    private var lastFailure: String? = null

    // Alert bookkeeping, only touched on the main thread.
    private var everStreamed = false
    private var troubleSince = 0L
    private var alertShown = false
    private var alertedProblem: String? = null

    /** The camera this service is working on; alerts stay quiet while it is still being paired. */
    @Volatile
    private var target: Target? = null

    /** Bumped for every new connection loop, so a cancelled old loop cannot touch the new one's state. */
    @Volatile
    private var round = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        // A null intent means the system restarted us after killing the process: resume the camera we watched.
        val restarted = intent == null
        val resumeId = if (restarted) WatchMarker.get(this) else null
        if (restarted && resumeId == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            startForeground(NOTIF_ID, notification(L10n.str(R.string.notif_connecting)), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } catch (e: Exception) {
            Log.e(TAG, "startForeground failed", e)
            if (restarted) {
                // Android 12+ may refuse a foreground service started from the background.
                WatchMarker.clear(this)
                Notifications.alert(this, ALERT_ID, L10n.str(R.string.viewer_stopped_title), L10n.str(R.string.viewer_stopped_text))
                stopSelf()
            } else {
                fatal(L10n.str(R.string.err_viewer_start, e.message.orEmpty()))
            }
            return START_NOT_STICKY
        }

        val pairRaw = intent?.getStringExtra(EXTRA_PAIR)
        val cameraId = intent?.getStringExtra(EXTRA_CAMERA_ID) ?: resumeId
        val target = when {
            pairRaw != null -> PairingPayload.parse(pairRaw).fold(
                onSuccess = { Target(it.id, it) },
                onFailure = {
                    fatal(L10n.str((it as? InvalidQrException)?.reason?.text ?: R.string.qr_unreadable))
                    return START_NOT_STICKY
                },
            )
            cameraId != null -> Target(cameraId, null)
            else -> { stopSelf(); return START_NOT_STICKY }
        }

        instance = this
        this.target = target
        // Remember a paired camera so a killed viewer can come back; a pairing is remembered once it succeeds.
        if (target.payload == null) WatchMarker.set(this, target.cameraId) else WatchMarker.clear(this)
        Rtc.init(applicationContext)
        locks.acquire()
        network.start()
        _state.update {
            it.copy(
                active = true, cameraId = target.cameraId, status = Status.CONNECTING, message = null,
                cameraName = PairingStore.camera(target.cameraId)?.name ?: target.payload?.name,
                videoStalled = false, cameraProblem = null,
            )
        }
        everStreamed = false
        lastMotionTs = 0L
        clearAlerts()
        startWatchdog()
        startLoop(target)
        // Sticky: if the system kills the process, it restarts the service with a null intent.
        return START_STICKY
    }

    private fun startLoop(target: Target) {
        job?.cancel()
        val myRound = ++round
        job = scope.launch {
            var backoff = 1000L
            while (isActive) {
                streamedThisRound = false
                lastFailure = null
                try {
                    runOnce(target, myRound)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: FatalError) {
                    fatal(e.message ?: L10n.str(R.string.error))
                    return@launch
                } catch (e: Exception) {
                    Log.w(TAG, "connection ended", e)
                    _state.update { it.copy(message = e.message) }
                }
                if (streamedThisRound) backoff = 1000L
                val wifi = network.hasLan
                val seconds = (backoff / 1000).toInt()
                setStatus(
                    Status.RECONNECTING,
                    when {
                        !wifi -> L10n.str(R.string.viewer_waiting_wifi)
                        VpnWatcher.active.value -> L10n.str(R.string.viewer_vpn)
                        lastFailure != null -> L10n.str(R.string.viewer_failure_retry, lastFailure!!.trimEnd('.'), seconds)
                        else -> L10n.str(R.string.viewer_unavailable_retry, seconds)
                    },
                )
                // Sleep for the backoff, but retry at once when a Wi-Fi network appears or changes.
                while (retryNow.tryReceive().isSuccess) Unit
                withTimeoutOrNull(backoff) { retryNow.receive() }
                backoff = (backoff * 2).coerceAtMost(if (wifi) MAX_BACKOFF_MS else MAX_BACKOFF_NO_WIFI_MS)
            }
        }
    }

    /**
     * Opens the signaling socket to [address] and runs the handshake.
     * Returns null when nothing answers there, or when a different camera answers (stale address).
     */
    private suspend fun tryAddress(address: Pair<String, Int>, target: Target, key: ByteArray, pairing: Boolean): Connected? {
        setStatus(Status.CONNECTING, null)
        val where = "${address.first}:${address.second}"
        val wifiFactory = network.current?.socketFactory
        var client = SignalingClient(address.first, address.second, wifiFactory)
        if (client.open(OPEN_TIMEOUT_MS)) {
            Log.i(TAG, "signaling to $where opened (${if (wifiFactory != null) "bound to Wi-Fi" else "default network"})")
        } else {
            // A lockdown VPN refuses sockets bound to the Wi-Fi network; its own routing may still reach the LAN.
            if (wifiFactory == null || !VpnWatcher.active.value) return null
            Log.i(TAG, "Wi-Fi-bound signaling to $where failed with a VPN on, trying the default network")
            client = SignalingClient(address.first, address.second, null)
            if (!client.open(OPEN_TIMEOUT_MS)) return null
            Log.i(TAG, "signaling to $where opened through the default network (VPN)")
        }
        try {
            setStatus(Status.AUTHENTICATING, null)
            val hs = ViewerHandshake(PairingStore.deviceId, PairingStore.deviceName, target.cameraId, key, pairing)
            client.sendSafe(hs.hello().encode())
            val challenge = client.receiveMsg()
            if (challenge.t == Msg.ERR) {
                if (challenge.reason == Msg.ERR_WRONG_CAMERA) throw WrongCamera()
                throw FatalError(errorText(challenge.reason, pairing))
            }
            // An older camera answers with the old handshake, which this phone no longer accepts.
            if (challenge.t == Msg.CHALLENGE && challenge.v != PROTOCOL_VERSION) {
                throw FatalError(L10n.str(R.string.viewer_camera_outdated))
            }
            val res = hs.onChallenge(challenge) ?: throw FatalError(
                L10n.str(if (pairing) R.string.viewer_qr_outdated else R.string.viewer_identity_failed)
            )
            client.sendSafe(res.auth.encode())
            val ok = if (pairing) {
                // The person at the camera now has to allow this phone; both phones show the same code.
                _state.update { it.copy(pairCode = res.code) }
                setStatus(Status.APPROVAL, null)
                try {
                    client.receiveMsg(APPROVAL_TIMEOUT_MS)
                } finally {
                    _state.update { it.copy(pairCode = null) }
                }
            } else {
                client.receiveMsg()
            }
            if (ok.t != Msg.OK) throw FatalError(errorText(ok.reason, pairing))
            return Connected(client, address, res)
        } catch (e: WrongCamera) {
            Log.i(TAG, "${address.first}:${address.second} is a different camera now")
            runCatching { client.close() }
            return null
        } catch (e: Throwable) {
            runCatching { client.close() }
            throw e
        }
    }

    /** One connection attempt; returns when the connection ends. */
    private suspend fun runOnce(target: Target, myRound: Int) {
        val pairing = target.payload
        val key: ByteArray
        val addresses = ArrayList<Pair<String, Int>>()
        if (pairing != null) {
            key = pairing.secret()
            addresses += pairing.ip to pairing.port
        } else {
            val peer = PairingStore.camera(target.cameraId)
                ?: throw FatalError(L10n.str(R.string.viewer_not_paired))
            key = peer.keyBytes
            if (peer.ip != null && peer.port != null) addresses += peer.ip to peer.port
        }

        var conn: Connected? = null
        for (a in addresses) {
            conn = tryAddress(a, target, key, pairing != null)
            if (conn != null) break
        }
        if (conn == null) {
            // Also when pairing: the QR address can be wrong if the camera has several networks.
            setStatus(Status.SEARCHING, L10n.str(R.string.viewer_searching_network))
            val found = Discovery.find(this, target.cameraId, SEARCH_TIMEOUT_MS)
            if (found != null) conn = tryAddress(found, target, key, pairing != null)
        }
        val c = conn ?: throw IOException(L10n.str(R.string.viewer_not_reachable))
        val client = c.client
        val res = c.res

        var viewerSession: ViewerSession? = null
        try {
            if (pairing != null) {
                PairingStore.upsertCamera(Peer(target.cameraId, res.cameraName, Crypto.b64(res.longKey), c.address.first, c.address.second))
                target.payload = null // later reconnects use the stored key
                if (round == myRound) WatchMarker.set(this, target.cameraId)
            } else {
                PairingStore.updateCameraAddress(target.cameraId, c.address.first, c.address.second, res.cameraName)
            }
            _state.update { it.copy(cameraName = res.cameraName) }
            setStatus(Status.NEGOTIATING, null)

            val channel = res.channel
            // Seal and send under one lock: answer and ICE candidates come from different threads, and
            // the camera drops any sequence number that arrives out of order.
            val sendLock = Any()
            val sealed: (Msg) -> Unit = { m -> synchronized(sendLock) { client.sendSafe(channel.seal(m.encode())) } }
            if (round == myRound) {
                cameraSend = sealed
                RemoteClips.attach(this, target.cameraId, sealed)
            }
            viewerSession = ViewerSession(
                sink = videoSink,
                send = sealed,
                listener = object : ViewerSession.Listener {
                    override fun onConnected() {
                        if (round != myRound) return
                        streamedThisRound = true
                        scope.launch {
                            everStreamed = true
                            setStatus(Status.STREAMING, null)
                        }
                    }
                    override fun onFailed(reason: String) {
                        if (round != myRound) {
                            runCatching { client.close() }
                            return
                        }
                        lastFailure = reason
                        _state.update { it.copy(message = reason) }
                        runCatching { client.close() }
                    }
                    override fun onAudioLevel(level: Float) {
                        if (round != myRound) return
                        _state.update { it.copy(audioLevel = level) }
                    }
                    override fun onVideoStalled(stalled: Boolean) {
                        if (round != myRound) return
                        _state.update { it.copy(videoStalled = stalled) }
                    }
                },
                initiallyMuted = _state.value.muted,
            )
            if (round == myRound) session = viewerSession

            for (raw in client.incoming) {
                val body = channel.open(raw) ?: throw IOException("Rejected unauthenticated message")
                val m = Msg.decode(body) ?: continue
                when (m.t) {
                    Msg.BYE -> break
                    Msg.BATTERY -> {
                        if (round != myRound) continue
                        val level = m.lvl ?: continue
                        _state.update { it.copy(cameraBattery = level.coerceIn(0, 100), cameraCharging = m.chg == true) }
                    }
                    Msg.CAM_STATUS -> if (round == myRound) _state.update { it.copy(cameraProblem = m.reason?.take(120)) }
                    Msg.MOTION -> if (round == myRound) onMotion(m)
                    Msg.MOTION_CFG -> if (round == myRound) {
                        _state.update { it.copy(cameraMotion = m.cfg?.sanitized()) }
                        RemoteClips.markAvailable()
                    }
                    Msg.CLIP_LIST, Msg.CLIP_NEW, Msg.CLIP_THUMB, Msg.CLIP_DATA, Msg.CLIP_DEL ->
                        if (round == myRound) RemoteClips.onMessage(m)
                    else -> viewerSession.onSignal(m)
                }
            }
        } finally {
            // A cancelled old loop must not clear the session or state of the loop that replaced it.
            if (session === viewerSession) session = null
            viewerSession?.close()
            runCatching { client.close() }
            if (round == myRound) {
                cameraSend?.let { RemoteClips.detachIf(it) }
                cameraSend = null
                // Don't show a stale battery level while reconnecting.
                _state.update {
                    it.copy(
                        audioLevel = 0f, cameraBattery = null, cameraCharging = false, videoStalled = false, cameraProblem = null,
                        motion = false, cameraMotion = null,
                    )
                }
            }
        }
    }

    /**
     * Movement at the camera: shown over the picture while it lasts, and as one silent notification that is updated
     * for later movement. Movement from before this phone connected is reported once, when it reconnects after
     * missing it; the very first connection only learns where things stand.
     */
    private fun onMotion(m: Msg) {
        val ts = m.ts ?: return
        _state.update { it.copy(motion = m.on == true) }
        val firstReplay = m.rp == true && lastMotionTs == 0L
        if (ts <= lastMotionTs) return
        lastMotionTs = ts
        if (firstReplay) return
        val name = _state.value.cameraName ?: L10n.str(R.string.viewer_the_camera)
        val time = android.text.format.DateFormat.getTimeFormat(this).format(java.util.Date(ts))
        Notifications.motion(
            this, MOTION_ID,
            L10n.str(R.string.motion_notif_title, name),
            L10n.str(R.string.motion_notif_text, time),
        )
    }

    private fun errorText(reason: String?, pairing: Boolean) = when (reason) {
        Msg.ERR_UNKNOWN -> L10n.str(R.string.viewer_unknown_phone)
        Msg.ERR_AUTH -> L10n.str(if (pairing) R.string.viewer_auth_pairing else R.string.viewer_auth)
        Msg.ERR_PAIRING_CLOSED -> L10n.str(R.string.viewer_pairing_closed)
        Msg.ERR_DENIED -> L10n.str(R.string.viewer_pairing_denied)
        Msg.ERR_OLD_VERSION -> L10n.str(R.string.viewer_camera_newer)
        else -> L10n.str(R.string.viewer_refused, reason ?: L10n.str(R.string.unknown))
    }

    // ---- Alerts ----

    private fun startWatchdog() {
        watchdog?.cancel()
        troubleSince = 0L
        watchdog = scope.launch {
            while (isActive) {
                checkAlerts()
                delay(2000)
            }
        }
    }

    /**
     * Sounds an alert once the monitor has been down or frozen for [ALERT_AFTER_MS], or has not connected
     * at all for [FIRST_CONNECT_ALERT_AFTER_MS]; clears it on recovery. Quiet while a QR pairing is running.
     */
    private fun checkAlerts() {
        val st = _state.value
        val name = st.cameraName ?: L10n.str(R.string.viewer_the_camera)
        val trouble = st.status != Status.STREAMING || st.videoStalled
        val pairing = target?.payload != null
        val alertAfter = if (everStreamed) ALERT_AFTER_MS else FIRST_CONNECT_ALERT_AFTER_MS
        val now = SystemClock.elapsedRealtime()
        if (!trouble || pairing) {
            troubleSince = 0L
            if (alertShown) {
                Notifications.cancel(this, ALERT_ID)
                alertShown = false
            }
        } else {
            if (troubleSince == 0L) troubleSince = now
            if (!alertShown && now - troubleSince >= alertAfter) {
                alertShown = true
                val frozen = st.videoStalled && st.status == Status.STREAMING
                Notifications.alert(
                    this, ALERT_ID,
                    when {
                        frozen -> L10n.str(R.string.alert_frozen_title)
                        everStreamed -> L10n.str(R.string.alert_lost_title)
                        else -> L10n.str(R.string.alert_unreachable_title)
                    },
                    when {
                        frozen -> L10n.str(R.string.alert_frozen_text, name)
                        everStreamed -> L10n.str(R.string.alert_lost_text, name)
                        else -> L10n.str(R.string.alert_unreachable_text, name)
                    },
                )
            }
        }
        val problem = st.cameraProblem
        if (problem != alertedProblem) {
            alertedProblem = problem
            if (problem != null) Notifications.alert(
                this, PROBLEM_ALERT_ID, L10n.str(R.string.alert_problem_title),
                L10n.str(R.string.alert_problem_text, name, problem),
            )
            else Notifications.cancel(this, PROBLEM_ALERT_ID)
        }
    }

    private fun clearAlerts() {
        alertShown = false
        alertedProblem = null
        Notifications.cancel(this, ALERT_ID)
        Notifications.cancel(this, PROBLEM_ALERT_ID)
    }

    private fun setStatus(s: Status, message: String?) {
        _state.update { it.copy(status = s, message = message) }
        val text = when (s) {
            Status.STREAMING -> L10n.str(R.string.notif_watching, _state.value.cameraName ?: L10n.str(R.string.role_camera))
            Status.RECONNECTING -> L10n.str(R.string.notif_reconnecting)
            else -> L10n.str(R.string.notif_connecting)
        }
        Notifications.update(this, NOTIF_ID, notification(text))
    }

    private fun fatal(message: String) {
        // The monitor was working and now has stopped for good: that must not go unnoticed.
        if (everStreamed) Notifications.alert(this, ALERT_ID, L10n.str(R.string.viewer_stopped_title), message)
        everStreamed = false
        _state.update { it.copy(active = false, status = Status.ERROR, message = message, audioLevel = 0f) }
        stopSelf()
    }

    private fun notification(text: String) = Notifications.build(
        this, L10n.str(R.string.notif_viewer_title), text,
        PendingIntent.getService(
            this, 2, Intent(this, ViewerService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        ),
    )

    override fun onDestroy() {
        // Stopped on purpose (user, fatal error): nothing to resume. A killed process never gets here.
        WatchMarker.clear(this)
        instance = null
        target = null
        job?.cancel()
        watchdog?.cancel()
        scope.cancel()
        network.stop()
        session?.close()
        session = null
        locks.release()
        // Stopped on purpose (or after a fatal alert was posted): drop the "lost camera" alert.
        if (_state.value.status != Status.ERROR) clearAlerts() else Notifications.cancel(this, PROBLEM_ALERT_ID)
        _state.update {
            if (it.status == Status.ERROR) it.copy(active = false)
            else it.copy(active = false, status = Status.IDLE, message = null, audioLevel = 0f)
        }
        super.onDestroy()
    }
}
