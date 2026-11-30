package com.babycam.motion

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.babycam.net.CameraServer
import com.babycam.net.Discovery
import com.babycam.net.LanUtils
import com.babycam.net.Msg
import com.babycam.net.ViewerConnection
import com.babycam.pairing.PairingStore
import java.util.concurrent.ConcurrentHashMap

/**
 * Camera phone side: lets paired viewers browse and stream the recordings while this phone is NOT in camera mode.
 *
 * It runs the same encrypted signaling server and mDNS announcement as camera mode, on the same port, but only
 * accepts recordings-only connections ([Msg.MODE_CLIPS]): no pairing, no video. Camera mode takes the port over
 * while it runs ([pauseForCamera]) and hands it back when it stops ([resumeAfterCamera]).
 */
object ClipShare {
    private const val TAG = "BabyCamClipShare"
    const val PREFERRED_PORT = 47820

    private val main = Handler(Looper.getMainLooper())

    // Main thread only.
    private var app: Context? = null
    private var wanted = false
    private var cameraRunning = false
    private var host: Host? = null

    /** Handles a recordings request or a movement-settings change from [conn]; false for anything else. */
    fun handle(conn: ViewerConnection, m: Msg, clips: ClipServer): Boolean {
        if (clips.handle(m) { reply -> conn.send(reply) }) return true
        if (m.t != Msg.MOTION_CFG) return false
        m.cfg?.let { cfg ->
            main.post {
                Log.i(TAG, "${conn.viewerName} changed the movement settings")
                MotionPrefs.set(cfg)
            }
        }
        return true
    }

    /** Share recordings (or stop) whenever camera mode is not running. Main thread. */
    fun setWanted(ctx: Context, on: Boolean) {
        app = ctx.applicationContext
        wanted = on
        update()
    }

    fun pauseForCamera() {
        cameraRunning = true
        update()
    }

    fun resumeAfterCamera() {
        cameraRunning = false
        update()
    }

    private fun update() {
        val ctx = app
        val run = wanted && !cameraRunning && ctx != null
        if (run && host == null) {
            host = runCatching { Host(ctx!!).also { it.start() } }
                .onFailure { Log.w(TAG, "could not share recordings", it) }.getOrNull()
        } else if (!run && host != null) {
            // Camera mode needs the port at once; otherwise the server may close in the background.
            host?.stop(waitForPort = cameraRunning)
            host = null
        }
    }

    /**
     * Shares while BabyCam is open on this phone (on any screen), if it has recordings or records them and has
     * paired viewers. Nothing keeps running in the background once the app is closed.
     */
    fun follow(ctx: Context, foreground: Boolean, cfg: MotionConfig, clips: Int, viewers: Int) {
        setWanted(ctx, foreground && viewers > 0 && (clips > 0 || cfg.recording))
    }

    /** One running server; stopping waits until the port is free, so camera mode gets the usual port. */
    private class Host(ctx: Context) : CameraServer.Callbacks {
        private val clips = ClipServer()
        private val connections = ConcurrentHashMap<ViewerConnection, Unit>()
        private val port = LanUtils.pickPort(PREFERRED_PORT)
        private val server = CameraServer(port, this)
        private val advertiser = Discovery.Advertiser(ctx, PairingStore.deviceId, port)

        override val cameraId: String get() = PairingStore.deviceId
        override val cameraName: String get() = PairingStore.deviceName
        override val streaming: Boolean get() = false

        fun start() {
            server.start()
            advertiser.start()
            Log.i(TAG, "sharing recordings on port $port")
        }

        fun stop(waitForPort: Boolean) {
            advertiser.stop()
            connections.keys.forEach { it.close() }
            connections.clear()
            clips.close()
            val t = Thread({ runCatching { server.shutdown() } }, "BabyCamClipShareStop")
            t.start()
            if (waitForPort) t.join(1500)
        }

        override fun keyFor(viewerId: String, pairing: Boolean): ByteArray? =
            if (pairing) null else PairingStore.viewerKey(viewerId)

        override fun onPairRequest(conn: ViewerConnection) = false
        override fun onPairRequestGone(conn: ViewerConnection) {}
        override fun onPaired(viewerId: String, viewerName: String, longKey: ByteArray) {}

        override fun onViewerReady(conn: ViewerConnection) {
            connections[conn] = Unit
            conn.onSignal = { m ->
                handle(conn, m, clips)
                // Settings changed here are echoed, so the viewer's switches follow.
                if (m.t == Msg.MOTION_CFG) main.post { conn.send(Msg(t = Msg.MOTION_CFG, cfg = MotionPrefs.config.value)) }
            }
            main.post { conn.send(Msg(t = Msg.MOTION_CFG, cfg = MotionPrefs.config.value)) }
        }

        override fun onViewerGone(conn: ViewerConnection) {
            connections.remove(conn)
        }

        override fun onServerError(e: Exception) {
            Log.w(TAG, "recordings server failed", e)
        }
    }
}
