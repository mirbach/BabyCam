package com.babycam.net

import com.babycam.pairing.Crypto
import java.security.KeyPair

const val MAX_NAME = 40

/** Signaling protocol version. 2 added the key exchange, encrypted signaling and signed names. */
const val PROTOCOL_VERSION = 2

object Ids {
    private val re = Regex("^[0-9a-f]{8,32}$")
    fun valid(id: String?): Boolean = id != null && re.matches(id)
}

private fun validNonce(n: String?) = n != null && n.length in 16..64

/** Base64 of the UTF-8 text, so a name can never be confused with the separators. */
private fun field(s: String) = Crypto.b64(s.toByteArray(Charsets.UTF_8))

/**
 * Everything both phones agree on in one handshake. Each MAC and every derived key covers all of it,
 * so changing a nonce, an id, a public key or a device name on the way makes the handshake fail.
 */
private class Transcript(
    val mode: String,
    val viewerNonce: String,
    val cameraNonce: String,
    val cameraId: String,
    val viewerId: String,
    val viewerPk: String,
    val cameraPk: String,
    val viewerName: String,
    val cameraName: String,
) {
    val text = listOf(
        "babycam$PROTOCOL_VERSION", mode, viewerNonce, cameraNonce, cameraId, viewerId,
        viewerPk, cameraPk, field(viewerName), field(cameraName),
    ).joinToString("|")

    fun mac(key: ByteArray, role: String): ByteArray = Crypto.hmac(key, "$role|$text")
}

/**
 * Viewer side of the mutual challenge/response with an ephemeral ECDH exchange.
 * [key] is the one-time QR secret when [pairing] is true, otherwise the stored long-term key.
 * Neither key travels over the network; the QR secret only authenticates the exchange, and the
 * long-term key comes from the ECDH secret.
 */
class ViewerHandshake(
    private val myId: String,
    myName: String,
    private val cameraId: String,
    private val key: ByteArray,
    private val pairing: Boolean,
    /** Only for recordings: no video is started. Part of the signed transcript. */
    clipsOnly: Boolean = false,
) {
    private val name = myName.take(MAX_NAME)
    private val nc = Crypto.nonce()
    private val mode = when {
        pairing -> Msg.MODE_PAIR
        clipsOnly -> Msg.MODE_CLIPS
        else -> Msg.MODE_AUTH
    }
    private val eph: KeyPair = Crypto.ecKeyPair()
    private val pk = Crypto.publicB64(eph)

    fun hello() = Msg(
        t = Msg.HELLO, v = PROTOCOL_VERSION, id = myId, name = name, to = cameraId, mode = mode, nonce = nc, pk = pk,
    )

    /** [code] is the pairing confirmation code to show while the camera owner approves (pairing only). */
    class Result(val auth: Msg, val longKey: ByteArray, val channel: SecureChannel, val cameraName: String, val code: String)

    /** Returns null if the camera could not prove it knows the key. */
    fun onChallenge(m: Msg): Result? {
        if (m.t != Msg.CHALLENGE || m.v != PROTOCOL_VERSION || m.id != cameraId) return null
        val ns = m.nonce?.takeIf { validNonce(it) } ?: return null
        val cameraPk = m.pk ?: return null
        val cameraName = m.name ?: ""
        if (cameraName.length > MAX_NAME) return null
        val got = m.mac?.let { Crypto.unb64OrNull(it) } ?: return null
        val t = Transcript(mode, nc, ns, cameraId, myId, pk, cameraPk, name, cameraName)
        if (!Crypto.constantEq(t.mac(key, "S"), got)) return null
        val shared = Crypto.ecdh(eph, cameraPk) ?: return null
        val auth = Msg(t = Msg.AUTH, mac = Crypto.b64(t.mac(key, "C")))
        val longKey = if (pairing) Crypto.deriveLongKey(shared, key, t.text) else key
        val channel = SecureChannel(Crypto.sessionKey(longKey, shared, t.text), isServer = false)
        return Result(auth, longKey, channel, cameraName.ifBlank { "Camera" }, Crypto.confirmCode(key, t.text))
    }
}

