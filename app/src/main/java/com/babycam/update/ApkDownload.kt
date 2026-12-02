package com.babycam.update

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import java.io.File

/**
 * Downloads a release APK with Android's download manager, which shows the progress. The file goes into BabyCam's
 * own folder (readable without a storage permission), and BabyCam starts the installer itself when it is done
 * (see [UpdateInstaller]): tapping the system's "download complete" notification opens the phone's Downloads app,
 * which on some phones never offers to install.
 */
object ApkDownload {
    /** Starts the download right away; false if there is no APK link or the download manager is unavailable. */
    fun start(ctx: Context, update: AvailableUpdate): Boolean {
        val app = ctx.applicationContext
        val url = update.apkUrl ?: return false
        if (!ReleaseParser.isOwnLink(url)) return false
        val dm = app.getSystemService(DownloadManager::class.java) ?: return false
        // A previous download that is still running would finish into a file we no longer track.
        UpdateInstaller.downloadId(app)?.let { runCatching { dm.remove(it) } }
        deleteApks(app)
        // update.version is digits and dots only (checked when the release was read), so it is safe in a file name.
        val request = DownloadManager.Request(Uri.parse(url))
            .setTitle("BabyCam ${update.version}")
            .setMimeType("application/vnd.android.package-archive")
            // Progress only: the finished download is handled by BabyCam (UpdateInstaller), not by a notification tap.
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setDestinationInExternalFilesDir(app, Environment.DIRECTORY_DOWNLOADS, fileName(update.version))
        val id = runCatching { dm.enqueue(request) }.getOrNull() ?: return false
        UpdateInstaller.onDownloadStarted(app, id, update.version)
        return true
    }

    fun fileName(version: String) = "BabyCam-$version.apk"

    /** Where the APK of [version] is downloaded to, or null if external storage is unavailable. */
    fun file(ctx: Context, version: String): File? =
        ctx.applicationContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.let { File(it, fileName(version)) }

    /** Removes every downloaded BabyCam APK except [keep]. */
    fun deleteApks(ctx: Context, keep: File? = null) {
        val dir = ctx.applicationContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: return
        dir.listFiles()?.forEach {
            if (it.name.startsWith("BabyCam-") && it.name.endsWith(".apk") && it != keep) it.delete()
        }
    }
}
