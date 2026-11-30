package com.babycam.motion

import android.content.Context
import com.babycam.net.WireJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

/**
 * Movement settings of the camera phone. Everything is off until someone switches it on, either on
 * the camera phone or from a paired viewer. Also sent over the wire, so field names stay short.
 */
@Serializable
data class MotionConfig(
    /** Watch the picture for movement and tell the viewers. */
    val det: Boolean = false,
    /** Record a clip while there is movement (needs [det]). */
    val rec: Boolean = false,
    /** Include sound in clips. */
    val snd: Boolean = true,
    /** Sensitivity: 0 low, 1 medium, 2 high. */
    val sens: Int = SENS_MEDIUM,
) {
    val recording: Boolean get() = det && rec

    /** Values from a viewer are checked before use. */
    fun sanitized() = copy(rec = rec && det, sens = sens.coerceIn(SENS_LOW, SENS_HIGH))

    companion object {
        const val SENS_LOW = 0
        const val SENS_MEDIUM = 1
        const val SENS_HIGH = 2
    }
}

/** The camera phone's [MotionConfig], kept across restarts. */
object MotionPrefs {
    private const val PREFS = "babycam_motion"
    private const val KEY = "config"

    private val _config = MutableStateFlow(MotionConfig())
    val config: StateFlow<MotionConfig> = _config.asStateFlow()

    @Volatile
    private var app: Context? = null

    fun init(ctx: Context) {
        app = ctx.applicationContext
        val raw = runCatching { prefs(ctx).getString(KEY, null) }.getOrNull() ?: return
        runCatching { WireJson.decodeFromString(MotionConfig.serializer(), raw) }.getOrNull()
            ?.let { _config.value = it.sanitized() }
    }

    fun set(cfg: MotionConfig) {
        val clean = cfg.sanitized()
        _config.value = clean
        val ctx = app ?: return
        runCatching { prefs(ctx).edit().putString(KEY, WireJson.encodeToString(MotionConfig.serializer(), clean)).apply() }
    }

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
