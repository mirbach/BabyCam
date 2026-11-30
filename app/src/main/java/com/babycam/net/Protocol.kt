package com.babycam.net

import com.babycam.motion.ClipInfo
import com.babycam.motion.MotionConfig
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
    /** Movement settings of the camera, on [MOTION_CFG]. */
    val cfg: MotionConfig? = null,
    /** On [MOTION]: true while there is movement, false when it ended. */
    val on: Boolean? = null,
    /** On [MOTION]: when the movement started (camera clock, ms since 1970). */
    val ts: Long? = null,
    /** On [MOTION]: true when repeating the last movement to a viewer that just connected. */
    val rp: Boolean? = null,
    /** Clip id, on the clip messages. */
    val clip: String? = null,
    /** Byte offset (clip data) or list position (clip list). */
    val off: Long? = null,
    /** Total size of the clip in bytes, on [CLIP_DATA]; null there when the clip is gone. */
    val size: Long? = null,
    /** Base64 bytes: a thumbnail on [CLIP_THUMB], a piece of a clip on [CLIP_DATA]. */
    val data: String? = null,
    /** On [CLIP_LIST] and [CLIP_NEW]: clips, newest first. */
    val clips: List<ClipInfo>? = null,
    /** On [CLIP_LIST]: more clips follow after this page. */
    val more: Boolean? = null,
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

        // Movement and clips. Older phones ignore these types, so no protocol version change is needed.
        /** Camera -> viewer: movement started ([on] true) or ended. */
        const val MOTION = "motion"
        /** Camera -> viewer: the movement settings ([cfg]); viewer -> camera: change them. */
        const val MOTION_CFG = "motioncfg"
        /** Viewer -> camera: list clips from position [off]; camera -> viewer: one page of [clips]. */
        const val CLIP_LIST = "clips"
        /** Camera -> viewer: a clip was just saved. */
        const val CLIP_NEW = "clipnew"
        /** Viewer -> camera: thumbnail of [clip]; camera -> viewer: it, in [data] (null if there is none). */
        const val CLIP_THUMB = "thumb"
        /** Viewer -> camera: a piece of [clip] starting at [off]. */
        const val CLIP_GET = "clipget"
        /** Camera -> viewer: a piece of [clip] at [off], in [data], of [size] bytes in all. */
        const val CLIP_DATA = "clipdata"
        /** Viewer -> camera: delete [clip]; camera -> viewer: it was deleted. */
        const val CLIP_DEL = "clipdel"

        const val MODE_PAIR = "pair"
        const val MODE_AUTH = "auth"
        /** Like [MODE_AUTH], but only for recordings: the camera starts no video for this connection. */
        const val MODE_CLIPS = "clips"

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
        /** The phone is not in camera mode right now; only [MODE_CLIPS] connections are taken. */
        const val ERR_NOT_STREAMING = "not_streaming"

        fun decode(raw: String): Msg? = runCatching { WireJson.decodeFromString(serializer(), raw) }.getOrNull()
    }
}
