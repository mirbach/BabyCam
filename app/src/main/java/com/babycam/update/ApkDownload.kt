package com.babycam.update

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment

/** Downloads a release APK with Android's download manager, which shows progress and opens the installer when tapped. */
object ApkDownload {
    /** Starts the download right away; false if there is no APK link or the download manager is unavailable. */
    fun start(ctx: Context, update: AvailableUpdate): Boolean {
        val url = update.apkUrl ?: return false
        if (!ReleaseParser.isOwnLink(url)) return false
        val dm = ctx.getSystemService(DownloadManager::class.java) ?: return false
        // update.version is digits and dots only (checked when the release was read), so it is safe in a file name.
        val request = DownloadManager.Request(Uri.parse(url))
            .setTitle("BabyCam ${update.version}")
            .setMimeType("application/vnd.android.package-archive")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "BabyCam-${update.version}.apk")
        return runCatching { dm.enqueue(request) }.isSuccess
    }
}
