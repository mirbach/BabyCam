package com.babycam.service

import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.IBinder
import android.util.Log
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
    )

    companion object {
        private const val TAG = "BabyCamCamera"
        private const val NOTIF_ID = 1
        private const val ACTION_STOP = "com.babycam.action.STOP_CAMERA"
        private const val PREFERRED_PORT = 47820

        private val _state = MutableStateFlow(State())
        val state: StateFlow<State> = _state.asStateFlow()

        @Volatile
        var streamer: CameraStreamer? = null
            private set

        @Volatile
        private var instance: CameraStreamService? = null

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
    }

    override val cameraId: String get() = PairingStore.deviceId
    override val cameraName: String get() = PairingStore.deviceName

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var server: CameraServer? = null
    private var advertiser: Discovery.Advertiser? = null
    private val locks by lazy { StreamLocks(this, "BabyCam:camera") }
    private val connections = ConcurrentHashMap<String, ViewerConnection>()

    /** Last battery state sent to viewers; new viewers get it right after they connect. */
    @Volatile
    private var battery: Msg? = null
    private var batteryRegistered = false
    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = onBatteryChanged(intent)
    }

    /** One-time secret in the QR code; rotated after every successful pairing. */
    @Volatile
    private var pairingSecret = Crypto.random(32)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (server != null) return START_NOT_STICKY
        try {
            startForeground(
                NOTIF_ID, notification(0),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } catch (e: Exception) {
            Log.e(TAG, "startForeground failed", e)
            _state.value = State(error = "Could not start camera service: ${e.message}")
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
            streamer = CameraStreamer(applicationContext)
            val port = LanUtils.pickPort(PREFERRED_PORT)
            server = CameraServer(port, this).also { it.start() }
            advertiser = Discovery.Advertiser(this, cameraId, port).also { it.start() }
            locks.acquire()
            _state.value = State(running = true, port = port)
            // Sticky system broadcast: delivers the current state at once, then every change.
            registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            batteryRegistered = true
            scope.launch {
                while (isActive) {
                    refreshPayload()
                    delay(4000)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "start failed", e)
            _state.value = State(error = "Could not start camera: ${e.message}")
            stopSelf()
        }
    }

    /** QR payload follows IP changes (e.g. Wi-Fi reconnects). */
    private fun refreshPayload() {
        val cur = _state.value
        if (!cur.running) return
        val ip = LanUtils.lanIpv4()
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

    // ---- CameraServer.Callbacks (called on WebSocket threads) ----

    override fun keyFor(viewerId: String, pairing: Boolean): ByteArray? =
        if (pairing) pairingSecret.copyOf() else PairingStore.viewerKey(viewerId)

    override fun onPaired(viewerId: String, viewerName: String, longKey: ByteArray) {
        PairingStore.addViewer(viewerId, viewerName, longKey)
        pairingSecret = Crypto.random(32)
        scope.launch { refreshPayload() }
    }

    override fun onViewerReady(conn: ViewerConnection) {
        val s = streamer ?: run { conn.close(); return }
        connections.put(conn.viewerId, conn)?.close()
        conn.onSignal = { m -> s.onSignal(conn.viewerId, m) }
        s.addViewer(conn.viewerId) { m -> conn.send(m) }
        battery?.let { conn.send(it) }
        publishViewers()
    }

    override fun onViewerGone(conn: ViewerConnection) {
        if (connections.remove(conn.viewerId, conn)) {
            streamer?.removeViewer(conn.viewerId)
            publishViewers()
        }
    }

    override fun onServerError(e: Exception) {
        _state.update { it.copy(error = "Network server error: ${e.message}") }
    }

    private fun publishViewers() {
        val names = connections.values.map { it.viewerName }.sorted()
        _state.update { it.copy(viewers = names) }
        Notifications.update(this, NOTIF_ID, notification(names.size))
    }

    private fun notification(viewers: Int) = Notifications.build(
        this,
        "BabyCam camera is on",
        when (viewers) {
            0 -> "Waiting for a viewer"
            1 -> "Streaming to 1 viewer"
            else -> "Streaming to $viewers viewers"
        },
        PendingIntent.getService(
            this, 1, Intent(this, CameraStreamService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        ),
    )

    override fun onDestroy() {
        instance = null
        scope.cancel()
        if (batteryRegistered) {
            runCatching { unregisterReceiver(batteryReceiver) }
            batteryRegistered = false
        }
        battery = null
        advertiser?.stop()
        advertiser = null
        val srv = server
        server = null
        if (srv != null) thread(name = "BabyCamServerStop") { runCatching { srv.shutdown() } }
        connections.clear()
        streamer?.close()
        streamer = null
        locks.release()
        _state.update { State(error = it.error) }
        super.onDestroy()
    }
}
