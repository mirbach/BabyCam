package com.babycam.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.wifi.WifiManager
import android.os.PowerManager
import com.babycam.MainActivity
import com.babycam.R

object Notifications {
    const val CHANNEL = "babycam_stream"

    fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Camera & viewer status", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while BabyCam is streaming or listening"
            }
        )
    }

    fun build(ctx: Context, title: String, text: String, stop: PendingIntent): Notification {
        val open = PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_babycam)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(
                Notification.Action.Builder(Icon.createWithResource(ctx, R.drawable.ic_stop), "Stop", stop).build()
            )
            .build()
    }

    fun update(ctx: Context, id: Int, n: Notification) {
        runCatching { ctx.getSystemService(NotificationManager::class.java).notify(id, n) }
    }
}

/** Keeps CPU and Wi-Fi awake while streaming with the screen off. */
class StreamLocks(ctx: Context, tag: String) {
    private val wake = ctx.applicationContext.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, tag).apply { setReferenceCounted(false) }

    @Suppress("DEPRECATION")
    private val wifi = ctx.applicationContext.getSystemService(WifiManager::class.java)
        .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, tag).apply { setReferenceCounted(false) }

    @SuppressLint("WakelockTimeout")
    fun acquire() {
        if (!wake.isHeld) wake.acquire()
        if (!wifi.isHeld) wifi.acquire()
    }

    fun release() {
        if (wake.isHeld) wake.release()
        if (wifi.isHeld) wifi.release()
    }
}
