package com.babycam.net

import com.babycam.pairing.Crypto
import kotlinx.serialization.Serializable

const val MAX_NAME = 40

object Ids {
    private val re = Regex("^[0-9a-f]{8,32}$")
    fun valid(id: String?): Boolean = id != null && re.matches(id)
}

private fun transcript(role: String, mode: String, nc: String, ns: String, cam: String, viewer: String) =
    "babycam1|$role|$mode|$nc|$ns|$cam|$viewer"

private fun validNonce(n: String?) = n != null && n.length in 16..64

/**
 * Viewer side of the mutual challenge/response.
 * [key] is the one-time QR secret when [pairing] is true, otherwise the stored long-term key.
 * The key itself never travels over the network.
 */
class ViewerHandshake(
    private val myId: String,
    private val myName: String,
    private val cameraId: String,
    private val key: ByteArray,
    private val pairing: Boolean,
) {
    private val nc = Crypto.nonce()
    private val mode = if (pairing) Msg.MODE_PAIR else Msg.MODE_AUTH

    fun hello() = Msg(t = Msg.HELLO, id = myId, name = myName.take(MAX_NAME), to = cameraId, mode = mode, nonce = nc)

    /** [code] is the pairing confirmation code to show while the camera owner approves (pairing only). */
    class Result(val auth: Msg, val longKey: ByteArray, val channel: SecureChannel, val cameraName: String, val code: String)

    /** Returns null if the camera could not prove it knows the key. */
    fun onChallenge(m: Msg): Result? {
        if (m.t != Msg.CHALLENGE || m.id != cameraId) return null
        val ns = m.nonce?.takeIf { validNonce(it) } ?: return null
        val got = m.mac?.let { Crypto.unb64OrNull(it) } ?: return null
        val expected = Crypto.hmac(key, transcript("S", mode, nc, ns, cameraId, myId))
        if (!Crypto.constantEq(expected, got)) return null
        val auth = Msg(t = Msg.AUTH, mac = Crypto.b64(Crypto.hmac(key, transcript("C", mode, nc, ns, cameraId, myId))))
        val longKey = if (pairing) Crypto.deriveLongKey(key, cameraId, myId) else key
        val channel = SecureChannel(Crypto.sessionKey(longKey, nc, ns), isServer = false)
        val code = Crypto.confirmCode(key, nc, ns, cameraId, myId)
        return Result(auth, longKey, channel, m.name?.take(MAX_NAME) ?: "Camera", code)
    }
}

/** Camera side of the handshake. [keyFor] returns the QR secret (pairing) or stored key (auth), or null to reject. */
class CameraHandshake(
    private val myId: String,
    private val myName: String,
    private val keyFor: (viewerId: String, pairing: Boolean) -> ByteArray?,
) {
    var viewerId: String? = null
        private set
    var viewerName: String = "Viewer"
        private set
    var pairing = false
        private set
    private var key: ByteArray? = null
    private var nc: String? = null
    private val ns = Crypto.nonce()

    sealed interface HelloResult {
        data class Challenge(val msg: Msg) : HelloResult
        data class Reject(val reason: String) : HelloResult
    }

    fun onHello(m: Msg): HelloResult {
        if (key != null) return HelloResult.Reject(Msg.ERR_PROTOCOL)
        val vid = m.id
        val viewerNonce = m.nonce
        if (m.t != Msg.HELLO || vid == null || !Ids.valid(vid) ||
            viewerNonce == null || !validNonce(viewerNonce)
        ) {
            return HelloResult.Reject(Msg.ERR_PROTOCOL)
        }
        if (m.to != myId) return HelloResult.Reject(Msg.ERR_WRONG_CAMERA)
        val isPair = when (m.mode) {
            Msg.MODE_PAIR -> true
            Msg.MODE_AUTH -> false
            else -> return HelloResult.Reject(Msg.ERR_PROTOCOL)
        }
        val mode = if (isPair) Msg.MODE_PAIR else Msg.MODE_AUTH
        val k = keyFor(vid, isPair) ?: return HelloResult.Reject(if (isPair) Msg.ERR_AUTH else Msg.ERR_UNKNOWN)
        key = k
        nc = viewerNonce
        viewerId = vid
        viewerName = m.name?.take(MAX_NAME)?.ifBlank { null } ?: "Viewer"
        pairing = isPair
        val mac = Crypto.hmac(k, transcript("S", mode, viewerNonce, ns, myId, vid))
        return HelloResult.Challenge(
            Msg(t = Msg.CHALLENGE, id = myId, name = myName.take(MAX_NAME), nonce = ns, mac = Crypto.b64(mac))
        )
    }

    /** [code] is the pairing confirmation code, shown next to the approval question (pairing only). */
    class Result(val longKey: ByteArray, val channel: SecureChannel, val code: String)

    /** Returns null if the viewer could not prove it knows the key. */
    fun onAuth(m: Msg): Result? {
        val k = key ?: return null
        val vid = viewerId ?: return null
        val n = nc ?: return null
        if (m.t != Msg.AUTH) return null
        val got = m.mac?.let { Crypto.unb64OrNull(it) } ?: return null
        val mode = if (pairing) Msg.MODE_PAIR else Msg.MODE_AUTH
        if (!Crypto.constantEq(Crypto.hmac(k, transcript("C", mode, n, ns, myId, vid)), got)) return null
        val longKey = if (pairing) Crypto.deriveLongKey(k, myId, vid) else k
        return Result(longKey, SecureChannel(Crypto.sessionKey(longKey, n, ns), isServer = true), Crypto.confirmCode(k, n, ns, myId, vid))
    }
}

@Serializable
private data class Envelope(val n: Long, val b: String, val m: String)

/**
 * Authenticates every signaling message after the handshake (HMAC + strictly increasing sequence numbers).
 * This binds the WebRTC DTLS fingerprints inside the SDP to the paired devices, preventing a LAN MITM.
 */
class SecureChannel(private val key: ByteArray, isServer: Boolean) {
    private val sendDir = if (isServer) "s2c" else "c2s"
    private val recvDir = if (isServer) "c2s" else "s2c"
    private var sendSeq = 0L
    private var recvSeq = 0L

    @Synchronized
    fun seal(body: String): String {
        val n = ++sendSeq
        val mac = Crypto.hmac(key, "$sendDir|$n|$body")
        return WireJson.encodeToString(Envelope.serializer(), Envelope(n, body, Crypto.b64(mac)))
    }

    /** Returns the body, or null when the message is forged, tampered with or replayed. */
    @Synchronized
    fun open(raw: String): String? {
        val e = runCatching { WireJson.decodeFromString(Envelope.serializer(), raw) }.getOrNull() ?: return null
        if (e.n <= recvSeq) return null
        val got = Crypto.unb64OrNull(e.m) ?: return null
        if (!Crypto.constantEq(Crypto.hmac(key, "$recvDir|${e.n}|${e.b}"), got)) return null
        recvSeq = e.n
        return e.b
    }
}
