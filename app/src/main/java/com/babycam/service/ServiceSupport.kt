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
import android.os.Build
import android.os.PowerManager
import com.babycam.L10n
import com.babycam.MainActivity
import com.babycam.R
import com.babycam.update.UpdateInstaller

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
     * High-importance channel for "the monitor is not working": shown as a heads-up banner and on the
     * lock screen, but with no sound and no vibration, so it never wakes a sleeping baby.
     * A channel's sound cannot change after it is created, hence the new id (the older ones are deleted).
     */
    const val CHANNEL_ALERT = "babycam_alert_silent"
    private val OLD_ALERT_CHANNELS = listOf("babycam_alert", "babycam_alarm")
    /**
     * Movement at the camera, on the viewer. Like [CHANNEL_ALERT] shown as a banner and on the lock screen, with no
     * sound and no vibration. A channel of its own, so movement can be turned off without losing the monitor alerts.
     */
    const val CHANNEL_MOTION = "babycam_motion_silent"
    /** "A BabyCam update is ready to install". Silent, like every BabyCam notification. */
    const val CHANNEL_UPDATES = "babycam_updates"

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
            NotificationChannel(CHANNEL_ALERT, L10n.str(R.string.channel_alarm), NotificationManager.IMPORTANCE_HIGH).apply {
                description = L10n.str(R.string.channel_alarm_desc)
                setSound(null, null)
                enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_MOTION, L10n.str(R.string.channel_motion), NotificationManager.IMPORTANCE_HIGH).apply {
                description = L10n.str(R.string.channel_motion_desc)
                setSound(null, null)
                enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_UPDATES, L10n.str(R.string.update_notif_channel), NotificationManager.IMPORTANCE_DEFAULT).apply {
                setSound(null, null)
                enableVibration(false)
            }
        )
        OLD_ALERT_CHANNELS.forEach { runCatching { nm.deleteNotificationChannel(it) } }
    }

    /** Posts (or replaces) a silent alert about the monitor. */
    fun alert(ctx: Context, id: Int, title: String, text: String) {
        val open = PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val n = Notification.Builder(ctx, CHANNEL_ALERT)
            .setSmallIcon(R.drawable.ic_stat_babycam)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_ERROR)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        update(ctx, id, n)
    }

    /**
     * Posts (or silently updates) the movement notification. Only a new one shows as a banner; while it is still
     * there, later movement just updates its text.
     */
    fun motion(ctx: Context, id: Int, title: String, text: String) {
        val n = Notification.Builder(ctx, CHANNEL_MOTION)
            .setSmallIcon(R.drawable.ic_stat_babycam)
            .setContentTitle(title)
            .setContentText(text)
            .setCategory(Notification.CATEGORY_EVENT)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(openApp(ctx))
            .setOnlyAlertOnce(true)
            .setShowWhen(true)
            .setAutoCancel(true)
            .build()
        update(ctx, id, n)
    }

    /** "BabyCam x.y.z is ready. Tap to install." Opens BabyCam, which then starts the installer. */
    fun updateReady(ctx: Context, id: Int, text: String) {
        val open = PendingIntent.getActivity(
            ctx, id,
            Intent(ctx, MainActivity::class.java)
                .putExtra(UpdateInstaller.EXTRA_INSTALL, true)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = Notification.Builder(ctx, CHANNEL_UPDATES)
            .setSmallIcon(R.drawable.ic_stat_babycam)
            .setContentTitle(text)
            .setCategory(Notification.CATEGORY_RECOMMENDATION)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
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
