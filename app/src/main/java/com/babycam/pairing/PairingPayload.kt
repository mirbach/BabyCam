package com.babycam.pairing

import com.babycam.net.Ids
import com.babycam.net.LanUtils
import com.babycam.net.WireJson
import kotlinx.serialization.Serializable

/** Contents of the pairing QR code shown by the camera. */
@Serializable
data class PairingPayload(
    val v: Int = VERSION,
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
        /** 2: pairing exchanges keys (see Handshake.kt); version 1 codes cannot be used any more. */
        const val VERSION = 2

        fun parse(raw: String): Result<PairingPayload> = runCatching {
            check(raw.startsWith(PREFIX), InvalidQrException.Reason.NOT_BABYCAM)
            val p = runCatching { WireJson.decodeFromString(serializer(), raw.removePrefix(PREFIX)) }
                .getOrElse { throw InvalidQrException(InvalidQrException.Reason.UNREADABLE) }
            check(p.v == VERSION, InvalidQrException.Reason.INCOMPATIBLE)
            check(Ids.valid(p.id), InvalidQrException.Reason.BAD_ID)
            check(p.port in 1..65535, InvalidQrException.Reason.BAD_PORT)
            check(LanUtils.isPrivateLiteral(p.ip), InvalidQrException.Reason.NOT_LAN)
            check(Crypto.unb64OrNull(p.s)?.size == 32, InvalidQrException.Reason.BAD_SECRET)
            p
        }

        private fun check(ok: Boolean, reason: InvalidQrException.Reason) {
            if (!ok) throw InvalidQrException(reason)
        }
    }
}

/** Why a scanned code was rejected; the screens turn [reason] into text in the app's language. */
class InvalidQrException(val reason: Reason) : IllegalArgumentException(reason.name) {
    enum class Reason { NOT_BABYCAM, UNREADABLE, INCOMPATIBLE, BAD_ID, BAD_PORT, NOT_LAN, BAD_SECRET }
}
