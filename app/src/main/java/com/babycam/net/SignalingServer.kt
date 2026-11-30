package com.babycam.net

import android.util.Log
import org.java_websocket.WebSocket
import org.java_websocket.drafts.Draft
import org.java_websocket.drafts.Draft_6455
import org.java_websocket.framing.CloseFrame
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.protocols.Protocol
import org.java_websocket.server.WebSocketServer
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Largest WebSocket message either side accepts. An SDP offer is a few kilobytes. */
const val MAX_WS_MESSAGE = 64 * 1024

/** WebSocket draft with a size cap, so a peer cannot exhaust memory with one huge message. */
fun cappedDraft(): Draft_6455 = Draft_6455(emptyList(), listOf(Protocol("")), MAX_WS_MESSAGE)

/** One connected viewer on the camera side. */
class ViewerConnection internal constructor(
    val ws: WebSocket,
    private val hs: CameraHandshake,
) {
    @Volatile var ready = false
        private set
    /** Pairing passed the handshake and now waits for the person at the camera to allow it. */
    @Volatile var awaitingApproval = false
        private set
    var viewerId = ""
        private set
    var viewerName = ""
        private set
    /** The viewer only browses recordings: no video for it, and it is not listed as watching. */
    val clipsOnly: Boolean get() = hs.clipsOnly
    /** Pairing confirmation code, shown on both phones while [awaitingApproval]. */
    var code = ""
        private set
    @Volatile var onSignal: ((Msg) -> Unit)? = null

    @Volatile private var channel: SecureChannel? = null
    private var stage = 0
    private var pending: CameraHandshake.Result? = null
    private var callbacks: CameraServer.Callbacks? = null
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

    /** The person at the camera allowed this pairing: store the viewer and start streaming to it. */
    @Synchronized
    fun approve() {
        if (stage != STAGE_APPROVAL) return
        val res = pending ?: return
        val cb = callbacks ?: return
        pending = null
        awaitingApproval = false
        if (!ws.isOpen) {
            // The viewer gave up while the question was on screen.
            stage = STAGE_DONE
            return
        }
        cb.onPaired(viewerId, viewerName, res.longKey)
        becomeReady(res, cb)
    }

    /** The person at the camera declined, or did not answer in time. */
    @Synchronized
    fun deny() {
        if (stage != STAGE_APPROVAL) return
        pending = null
        awaitingApproval = false
        stage = STAGE_DONE
        fail(Msg.ERR_DENIED)
    }

    private fun becomeReady(res: CameraHandshake.Result, cb: CameraServer.Callbacks) {
        channel = res.channel
        stage = STAGE_READY
        runCatching { ws.send(Msg(t = Msg.OK).encode()) }
        ready = true
        cb.onViewerReady(this)
    }

    @Synchronized
    internal fun handle(raw: String, cb: CameraServer.Callbacks) {
        when (stage) {
            STAGE_HELLO -> {
                val m = Msg.decode(raw) ?: return fail(Msg.ERR_PROTOCOL)
                when (val r = hs.onHello(m)) {
                    is CameraHandshake.HelloResult.Challenge -> {
                        // Not in camera mode: only recordings are on offer.
                        if (!cb.streaming && !hs.clipsOnly) return fail(Msg.ERR_NOT_STREAMING)
                        ws.send(r.msg.encode())
                        stage = STAGE_AUTH
                    }
                    is CameraHandshake.HelloResult.Reject -> fail(r.reason)
                }
            }
            STAGE_AUTH -> {
                val m = Msg.decode(raw) ?: return fail(Msg.ERR_PROTOCOL)
                val res = hs.onAuth(m) ?: return fail(Msg.ERR_AUTH)
                viewerId = hs.viewerId ?: return fail(Msg.ERR_PROTOCOL)
                viewerName = hs.viewerName
                if (hs.pairing) {
                    // A correct QR secret is not enough: the person at the camera must allow the new viewer.
                    pending = res
                    callbacks = cb
                    code = res.code
                    stage = STAGE_APPROVAL
                    awaitingApproval = true
                    if (!cb.onPairRequest(this)) deny()
                } else {
                    becomeReady(res, cb)
                }
            }
            STAGE_READY -> {
                val body = channel?.open(raw) ?: return fail(Msg.ERR_PROTOCOL)
                val m = Msg.decode(body) ?: return
                if (m.t == Msg.BYE) ws.close() else onSignal?.invoke(m)
            }
            // Nothing is expected from the viewer while it waits for approval.
            else -> fail(Msg.ERR_PROTOCOL)
        }
    }

    private fun fail(reason: String) {
        stage = STAGE_DONE
        runCatching { ws.send(Msg(t = Msg.ERR, reason = reason).encode()) }
        runCatching { ws.close(CloseFrame.POLICY_VALIDATION, reason) }
    }

    private companion object {
        const val STAGE_HELLO = 0
        const val STAGE_AUTH = 1
        const val STAGE_READY = 2
        const val STAGE_APPROVAL = 3
        const val STAGE_DONE = 4
    }
}

