package com.babycam.ui

import android.content.Context

/**
 * Camera-screen choices that should survive app and service restarts.
 * The pairing QR code is shown by default until the user hides it.
 */
object CameraPrefs {
    private const val PREFS = "babycam_camera"
    private const val KEY_SHOW_QR = "show_qr"

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun showQr(ctx: Context): Boolean = runCatching { prefs(ctx).getBoolean(KEY_SHOW_QR, true) }.getOrDefault(true)

    fun setShowQr(ctx: Context, show: Boolean) {
        runCatching { prefs(ctx).edit().putBoolean(KEY_SHOW_QR, show).apply() }
    }
}
