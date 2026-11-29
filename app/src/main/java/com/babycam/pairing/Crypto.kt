package com.babycam.pairing

import java.io.ByteArrayOutputStream
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Small crypto helpers (pure JVM, unit-testable). */
object Crypto {
    private val rng = SecureRandom()

    fun random(n: Int): ByteArray = ByteArray(n).also { rng.nextBytes(it) }

    fun nonce(): String = b64(random(16))

    fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(data)
        }

    fun hmac(key: ByteArray, data: String): ByteArray = hmac(key, data.toByteArray(Charsets.UTF_8))

    /** HKDF-SHA256 (RFC 5869). */
    fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int = 32): ByteArray {
        // RFC 5869: no salt means a block of zeros (javax.crypto refuses an empty HMAC key).
        val prk = hmac(if (salt.isEmpty()) ByteArray(32) else salt, ikm)
        val out = ByteArrayOutputStream()
        var t = ByteArray(0)
        var i = 1
        while (out.size() < length) {
            t = hmac(prk, t + info + byteArrayOf(i.toByte()))
            out.write(t)
            i++
        }
        return out.toByteArray().copyOf(length)
    }

    // ---- Ephemeral ECDH (P-256: available on every Android version and every JVM) ----

    /** A fresh key pair for one handshake. Never stored. */
    fun ecKeyPair(): KeyPair = KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec("secp256r1"), rng)
        generateKeyPair()
    }

    /** X.509 (SubjectPublicKeyInfo) encoding, base64. */
    fun publicB64(kp: KeyPair): String = b64(kp.public.encoded)

    /**
     * ECDH shared secret with the peer's base64 public key, or null when the key is not a valid P-256 point.
     * The provider rejects points that are not on the curve.
     */
    fun ecdh(own: KeyPair, peerPublicB64: String?): ByteArray? = runCatching {
        val bytes = unb64OrNull(peerPublicB64 ?: return null) ?: return null
        if (bytes.size > 200) return null
        val peer = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(bytes)) as? ECPublicKey ?: return null
        if (peer.params.curve.field.fieldSize != 256) return null
        KeyAgreement.getInstance("ECDH").run {
            init(own.private)
            doPhase(peer, true)
            generateSecret()
        }
    }.getOrNull()

    /**
     * Long-term key both devices store after a successful QR pairing.
     * It comes from the pairing's ECDH secret; the QR secret only salts it (and authenticates the
     * exchange), so a QR code seen later plus a recording of the pairing reveals nothing.
     */
    fun deriveLongKey(ecdh: ByteArray, qrSecret: ByteArray, transcript: String): ByteArray =
        hkdf(ecdh, qrSecret, "babycam-pairing-v2|$transcript".toByteArray())

    /**
     * Per-connection key for the signaling channel: the stored key plus this connection's own ECDH
     * secret, so a key stolen later cannot decrypt recorded connections.
     */
    fun sessionKey(longKey: ByteArray, ecdh: ByteArray, transcript: String): ByteArray =
        hkdf(longKey + ecdh, ByteArray(0), "babycam-session-v2|$transcript".toByteArray())

    // ---- AES-256-GCM ----

    fun gcmSeal(key: ByteArray, nonce: ByteArray, aad: ByteArray, plain: ByteArray): ByteArray =
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            updateAAD(aad)
            doFinal(plain)
        }

    /** Null when the ciphertext, nonce or associated data were tampered with. */
    fun gcmOpen(key: ByteArray, nonce: ByteArray, aad: ByteArray, sealed: ByteArray): ByteArray? = runCatching {
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            updateAAD(aad)
            doFinal(sealed)
        }
    }.getOrNull()

    /**
     * Four-digit code both phones show during pairing, so the person approving on the camera can check
     * they are letting in the phone in their hand. Bound to this handshake's nonces and keys.
     */
    fun confirmCode(key: ByteArray, transcript: String): String {
        val h = hmac(key, "babycam-confirm|$transcript")
        val n = ((h[0].toInt() and 0xff) shl 24) or ((h[1].toInt() and 0xff) shl 16) or
            ((h[2].toInt() and 0xff) shl 8) or (h[3].toInt() and 0xff)
        return "%04d".format((n.toLong() and 0xffffffffL) % 10000)
    }

    fun constantEq(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)

    fun b64(b: ByteArray): String = Base64.getEncoder().encodeToString(b)

    fun unb64OrNull(s: String): ByteArray? = runCatching { Base64.getDecoder().decode(s) }.getOrNull()

    fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }
}