/** Camera side of the handshake. [keyFor] returns the QR secret (pairing) or stored key (auth), or null to reject. */
class CameraHandshake(
    private val myId: String,
    myName: String,
    private val keyFor: (viewerId: String, pairing: Boolean) -> ByteArray?,
) {
    private val name = myName.take(MAX_NAME)
    var viewerId: String? = null
        private set
    var viewerName: String = "Viewer"
        private set
    var pairing = false
        private set
    /** The viewer only wants recordings ([Msg.MODE_CLIPS]). */
    var clipsOnly = false
        private set
    private var key: ByteArray? = null
    private var transcript: Transcript? = null
    private var shared: ByteArray? = null
    private val ns = Crypto.nonce()
    private val eph: KeyPair = Crypto.ecKeyPair()
    private val pk = Crypto.publicB64(eph)

    sealed interface HelloResult {
        data class Challenge(val msg: Msg) : HelloResult
        data class Reject(val reason: String) : HelloResult
    }

    fun onHello(m: Msg): HelloResult {
        if (key != null) return HelloResult.Reject(Msg.ERR_PROTOCOL)
        if (m.t != Msg.HELLO) return HelloResult.Reject(Msg.ERR_PROTOCOL)
        if (m.v != PROTOCOL_VERSION) return HelloResult.Reject(Msg.ERR_OLD_VERSION)
        val vid = m.id
        val viewerNonce = m.nonce
        val viewerPk = m.pk
        val vName = m.name ?: ""
        if (vid == null || !Ids.valid(vid) || viewerNonce == null || !validNonce(viewerNonce) ||
            viewerPk == null || vName.length > MAX_NAME
        ) {
            return HelloResult.Reject(Msg.ERR_PROTOCOL)
        }
        if (m.to != myId) return HelloResult.Reject(Msg.ERR_WRONG_CAMERA)
        val isPair = when (m.mode) {
            Msg.MODE_PAIR -> true
            Msg.MODE_AUTH, Msg.MODE_CLIPS -> false
            else -> return HelloResult.Reject(Msg.ERR_PROTOCOL)
        }
        val ecdh = Crypto.ecdh(eph, viewerPk) ?: return HelloResult.Reject(Msg.ERR_PROTOCOL)
        val k = keyFor(vid, isPair)
            ?: return HelloResult.Reject(if (isPair) Msg.ERR_PAIRING_CLOSED else Msg.ERR_UNKNOWN)
        val mode = m.mode ?: return HelloResult.Reject(Msg.ERR_PROTOCOL)
        val t = Transcript(mode, viewerNonce, ns, myId, vid, viewerPk, pk, vName, name)
        key = k
        shared = ecdh
        transcript = t
        viewerId = vid
        viewerName = vName.ifBlank { "Viewer" }
        pairing = isPair
        clipsOnly = mode == Msg.MODE_CLIPS
        return HelloResult.Challenge(
            Msg(
                t = Msg.CHALLENGE, v = PROTOCOL_VERSION, id = myId, name = name, nonce = ns, pk = pk,
                mac = Crypto.b64(t.mac(k, "S")),
            )
        )
    }

    /** [code] is the pairing confirmation code, shown next to the approval question (pairing only). */
    class Result(val longKey: ByteArray, val channel: SecureChannel, val code: String)

    /** Returns null if the viewer could not prove it knows the key. */
    fun onAuth(m: Msg): Result? {
        val k = key ?: return null
        val t = transcript ?: return null
        val ecdh = shared ?: return null
        if (m.t != Msg.AUTH) return null
        val got = m.mac?.let { Crypto.unb64OrNull(it) } ?: return null
        if (!Crypto.constantEq(t.mac(k, "C"), got)) return null
        val longKey = if (pairing) Crypto.deriveLongKey(ecdh, k, t.text) else k
        return Result(longKey, SecureChannel(Crypto.sessionKey(longKey, ecdh, t.text), isServer = true), Crypto.confirmCode(k, t.text))
    }
}
