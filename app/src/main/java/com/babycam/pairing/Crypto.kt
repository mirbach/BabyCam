package com.babycam.pairing

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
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
        val prk = hmac(salt, ikm)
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

    /** Long-term key both devices store after a successful QR pairing. */
    fun deriveLongKey(secret: ByteArray, cameraId: String, viewerId: String): ByteArray =
        hkdf(secret, "babycam-salt|$cameraId|$viewerId".toByteArray(), "babycam-pairing-v1".toByteArray())

    /** Per-connection key used to authenticate signaling messages. */
    fun sessionKey(longKey: ByteArray, viewerNonce: String, cameraNonce: String): ByteArray =
        hkdf(longKey, "$viewerNonce|$cameraNonce".toByteArray(), "babycam-session-v1".toByteArray())

    /**
     * Four-digit code both phones show during pairing, so the person approving on the camera can check
     * they are letting in the phone in their hand. Bound to this handshake's nonces.
     */
    fun confirmCode(key: ByteArray, viewerNonce: String, cameraNonce: String, cameraId: String, viewerId: String): String {
        val h = hmac(key, "babycam-confirm|$viewerNonce|$cameraNonce|$cameraId|$viewerId")
        val n = ((h[0].toInt() and 0xff) shl 24) or ((h[1].toInt() and 0xff) shl 16) or
            ((h[2].toInt() and 0xff) shl 8) or (h[3].toInt() and 0xff)
        return "%04d".format((n.toLong() and 0xffffffffL) % 10000)
    }

    fun constantEq(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)

    fun b64(b: ByteArray): String = Base64.getEncoder().encodeToString(b)

    fun unb64OrNull(s: String): ByteArray? = runCatching { Base64.getDecoder().decode(s) }.getOrNull()

    fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }
}