/**
 * WebSocket signaling server running on the camera phone. Accepts only LAN peers that reach it through
 * a LAN interface (Wi-Fi, hotspot, Ethernet), never through mobile data or a VPN tunnel, and limits
 * how many not-yet-authenticated sockets may be open at once.
 */
class CameraServer(port: Int, private val cb: Callbacks) :
    WebSocketServer(InetSocketAddress(port), listOf<Draft>(cappedDraft())) {

    interface Callbacks {
        val cameraId: String
        val cameraName: String
        /** True in camera mode; otherwise only recordings ([Msg.MODE_CLIPS]) are served. */
        val streaming: Boolean get() = true
        fun keyFor(viewerId: String, pairing: Boolean): ByteArray?
        /** A viewer proved it knows the QR secret. Return false to refuse at once (e.g. another pairing is pending). */
        fun onPairRequest(conn: ViewerConnection): Boolean
        /** A pairing request ended without approval (closed, timed out or denied). */
        fun onPairRequestGone(conn: ViewerConnection)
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
        val local = ws.localSocketAddress?.address
        if (local == null || !LanUtils.isLanInterfaceAddress(local)) {
            Log.w(TAG, "rejecting client that arrived through a non-LAN interface")
            ws.close(CloseFrame.POLICY_VALIDATION, "LAN only")
            return
        }
        // This socket has no attachment yet, so it counts as pending too.
        val pending = connections.filter { it.getAttachment<ViewerConnection>()?.ready != true }
        if (pending.size > MAX_PENDING || pending.count { it.remoteSocketAddress?.address == remote } > MAX_PENDING_PER_IP) {
            Log.w(TAG, "too many unauthenticated connections, rejecting $remote")
            ws.close(CloseFrame.TRY_AGAIN_LATER, "busy")
            return
        }
        val vc = ViewerConnection(ws, CameraHandshake(cb.cameraId, cb.cameraName) { id, pairing -> cb.keyFor(id, pairing) })
        ws.setAttachment(vc)
        // Unauthenticated sockets get 10 seconds; a pairing waiting for approval gets a minute more.
        timer.schedule(Runnable {
            when {
                vc.ready -> Unit
                vc.awaitingApproval -> timer.schedule(Runnable {
                    if (!vc.ready) {
                        vc.deny()
                        runCatching { ws.close(CloseFrame.POLICY_VALIDATION, "timeout") }
                    }
                }, APPROVAL_TIMEOUT_S, TimeUnit.SECONDS)
                else -> runCatching { ws.close(CloseFrame.POLICY_VALIDATION, "timeout") }
            }
        }, AUTH_TIMEOUT_S, TimeUnit.SECONDS)
    }

    override fun onMessage(ws: WebSocket, message: String) {
        val vc = ws.getAttachment<ViewerConnection>() ?: return
        runCatching { vc.handle(message, cb) }.onFailure { Log.w(TAG, "message handling failed", it); ws.close() }
    }

    override fun onClose(ws: WebSocket, code: Int, reason: String?, remote: Boolean) {
        val vc = ws.getAttachment<ViewerConnection>() ?: return
        if (vc.ready) cb.onViewerGone(vc) else if (vc.code.isNotEmpty()) cb.onPairRequestGone(vc)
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
        const val AUTH_TIMEOUT_S = 10L
        const val APPROVAL_TIMEOUT_S = 60L
        const val MAX_PENDING = 4
        const val MAX_PENDING_PER_IP = 2
    }
}
