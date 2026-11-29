package com.babycam.net

import com.babycam.pairing.Crypto
import kotlinx.serialization.Serializable
import java.nio.ByteBuffer

@Serializable
private data class Envelope(val n: Long, val c: String)

/**
 * Encrypts and authenticates every signaling message after the handshake (AES-256-GCM, one key per
 * direction, strictly increasing sequence numbers). Authentication binds the WebRTC DTLS fingerprints
 * inside the SDP to the paired devices, preventing a LAN MITM; encryption hides names, battery level,
 * camera problems and ICE credentials from anyone else on the network.
 */
class SecureChannel(sessionKey: ByteArray, isServer: Boolean) {
    private val sendDir = if (isServer) "s2c" else "c2s"
    private val recvDir = if (isServer) "c2s" else "s2c"
    private val sendKey = dirKey(sessionKey, sendDir)
    private val recvKey = dirKey(sessionKey, recvDir)
    private var sendSeq = 0L
    private var recvSeq = 0L

    @Synchronized
    fun seal(body: String): String {
        val n = ++sendSeq
        val c = Crypto.gcmSeal(sendKey, nonce(n), aad(sendDir, n), body.toByteArray(Charsets.UTF_8))
        return WireJson.encodeToString(Envelope.serializer(), Envelope(n, Crypto.b64(c)))
    }

    /** Returns the body, or null when the message is forged, tampered with, reflected or replayed. */
    @Synchronized
    fun open(raw: String): String? {
        val e = runCatching { WireJson.decodeFromString(Envelope.serializer(), raw) }.getOrNull() ?: return null
        if (e.n <= recvSeq) return null
        val c = Crypto.unb64OrNull(e.c) ?: return null
        val plain = Crypto.gcmOpen(recvKey, nonce(e.n), aad(recvDir, e.n), c) ?: return null
        recvSeq = e.n
        return plain.toString(Charsets.UTF_8)
    }

    private companion object {
        fun dirKey(sessionKey: ByteArray, dir: String) =
            Crypto.hkdf(sessionKey, ByteArray(0), "babycam-channel-v2|$dir".toByteArray())

        /** 4 zero bytes + the 64-bit sequence number: unique per key, since a number is never reused. */
        fun nonce(n: Long): ByteArray = ByteBuffer.allocate(12).putInt(0).putLong(n).array()

        fun aad(dir: String, n: Long) = "$dir|$n".toByteArray()
    }
}
