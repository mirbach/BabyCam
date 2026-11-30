package com.babycam.service

import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.babycam.L10n
import com.babycam.R
import com.babycam.motion.ClipServer
import com.babycam.motion.ClipShare
import com.babycam.motion.MotionMonitor
import com.babycam.motion.MotionPrefs
import com.babycam.net.CameraServer
import com.babycam.net.Discovery
import com.babycam.net.LanUtils
import com.babycam.net.Msg
import com.babycam.net.ViewerConnection
import com.babycam.pairing.Crypto
import com.babycam.pairing.PairingPayload
import com.babycam.pairing.PairingStore
import com.babycam.rtc.CameraStreamer
import com.babycam.rtc.Rtc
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
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Camera role. Foreground service (camera|microphone) owning the capturer, the signaling
 * server and the mDNS advertisement, so streaming continues with the screen off.
 */
class CameraStreamService : Service(), CameraServer.Callbacks {

    data class State(
        val running: Boolean = false,
        val error: String? = null,
        val payload: PairingPayload? = null,
        val port: Int = 0,
        val viewers: List<String> = emptyList(),
        /** Camera or microphone trouble while running, e.g. another app took the camera. */
        val problem: String? = null,
        /** Until when (elapsedRealtime) the pairing code works; 0 while pairing is closed. */
        val pairingUntil: Long = 0L,
        /** A viewer that scanned the code and waits for the person at the camera to allow it. */
        val approval: Approval? = null,
        /** Movement right now (only while movement detection is on). */
        val moving: Boolean = false,
    ) {
        val pairingOpen: Boolean get() = pairingUntil != 0L
    }

    data class Approval(val key: Int, val viewerName: String, val code: String)

