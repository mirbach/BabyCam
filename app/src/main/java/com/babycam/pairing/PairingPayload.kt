package com.babycam.pairing

import com.babycam.net.Ids
import com.babycam.net.LanUtils
import com.babycam.net.WireJson
import kotlinx.serialization.Serializable

/** Contents of the pairing QR code shown by the camera. */
@Serializable
data class PairingPayload(
    val v: Int = 1,
    val id: String,
    val name: String,
    val ip: String,
    val port: Int,
    /** base64 32-byte one-time pairing secret */
    val s: String,
) {
    fun secret(): ByteArray = Crypto.unb64OrNull(s) ?: ByteArray(0)

    fun encode(): String = PREFIX + WireJson.encodeToString(serializer(), this)

    companion object {
        const val PREFIX = "BABYCAM:"

        fun parse(raw: String): Result<PairingPayload> = runCatching {
            require(raw.startsWith(PREFIX)) { "This is not a BabyCam QR code." }
            val p = runCatching { WireJson.decodeFromString(serializer(), raw.removePrefix(PREFIX)) }
                .getOrElse { throw IllegalArgumentException("Unreadable BabyCam QR code.") }
            require(p.v == 1) { "This QR code is from an incompatible BabyCam version." }
            require(Ids.valid(p.id)) { "Invalid camera id in QR code." }
            require(p.port in 1..65535) { "Invalid port in QR code." }
            require(LanUtils.isPrivateLiteral(p.ip)) { "The camera address is not on the local network." }
            require(Crypto.unb64OrNull(p.s)?.size == 32) { "Invalid pairing secret in QR code." }
            p
        }
    }
}
