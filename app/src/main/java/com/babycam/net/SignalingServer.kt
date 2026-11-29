package com.babycam.net

import android.util.Log
import org.java_websocket.WebSocket
import org.java_websocket.framing.CloseFrame
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.server.WebSocketServer
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** One connected viewer on the camera side. */
class ViewerConnection internal constructor(
    val ws: WebSocket,
    private val hs: CameraHandshake,
) {
    @Volatile var ready = false
        private set
    var viewerId = ""
        private set
    var viewerName = ""
        private set
    @Volatile var onSignal: ((Msg) -> Unit)? = null

    @Volatile private var channel: SecureChannel? = null
    private var stage = 0
    private val sendLock = Any()

    /**
     * Sends an authenticated signaling message to this viewer.
     * Sealing and sending happen under one lock: messages come from several threads (WebRTC callbacks,
     * the streamer, the service) and the receiver drops any sequence number that arrives out of order.
     */
    fun send(m: Msg) {
        val ch = channel ?: return
        synchronized(sendLock) { runCatching { ws.send(ch.seal(m.encode())) } }
    }

    fun close() = runCatching { ws.close() }

    @Synchronized
    internal fun handle(raw: String, cb: CameraServer.Callbacks) {
        when (stage) {
            0 -> {
                val m = Msg.decode(raw) ?: return fail(Msg.ERR_PROTOCOL)
                when (val r = hs.onHello(m)) {
                    is CameraHandshake.HelloResult.Challenge -> {
                        ws.send(r.msg.encode())
                        stage = 1
                    }
                    is CameraHandshake.HelloResult.Reject -> fail(r.reason)
                }
            }
            1 -> {
                val m = Msg.decode(raw) ?: return fail(Msg.ERR_PROTOCOL)
                val res = hs.onAuth(m) ?: return fail(Msg.ERR_AUTH)
                viewerId = hs.viewerId ?: return fail(Msg.ERR_PROTOCOL)
                viewerName = hs.viewerName
                if (hs.pairing) cb.onPaired(viewerId, viewerName, res.longKey)
                channel = res.channel
                stage = 2
                ws.send(Msg(t = Msg.OK).encode())
                ready = true
                cb.onViewerReady(this)
            }
            else -> {
                val body = channel?.open(raw) ?: return fail(Msg.ERR_PROTOCOL)
                val m = Msg.decode(body) ?: return
                if (m.t == Msg.BYE) ws.close() else onSignal?.invoke(m)
            }
        }
    }

    private fun fail(reason: String) {
        runCatching { ws.send(Msg(t = Msg.ERR, reason = reason).encode()) }
        runCatching { ws.close(CloseFrame.POLICY_VALIDATION, reason) }
    }
}

/** WebSocket signaling server running on the camera phone. Accepts only LAN peers. */
class CameraServer(port: Int, private val cb: Callbacks) : WebSocketServer(InetSocketAddress(port)) {

    interface Callbacks {
        val cameraId: String
        val cameraName: String
        fun keyFor(viewerId: String, pairing: Boolean): ByteArray?
        fun onPaired(viewerId: String, viewerName: String, longKey: ByteArray)
        fun onViewerReady(conn: ViewerConnection)
        fun onViewerGone(conn: ViewerConnection)
        fun onServerError(e: Exception)
    }

    private val timer = Executors.newSingleThreadScheduledExecutor()

    init {
        isReuseAddr = true
        connectionLostTimeout = 30
    }

    override fun onStart() {
        Log.i(TAG, "signaling server listening on $port")
    }

    override fun onOpen(ws: WebSocket, handshake: ClientHandshake) {
        val remote = ws.remoteSocketAddress?.address
        if (remote == null || !LanUtils.isPrivate(remote)) {
            Log.w(TAG, "rejecting non-LAN client $remote")
            ws.close(CloseFrame.POLICY_VALIDATION, "LAN only")
            return
        }
        val vc = ViewerConnection(ws, CameraHandshake(cb.cameraId, cb.cameraName) { id, pairing -> cb.keyFor(id, pairing) })
        ws.setAttachment(vc)
        // Unauthenticated sockets get 10 seconds.
        timer.schedule(Runnable {
            if (!vc.ready) runCatching { ws.close(CloseFrame.POLICY_VALIDATION, "timeout") }
        }, 10, TimeUnit.SECONDS)
    }

    override fun onMessage(ws: WebSocket, message: String) {
        val vc = ws.getAttachment<ViewerConnection>() ?: return
        runCatching { vc.handle(message, cb) }.onFailure { Log.w(TAG, "message handling failed", it); ws.close() }
    }

    override fun onClose(ws: WebSocket, code: Int, reason: String?, remote: Boolean) {
        val vc = ws.getAttachment<ViewerConnection>() ?: return
        if (vc.ready) cb.onViewerGone(vc)
    }

    override fun onError(ws: WebSocket?, ex: Exception) {
        Log.w(TAG, "ws error", ex)
        if (ws == null) cb.onServerError(ex)
    }

    fun shutdown() {
        timer.shutdownNow()
        stop(500)
    }

    private companion object {
        const val TAG = "BabyCamServer"
    }
}
