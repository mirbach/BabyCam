package com.babycam.motion

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Viewer side: clips the user chose to download, saved to the phone's videos in Movies/BabyCam (no storage permission
 * needed from Android 10). From there they are the user's files, like any video they recorded; BabyCam only remembers
 * which clips it saved, per camera, to show them as saved.
 */
object SavedClips {
    private const val TAG = "BabyCamSavedClips"
    private const val PREFS = "babycam_saved_clips"

    fun get(ctx: Context, cameraId: String): Set<String> =
        runCatching { prefs(ctx).getStringSet(cameraId, null)?.toSet() }.getOrNull().orEmpty()

    /** Copies [file] into the phone's videos. Blocking; call off the main thread. */
    fun save(ctx: Context, cameraId: String, id: String, startMs: Long, file: File): Boolean {
        val resolver = ctx.contentResolver
        val name = "BabyCam_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(startMs)) + ".mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/BabyCam")
            put(MediaStore.Video.Media.DATE_TAKEN, startMs)
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = runCatching { resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) }.getOrNull() ?: return false
        return try {
            resolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            synchronized(this) {
                prefs(ctx).edit().putStringSet(cameraId, get(ctx, cameraId) + id).apply()
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "saving clip failed", e)
            runCatching { resolver.delete(uri, null, null) }
            false
        }
    }

    /** The camera was unpaired: forget which of its clips were saved (the saved videos stay). */
    fun forget(ctx: Context, cameraId: String) {
        runCatching { prefs(ctx).edit().remove(cameraId).apply() }
    }

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
