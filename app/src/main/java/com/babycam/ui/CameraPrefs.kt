package com.babycam.ui

import android.content.Context

/**
 * Camera-screen choices that should survive app and service restarts.
 * The pairing QR code is shown by default while no viewer is paired yet, until the user shows or hides it.
 */
object CameraPrefs {
    private const val PREFS = "babycam_camera"
    private const val KEY_SHOW_QR = "show_qr"

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The user's last choice, or null before they ever showed or hid the code. */
    fun showQr(ctx: Context): Boolean? = runCatching {
        prefs(ctx).takeIf { it.contains(KEY_SHOW_QR) }?.getBoolean(KEY_SHOW_QR, true)
    }.getOrNull()

    fun setShowQr(ctx: Context, show: Boolean) {
        runCatching { prefs(ctx).edit().putBoolean(KEY_SHOW_QR, show).apply() }
    }
}
