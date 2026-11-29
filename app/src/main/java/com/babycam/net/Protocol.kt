package com.babycam.net

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

val WireJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

/** One message type for the whole signaling protocol; unused fields are omitted. */
@Serializable
data class Msg(
    val t: String,
    /** Protocol version, on hello and challenge. */
    val v: Int? = null,
    val id: String? = null,
    val name: String? = null,
    val to: String? = null,
    val mode: String? = null,
    val nonce: String? = null,
    val mac: String? = null,
    /** Ephemeral ECDH public key (base64 X.509), on hello and challenge. */
    val pk: String? = null,
    val sdp: String? = null,
    val mid: String? = null,
    val idx: Int? = null,
    val reason: String? = null,
    /** Battery level in percent (0-100), only on [BATTERY]. */
    val lvl: Int? = null,
    /** True while the phone is charging or full on the charger, only on [BATTERY]. */
    val chg: Boolean? = null,
) {
    fun encode(): String = WireJson.encodeToString(serializer(), this)

    companion object {
        const val HELLO = "hello"
        const val CHALLENGE = "challenge"
        const val AUTH = "auth"
        const val OK = "ok"
        const val ERR = "err"
        const val OFFER = "offer"
        const val ANSWER = "answer"
        const val ICE = "ice"
        const val BYE = "bye"
        /** Camera -> viewer: the camera phone's battery state. Older viewers ignore it. */
        const val BATTERY = "battery"
        /** Camera -> viewer: a problem on the camera phone ([reason]), or null when it cleared. Older viewers ignore it. */
        const val CAM_STATUS = "camstatus"

        const val MODE_PAIR = "pair"
        const val MODE_AUTH = "auth"

        const val ERR_PROTOCOL = "protocol"
        const val ERR_UNKNOWN = "unknown_viewer"
        const val ERR_AUTH = "auth_failed"
        /** A different camera answered: the viewer's remembered address is stale. */
        const val ERR_WRONG_CAMERA = "wrong_camera"
        /** The camera is not showing its pairing code right now (or is busy with another pairing). */
        const val ERR_PAIRING_CLOSED = "pairing_closed"
        /** The person at the camera phone declined the pairing, or did not answer in time. */
        const val ERR_DENIED = "denied"
        /** The other phone runs a BabyCam version without protocol [PROTOCOL_VERSION]. */
        const val ERR_OLD_VERSION = "old_version"

        fun decode(raw: String): Msg? = runCatching { WireJson.decodeFromString(serializer(), raw) }.getOrNull()
    }
}
