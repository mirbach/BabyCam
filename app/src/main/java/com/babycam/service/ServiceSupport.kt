package com.babycam.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import com.babycam.L10n
import com.babycam.MainActivity
import com.babycam.R

object Notifications {
    const val CHANNEL = "babycam_stream"
    /**
     * The camera's "camera is on" notification. Default importance, so phones show it on the lock screen
     * (low-importance notifications count as silent and most phones hide those there), but with no sound
     * or vibration. Public on the lock screen: anyone near the phone should see that it is streaming.
     * A channel's importance cannot change after it is created, hence a channel of its own.
     */
    const val CHANNEL_CAMERA = "babycam_camera_live"
    /**
     * High-importance channel for "the monitor is not working". Uses the alarm sound and alarm volume,
     * so it still rings when the phone is on silent or vibrate.
     * A channel's sound cannot change after it is created, hence the new id (the old one is deleted).
     */
    const val CHANNEL_ALARM = "babycam_alarm"
    private const val OLD_CHANNEL_ALERT = "babycam_alert"

    fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, L10n.str(R.string.channel_status), NotificationManager.IMPORTANCE_LOW).apply {
                description = L10n.str(R.string.channel_status_desc)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_CAMERA, L10n.str(R.string.channel_camera), NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = L10n.str(R.string.channel_camera_desc)
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ALARM, L10n.str(R.string.channel_alarm), NotificationManager.IMPORTANCE_HIGH).apply {
                description = L10n.str(R.string.channel_alarm_desc)
                val sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                setSound(
                    sound,
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 600, 300, 600, 300, 600)
            }
        )
        runCatching { nm.deleteNotificationChannel(OLD_CHANNEL_ALERT) }
    }

    /**
     * Posts (or replaces) an alarm about the monitor. [insistent] alarms repeat their sound
     * until the notification is opened or dismissed.
     */
    fun alert(ctx: Context, id: Int, title: String, text: String, insistent: Boolean = true) {
        val open = PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val n = Notification.Builder(ctx, CHANNEL_ALARM)
            .setSmallIcon(R.drawable.ic_stat_babycam)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_ALARM)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        if (insistent) n.flags = n.flags or Notification.FLAG_INSISTENT
        update(ctx, id, n)
    }

    fun cancel(ctx: Context, id: Int) {
        runCatching { ctx.getSystemService(NotificationManager::class.java).cancel(id) }
    }

    /** A one-off, silent note on the camera channel, e.g. "a new viewer was paired". */
    fun info(ctx: Context, id: Int, title: String, text: String) {
        val n = Notification.Builder(ctx, CHANNEL_CAMERA)
            .setSmallIcon(R.drawable.ic_stat_babycam)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_STATUS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(openApp(ctx))
            .setAutoCancel(true)
            .build()
        update(ctx, id, n)
    }

    private fun openApp(ctx: Context) = PendingIntent.getActivity(
        ctx, 0,
        Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE,
    )

    /**
     * An ongoing foreground-service notification with a Stop button.
     * [onDismissed] is sent if the user swipes it away (Android 14+ allows that while unlocked), so the
     * service can post it again. [since] shows a running clock. With [lockedStop] false, Stop asks the user
     * to unlock first, so nobody can switch the monitor off from the lock screen.
     */
    fun build(
        ctx: Context,
        title: String,
        text: String,
        stop: PendingIntent,
        channel: String = CHANNEL,
        since: Long? = null,
        onDismissed: PendingIntent? = null,
        lockedStop: Boolean = true,
    ): Notification {
        val b = Notification.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_stat_babycam)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp(ctx))
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(
                Notification.Action.Builder(Icon.createWithResource(ctx, R.drawable.ic_stop), L10n.str(R.string.notif_stop), stop)
                    .setAuthenticationRequired(!lockedStop)
                    .build()
            )
        if (since != null) b.setWhen(since).setShowWhen(true).setUsesChronometer(true)
        if (onDismissed != null) b.setDeleteIntent(onDismissed)
        return b.build()
    }

    /** False when the user turned off BabyCam's notifications, or the camera channel. */
    fun cameraNotificationsOn(ctx: Context): Boolean {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (!nm.areNotificationsEnabled()) return false
        val ch = nm.getNotificationChannel(CHANNEL_CAMERA) ?: return true
        return ch.importance != NotificationManager.IMPORTANCE_NONE
    }

    fun update(ctx: Context, id: Int, n: Notification) {
        runCatching { ctx.getSystemService(NotificationManager::class.java).notify(id, n) }
    }
}

/** Keeps CPU and Wi-Fi awake while streaming with the screen off. */
class StreamLocks(ctx: Context, tag: String) {
    private val wake = ctx.applicationContext.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, tag).apply { setReferenceCounted(false) }

    private val wifiManager = ctx.applicationContext.getSystemService(WifiManager::class.java)

    /**
     * HIGH_PERF has no effect from Android 14, so it is only taken on older versions.
     * LOW_LATENCY (Android 10+) turns off Wi-Fi power save while the screen is on and the app is in front.
     */
    private val wifiLocks = buildList {
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            add(wifiManager.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "$tag:perf"))
        }
        add(wifiManager.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "$tag:lowlat"))
    }.onEach { it.setReferenceCounted(false) }

    @SuppressLint("WakelockTimeout")
    fun acquire() {
        if (!wake.isHeld) wake.acquire()
        wifiLocks.forEach { if (!it.isHeld) it.acquire() }
    }

    fun release() {
        if (wake.isHeld) wake.release()
        wifiLocks.forEach { if (it.isHeld) it.release() }
    }
}

/**
 * Remembers which camera the viewer is watching, so a viewer killed by the system can resume
 * (or at least warn) instead of going silent. Cleared whenever the viewer stops on purpose.
 */
object WatchMarker {
    private const val PREFS = "babycam_viewer"
    private const val KEY_CAMERA = "watching_camera"

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun get(ctx: Context): String? = runCatching { prefs(ctx).getString(KEY_CAMERA, null) }.getOrNull()

    fun set(ctx: Context, cameraId: String) {
        runCatching { prefs(ctx).edit().putString(KEY_CAMERA, cameraId).commit() }
    }

    fun clear(ctx: Context) {
        runCatching { prefs(ctx).edit().remove(KEY_CAMERA).commit() }
    }
}