    companion object {
        private const val TAG = "BabyCamCamera"
        private const val NOTIF_ID = 1
        private const val NEW_VIEWER_ID = 5
        private const val ACTION_STOP = "com.babycam.action.STOP_CAMERA"
        /** Sent when the user swipes the notification away, so it comes straight back. */
        private const val ACTION_REPOST = "com.babycam.action.REPOST_CAMERA_NOTIFICATION"
        /** How long a shown pairing code works. */
        const val PAIRING_WINDOW_MS = 3 * 60_000L
        private const val PREFERRED_PORT = 47820

        private val _state = MutableStateFlow(State())
        val state: StateFlow<State> = _state.asStateFlow()

        @Volatile
        var streamer: CameraStreamer? = null
            private set

        @Volatile
        private var instance: CameraStreamService? = null

        /** The previous instance's server shutdown; waited for so the preferred port is free again. */
        @Volatile
        private var stopping: Thread? = null

        fun start(ctx: Context) {
            _state.update { it.copy(error = null) }
            ctx.startForegroundService(Intent(ctx, CameraStreamService::class.java))
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, CameraStreamService::class.java))
        }

        /** Drops a live connection, e.g. after unpairing the viewer. */
        fun disconnectViewer(id: String) {
            instance?.connections?.get(id)?.close()
        }

        /**
         * The pairing code is on screen: accept pairings for [PAIRING_WINDOW_MS] with a fresh code.
         * Call again to restart the window; [closePairing] when the code leaves the screen.
         */
        fun openPairing() {
            instance?.let { svc -> svc.main.post { svc.setPairing(open = true) } }
        }

        fun closePairing() {
            instance?.let { svc -> svc.main.post { svc.setPairing(open = false) } }
        }

        /** Answer to the "allow this viewer?" question for request [key]. */
        fun answerPairing(key: Int, allow: Boolean) {
            instance?.let { svc -> svc.main.post { svc.answer(key, allow) } }
        }
    }

    override val cameraId: String get() = PairingStore.deviceId
    override val cameraName: String get() = PairingStore.deviceName

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var server: CameraServer? = null
    private var advertiser: Discovery.Advertiser? = null
    private val locks by lazy { StreamLocks(this, "BabyCam:camera") }
    private val connections = ConcurrentHashMap<String, ViewerConnection>()
    /** Viewers that only browse recordings. */
    private val clipConnections = ConcurrentHashMap<String, ViewerConnection>()

    // Movement detection and clips (main thread only, except the clip server's own thread).
    private var motion: MotionMonitor? = null
    private val clipServer = ClipServer()

    /** Last battery state sent to viewers; new viewers get it right after they connect. */
    @Volatile
    private var battery: Msg? = null
    private var batteryRegistered = false
    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = onBatteryChanged(intent)
    }

    // Network changes: refresh the QR code and re-announce mDNS (main thread only).
    private val main = Handler(Looper.getMainLooper())
    private var networkJob: Job? = null
    private var lastNetworkSignature: Any? = null
    private val network by lazy { LanNetworkWatcher(this) { main.post { onNetworkChanged() } } }

    // Camera / microphone problems, reported to the UI and to every viewer (main thread only).
    private var cameraProblem: String? = null
    private var micProblem: String? = null
    private val audioManager by lazy { getSystemService(AudioManager::class.java) }
    private val recordingCallback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
            // Only this app's own recordings are reported in full; silenced = the mic was taken (e.g. a call).
            micProblem = if (configs.any { it.isClientSilenced }) {
                L10n.str(R.string.problem_mic_in_use)
            } else null
            publishProblem()
        }
    }

    /**
     * One-time secret in the QR code. Only accepted while the code is on screen ([State.pairingUntil]),
     * and replaced whenever pairing opens or closes, so a code seen once cannot be used later.
     */
    @Volatile
    private var pairingSecret = Crypto.random(32)
    private var pairingJob: Job? = null
    /** The pairing waiting for approval (main thread only). */
    private var pendingPair: ViewerConnection? = null
    private var pendingKey = 0
    /** When the camera started, for the clock in the notification. */
    private var startedAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_REPOST) {
            // Only meaningful while streaming; never start the camera because of it.
            if (server != null) publishViewers() else stopSelf()
            return START_NOT_STICKY
        }
        if (server != null) return START_NOT_STICKY
        startedAt = System.currentTimeMillis()
        try {
            startForeground(
                NOTIF_ID, notification(0),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } catch (e: Exception) {
            Log.e(TAG, "startForeground failed", e)
            _state.value = State(error = L10n.str(R.string.err_camera_service, e.message.orEmpty()))
            stopSelf()
            return START_NOT_STICKY
        }
        startStreaming()
        return START_NOT_STICKY
    }

    private fun startStreaming() {
        instance = this
        try {
            Rtc.init(applicationContext)
            streamer = CameraStreamer(applicationContext) { problem ->
                main.post {
                    cameraProblem = problem
                    publishProblem()
                }
            }
            startMotion(streamer!!)
            // A quick Stop -> Start would otherwise find the port still taken and pick a random one,
            // which makes every viewer fall back to the slower network search.
            stopping?.join(1500)
            // Recordings were shared on this port while camera mode was off; camera mode serves them now.
            ClipShare.pauseForCamera()
            val port = LanUtils.pickPort(PREFERRED_PORT)
            server = CameraServer(port, this).also { it.start() }
            advertiser = Discovery.Advertiser(this, cameraId, port).also { it.start() }
            locks.acquire()
            _state.value = State(running = true, port = port)
            // Sticky system broadcast: delivers the current state at once, then every change.
            registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            batteryRegistered = true
            audioManager.registerAudioRecordingCallback(recordingCallback, main)
            network.start()
            scope.launch {
                while (isActive) {
                    refreshPayload()
                    delay(4000)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "start failed", e)
            _state.value = State(error = L10n.str(R.string.err_camera_start, e.message.orEmpty()))
            stopSelf()
        }
    }

    /**
     * Movement detection follows [MotionPrefs], which can be changed on this phone or by a paired viewer.
     * Every change is passed on to the connected viewers, and the notification says when clips are recorded.
     */
    private fun startMotion(s: CameraStreamer) {
        val m = MotionMonitor(
            s.videoTrack,
            onMotion = { moving, startedAt ->
                _state.update { it.copy(moving = moving) }
                broadcast(Msg(t = Msg.MOTION, on = moving, ts = startedAt))
            },
            onClipSaved = { info -> broadcast(Msg(t = Msg.CLIP_NEW, clips = listOf(info))) },
        )
        motion = m
        s.onCameraSwitched = { main.post { motion?.resetBackground() } }
        scope.launch {
            MotionPrefs.config.collect { cfg ->
                motion?.apply(cfg)
                if (!cfg.det) _state.update { it.copy(moving = false) }
                broadcast(Msg(t = Msg.MOTION_CFG, cfg = cfg))
                if (server != null) publishViewers()
            }
        }
    }

    private fun broadcast(m: Msg) {
        connections.values.forEach { it.send(m) }
        if (m.t != Msg.MOTION) clipConnections.values.forEach { it.send(m) }
    }

    /** Requests from a viewer that are not WebRTC signaling. Called on WebSocket threads. */
    private fun onViewerMessage(conn: ViewerConnection, s: CameraStreamer, m: Msg) {
        if (!ClipShare.handle(conn, m, clipServer)) s.onSignal(conn.viewerId, m)
    }

    /** A viewer that just connected learns the settings and, if there was any, the last movement. */
    private fun sendMotionState(conn: ViewerConnection) {
        main.post {
            conn.send(Msg(t = Msg.MOTION_CFG, cfg = MotionPrefs.config.value))
            if (conn.clipsOnly) return@post
            val m = motion ?: return@post
            if (m.episodeStart != 0L) conn.send(Msg(t = Msg.MOTION, on = m.moving, ts = m.episodeStart, rp = true))
        }
    }

    /** QR payload follows IP changes (e.g. Wi-Fi reconnects). */
    private fun refreshPayload() {
        val cur = _state.value
        if (!cur.running) return
        val ip = if (cur.pairingOpen) LanUtils.lanIpv4() else null
        val payload = ip?.let {
            PairingPayload(id = cameraId, name = cameraName, ip = it, port = cur.port, s = Crypto.b64(pairingSecret))
        }
        if (payload != cur.payload) _state.update { it.copy(payload = payload) }
    }

    /** Forwards battery level and charging state to all viewers, but only when they change. */
    private fun onBatteryChanged(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        if (level < 0 || scale <= 0) return
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val msg = Msg(t = Msg.BATTERY, lvl = (level * 100 / scale).coerceIn(0, 100), chg = charging)
        if (msg == battery) return
        battery = msg
        connections.values.forEach { it.send(msg) }
    }

    /** Debounced: when the Wi-Fi network or our address changes, update the QR and re-announce mDNS. */
    private fun onNetworkChanged() {
        networkJob?.cancel()
        networkJob = scope.launch {
            delay(1500)
            refreshPayload()
            val signature = network.current to LanUtils.lanIpv4()
            if (signature != lastNetworkSignature) {
                if (lastNetworkSignature != null) {
                    Log.i(TAG, "network changed, re-announcing")
                    advertiser?.restart()
                }
                lastNetworkSignature = signature
            }
        }
    }

    private fun publishProblem() {
        val problem = listOfNotNull(cameraProblem, micProblem).joinToString(". ").ifBlank { null }
        if (problem == _state.value.problem) return
        _state.update { it.copy(problem = problem) }
        val msg = Msg(t = Msg.CAM_STATUS, reason = problem)
        connections.values.forEach { it.send(msg) }
    }

    // ---- CameraServer.Callbacks (called on WebSocket threads) ----

    /** Opens (with a fresh code and a new [PAIRING_WINDOW_MS]) or closes pairing. Main thread. */
    private fun setPairing(open: Boolean) {
        if (!_state.value.running) return
        pairingSecret = Crypto.random(32)
        pairingJob?.cancel()
        if (open) {
            val until = SystemClock.elapsedRealtime() + PAIRING_WINDOW_MS
            _state.update { it.copy(pairingUntil = until) }
            pairingJob = scope.launch {
                delay(PAIRING_WINDOW_MS)
                setPairing(open = false)
            }
        } else {
            _state.update { it.copy(pairingUntil = 0L) }
            pendingPair?.deny()
        }
        refreshPayload()
    }

    private fun answer(key: Int, allow: Boolean) {
        val conn = pendingPair?.takeIf { key == pendingKey } ?: return
        pendingPair = null
        _state.update { it.copy(approval = null) }
        // Either way this code has been used: close pairing, which also makes a new code.
        if (allow) conn.approve() else conn.deny()
        setPairing(open = false)
    }

    override fun keyFor(viewerId: String, pairing: Boolean): ByteArray? = when {
        !pairing -> PairingStore.viewerKey(viewerId)
        !_state.value.pairingOpen || _state.value.approval != null -> null
        else -> pairingSecret.copyOf()
    }

    override fun onPairRequest(conn: ViewerConnection): Boolean {
        if (!_state.value.pairingOpen || _state.value.approval != null) return false
        main.post {
            if (!_state.value.pairingOpen || pendingPair != null) {
                conn.deny()
                return@post
            }
            pendingPair = conn
            pendingKey++
            _state.update { it.copy(approval = Approval(pendingKey, conn.viewerName, conn.code)) }
        }
        return true
    }

    override fun onPairRequestGone(conn: ViewerConnection) {
        main.post {
            if (pendingPair !== conn) return@post
            pendingPair = null
            _state.update { it.copy(approval = null) }
        }
    }

    override fun onPaired(viewerId: String, viewerName: String, longKey: ByteArray) {
        PairingStore.addViewer(viewerId, viewerName, longKey)
        Notifications.info(
            this, NEW_VIEWER_ID,
            L10n.str(R.string.notif_new_viewer_title),
            L10n.str(R.string.notif_new_viewer_text, viewerName),
        )
    }

    override fun onViewerReady(conn: ViewerConnection) {
        if (conn.clipsOnly) {
            // Browsing recordings only: no video, and not listed as watching.
            clipConnections.put(conn.viewerId + "#" + System.identityHashCode(conn), conn)
            conn.onSignal = { m -> ClipShare.handle(conn, m, clipServer) }
            sendMotionState(conn)
            return
        }
        val s = streamer ?: run { conn.close(); return }
        connections.put(conn.viewerId, conn)?.close()
        conn.onSignal = { m -> onViewerMessage(conn, s, m) }
        s.addViewer(conn.viewerId) { m -> conn.send(m) }
        battery?.let { conn.send(it) }
        sendMotionState(conn)
        _state.value.problem?.let { conn.send(Msg(t = Msg.CAM_STATUS, reason = it)) }
        publishViewers()
    }

    override fun onViewerGone(conn: ViewerConnection) {
        if (conn.clipsOnly) {
            clipConnections.values.remove(conn)
            return
        }
        if (connections.remove(conn.viewerId, conn)) {
            streamer?.removeViewer(conn.viewerId)
            publishViewers()
        }
    }

    /** The server itself failed (usually the port could not be bound): viewers can never connect, so stop. */
    override fun onServerError(e: Exception) {
        Log.e(TAG, "server failed", e)
        main.post {
            _state.update { it.copy(running = false, error = L10n.str(R.string.err_server, e.message.orEmpty())) }
            stopSelf()
        }
    }

    private fun publishViewers() {
        val names = connections.values.map { it.viewerName }.sorted()
        _state.update { it.copy(viewers = names) }
        Notifications.update(this, NOTIF_ID, notification(names.size))
    }

    /**
     * Public on the lock screen on purpose, so anyone near the phone can see the camera is on.
     * It shows only how many viewers watch, never who. Stop asks for an unlock first.
     */
    private fun notification(viewers: Int) = Notifications.build(
        this,
        L10n.str(R.string.notif_camera_title),
        (if (viewers == 0) L10n.str(R.string.notif_camera_waiting)
        else L10n.plural(R.plurals.notif_camera_streaming, viewers, viewers)).let { text ->
            // Anyone near the phone should also see that it records clips.
            if (MotionPrefs.config.value.recording) L10n.str(R.string.notif_camera_recording, text) else text
        },
        PendingIntent.getService(
            this, 1, Intent(this, CameraStreamService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        ),
        channel = Notifications.CHANNEL_CAMERA,
        since = startedAt.takeIf { it > 0 },
        onDismissed = PendingIntent.getService(
            this, 2, Intent(this, CameraStreamService::class.java).setAction(ACTION_REPOST), PendingIntent.FLAG_IMMUTABLE
        ),
        lockedStop = false,
    )

    override fun onDestroy() {
        instance = null
        pendingPair?.deny()
        pendingPair = null
        pairingJob?.cancel()
        scope.cancel()
        if (batteryRegistered) {
            runCatching { unregisterReceiver(batteryReceiver) }
            batteryRegistered = false
        }
        battery = null
        main.removeCallbacksAndMessages(null)
        network.stop()
        runCatching { audioManager.unregisterAudioRecordingCallback(recordingCallback) }
        advertiser?.stop()
        advertiser = null
        val srv = server
        server = null
        if (srv != null) stopping = thread(name = "BabyCamServerStop") { runCatching { srv.shutdown() } }
        // Once the port is free again, recordings are shared without camera mode (if that is switched on).
        val stopped = stopping
        thread(name = "BabyCamClipShareResume") {
            stopped?.join(1500)
            Handler(Looper.getMainLooper()).post { ClipShare.resumeAfterCamera() }
        }
        connections.clear()
        clipConnections.values.forEach { it.close() }
        clipConnections.clear()
        // Before the streamer: a running clip is finished and kept, and the video track must still exist.
        motion?.close()
        motion = null
        clipServer.close()
        streamer?.close()
        streamer = null
        locks.release()
        _state.update { State(error = it.error) }
        super.onDestroy()
    }
}
