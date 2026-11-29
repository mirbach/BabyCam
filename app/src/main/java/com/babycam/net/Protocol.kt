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
    val id: String? = null,
    val name: String? = null,
    val to: String? = null,
    val mode: String? = null,
    val nonce: String? = null,
    val mac: String? = null,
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

        const val MODE_PAIR = "pair"
        const val MODE_AUTH = "auth"

        const val ERR_PROTOCOL = "protocol"
        const val ERR_UNKNOWN = "unknown_viewer"
        const val ERR_AUTH = "auth_failed"

        fun decode(raw: String): Msg? = runCatching { WireJson.decodeFromString(serializer(), raw) }.getOrNull()
    }
}
