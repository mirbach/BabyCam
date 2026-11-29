package com.babycam.net

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import org.java_websocket.client.WebSocketClient
import org.java_websocket.drafts.Draft_6455
import org.java_websocket.handshake.ServerHandshake
import java.io.IOException
import java.net.URI

/** Coroutine-friendly WebSocket client used by the viewer. */
class SignalingClient(host: String, port: Int) :
    WebSocketClient(URI("ws://${if (host.contains(':')) "[$host]" else host}:$port"), Draft_6455(), null, 3000) {

    val opened = CompletableDeferred<Unit>()
    val incoming = Channel<String>(Channel.UNLIMITED)

    init {
        connectionLostTimeout = 10
    }

    override fun onOpen(handshakedata: ServerHandshake?) {
        opened.complete(Unit)
    }

    override fun onMessage(message: String) {
        incoming.trySend(message)
    }

    override fun onClose(code: Int, reason: String?, remote: Boolean) {
        opened.completeExceptionally(IOException("Connection closed: ${reason ?: code}"))
        incoming.close()
    }

    override fun onError(ex: Exception?) {
        opened.completeExceptionally(ex ?: IOException("Connection error"))
    }

    fun sendSafe(text: String) {
        runCatching { send(text) }
    }

    /** Connects and waits up to [timeoutMs]; returns false if the camera is unreachable. */
    suspend fun open(timeoutMs: Long): Boolean {
        connect()
        val ok = runCatching { withTimeoutOrNull(timeoutMs) { opened.await(); true } ?: false }.getOrDefault(false)
        if (!ok) runCatching { close() }
        return ok
    }

    /** Receives the next plain (pre-auth) message. */
    suspend fun receiveMsg(timeoutMs: Long = 6000): Msg {
        val raw = withTimeoutOrNull(timeoutMs) { incoming.receiveCatching().getOrNull() }
            ?: throw IOException("No response from camera")
        return Msg.decode(raw) ?: throw IOException("Malformed message from camera")
    }
}
