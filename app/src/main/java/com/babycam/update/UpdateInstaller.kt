package com.babycam.update

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.babycam.L10n
import com.babycam.R
import com.babycam.service.Notifications
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Where the update download stands. */
sealed interface InstallState {
    data object Idle : InstallState
    data class Downloading(val version: String) : InstallState
    /** The APK of [version] is downloaded and checked: it is BabyCam and newer than the installed build. */
    data class Ready(val version: String, val file: File) : InstallState
    data class Failed(val version: String) : InstallState
}

/**
 * Takes over once [ApkDownload] has started: notices the finished download, checks the file, and installs it with
 * Android's PackageInstaller, which shows the system's own "Do you want to update this app?" confirmation.
 *
 * In front, the installer starts at once; in the background a notification ("ready, tap to install") is posted.
 * The first time, Android must allow BabyCam to install apps: a dialog explains this and opens the setting, and the
 * install carries on when the user comes back with it turned on.
 */
object UpdateInstaller {
    /** Set on the intent that opens MainActivity from the "ready to install" notification. */
    const val EXTRA_INSTALL = "com.babycam.extra.INSTALL_UPDATE"
    private const val NOTIF_ID = 7

    // Shares the update check's preferences file.
    private const val PREFS = "update_check"
    private const val KEY_ID = "download_id"
    private const val KEY_VERSION = "download_version"
    private const val KEY_STATE = "download_state"
    private const val DOWNLOADING = "downloading"
    private const val READY = "ready"
    private const val FAILED = "failed"

    private val _state = MutableStateFlow<InstallState>(InstallState.Idle)
    val state: StateFlow<InstallState> = _state.asStateFlow()

    private val _askPermission = MutableStateFlow(false)
    /** True while the "allow BabyCam to install updates" dialog should show. */
    val askPermission: StateFlow<Boolean> = _askPermission.asStateFlow()

    /** The user went to the "install unknown apps" setting from our dialog; continue when they come back. */
    @Volatile private var awaitingSettings = false
    private val installing = AtomicBoolean(false)
    private val lock = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun downloadId(ctx: Context): Long? = prefs(ctx).getLong(KEY_ID, -1).takeIf { it >= 0 }

    internal fun onDownloadStarted(ctx: Context, id: Long, version: String) {
        prefs(ctx).edit().putLong(KEY_ID, id).putString(KEY_VERSION, version).putString(KEY_STATE, DOWNLOADING).apply()
        Notifications.cancel(ctx, NOTIF_ID)
        _state.value = InstallState.Downloading(version)
    }

    /** At app start: picks up a download or a ready APK from before, and removes the APK once the update is in. */
    fun restore(ctx: Context) {
        val app = ctx.applicationContext
        scope.launch { reconcile(app, autoInstall = false) }
    }

    /** From [DownloadCompleteReceiver]: only our own download counts. */
    internal suspend fun onDownloadComplete(ctx: Context, id: Long) {
        val app = ctx.applicationContext
        if (id < 0 || id != downloadId(app)) return
        reconcile(app, autoInstall = true)
    }

    private suspend fun reconcile(app: Context, autoInstall: Boolean) = lock.withLock {
        val p = prefs(app)
        val version = p.getString(KEY_VERSION, null)
        if (version == null) {
            ApkDownload.deleteApks(app)
            _state.value = InstallState.Idle
            return@withLock
        }
        when (p.getString(KEY_STATE, null)) {
            READY -> {
                val file = verifiedFile(app, version)
                // Not acceptable any more: usually the update is installed now, so the file is not needed.
                if (file != null) _state.value = InstallState.Ready(version, file) else clear(app)
            }
            FAILED -> _state.value = InstallState.Failed(version)
            DOWNLOADING -> when (downloadStatus(app, p.getLong(KEY_ID, -1))) {
                DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PAUSED ->
                    _state.value = InstallState.Downloading(version)
                DownloadManager.STATUS_SUCCESSFUL -> {
                    val file = verifiedFile(app, version)
                    if (file == null) {
                        markFailed(app, version)
                    } else {
                        p.edit().putString(KEY_STATE, READY).apply()
                        _state.value = InstallState.Ready(version, file)
                        if (autoInstall) withContext(Dispatchers.Main) { onReady(app, version) }
                    }
                }
                // Failed, or cancelled by the user (then the download manager no longer knows it).
                else -> markFailed(app, version)
            }
            else -> clear(app)
        }
    }

    private fun markFailed(app: Context, version: String) {
        ApkDownload.deleteApks(app)
        prefs(app).edit().putString(KEY_STATE, FAILED).apply()
        _state.value = InstallState.Failed(version)
    }

    private fun clear(app: Context) {
        ApkDownload.deleteApks(app)
        prefs(app).edit().remove(KEY_ID).remove(KEY_VERSION).remove(KEY_STATE).apply()
        Notifications.cancel(app, NOTIF_ID)
        _state.value = InstallState.Idle
    }

    private fun downloadStatus(app: Context, id: Long): Int? {
        if (id < 0) return null
        val dm = app.getSystemService(DownloadManager::class.java) ?: return null
        return runCatching {
            dm.query(DownloadManager.Query().setFilterById(id))?.use { c ->
                if (c.moveToFirst()) c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) else null
            }
        }.getOrNull()
    }

    /** The downloaded APK of [version] if it is BabyCam and newer than what is installed; otherwise null. */
    private fun verifiedFile(app: Context, version: String): File? {
        val file = ApkDownload.file(app, version) ?: return null
        if (!file.isFile) return null
        val pm = app.packageManager
        val archive = runCatching { archiveInfo(pm, file) }.getOrNull()
        val installed = runCatching { installedInfo(pm, app.packageName).longVersionCode }.getOrNull() ?: return null
        return file.takeIf { ApkCheck.acceptable(archive?.packageName, archive?.longVersionCode, app.packageName, installed) }
    }

    private fun archiveInfo(pm: PackageManager, file: File): PackageInfo? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(file.path, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(file.path, 0)
        }

    private fun installedInfo(pm: PackageManager, pkg: String): PackageInfo =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(pkg, 0)
        }

    private fun inForeground(): Boolean =
        ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    /** On the main thread, once the APK is ready: install now if BabyCam is in front, otherwise notify. */
    private fun onReady(app: Context, version: String) {
        if (inForeground()) install(app) else notifyReady(app, version)
    }

    private fun notifyReady(app: Context, version: String) {
        Notifications.updateReady(app, NOTIF_ID, L10n.str(R.string.update_notif_ready, version))
    }

    /**
     * Installs the ready APK (main thread). Asks for the "install unknown apps" permission first if Android has not
     * given it yet. Does nothing unless an APK is ready, or while an install is already being handed to Android.
     */
    fun install(ctx: Context) {
        val app = ctx.applicationContext
        val ready = _state.value as? InstallState.Ready ?: return
        Notifications.cancel(app, NOTIF_ID)
        if (!app.packageManager.canRequestPackageInstalls()) {
            _askPermission.value = true
            return
        }
        if (!installing.compareAndSet(false, true)) return
        scope.launch {
            try {
                commitSession(app, ready.file)
            } catch (_: Exception) {
                installing.set(false)
                withContext(Dispatchers.Main) { showFailed(app) }
            }
        }
    }

    /** "Open settings" in the permission dialog: Android's "install unknown apps" page for BabyCam. */
    fun openInstallSettings(ctx: Context) {
        _askPermission.value = false
        awaitingSettings = true
        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName))
        try {
            ctx.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            awaitingSettings = false
        }
    }

    fun dismissPermission() {
        _askPermission.value = false
    }

    /** MainActivity resumed: if the user just allowed installs in the settings, continue the update. */
    fun onResume(ctx: Context) {
        if (!awaitingSettings) return
        awaitingSettings = false
        if (ctx.packageManager.canRequestPackageInstalls()) install(ctx)
    }

    private fun commitSession(app: Context, file: File) {
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(file.length())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                setPackageSource(PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE)
            }
        }
        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                session.openWrite("base.apk", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                // Mutable, so the system can add the status extras; explicit, so only our receiver gets it.
                val status = PendingIntent.getBroadcast(
                    app, sessionId,
                    Intent(app, InstallStatusReceiver::class.java),
                    PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                session.commit(status.intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(sessionId) }
            throw e
        }
    }

    /** From [InstallStatusReceiver], on the main thread. */
    @SuppressLint("UnsafeIntentLaunch") // The confirm intent comes from the system's PackageInstaller to our non-exported receiver.
    internal fun onInstallStatus(ctx: Context, intent: Intent) {
        val app = ctx.applicationContext
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                installing.set(false)
                val confirm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                val ready = _state.value as? InstallState.Ready
                when {
                    confirm == null -> showFailed(app)
                    // Android only lets an app in front open the confirmation; otherwise let the user tap later.
                    !inForeground() -> ready?.let { notifyReady(app, it.version) }
                    else -> try {
                        app.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (_: Exception) {
                        showFailed(app)
                    }
                }
            }
            // The new version replaces this process; the APK is removed at its next start (restore).
            PackageInstaller.STATUS_SUCCESS -> installing.set(false)
            // The user said no in the system dialog: leave the Install button for later.
            PackageInstaller.STATUS_FAILURE_ABORTED -> installing.set(false)
            else -> {
                installing.set(false)
                showFailed(app)
            }
        }
    }

    private fun showFailed(app: Context) {
        Toast.makeText(L10n.context(), L10n.str(R.string.update_install_failed), Toast.LENGTH_LONG).show()
        // Still Ready, so the Install button lets the user try again.
    }
}

/** DownloadManager's "download finished" broadcast. Exported, as the system sends it; only our own id is used. */
class DownloadCompleteReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
        val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1)
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                UpdateInstaller.onDownloadComplete(context, id)
            } finally {
                pending.finish()
            }
        }
    }
}

/** PackageInstaller's answer to a committed session. Not exported: only our own PendingIntent reaches it. */
class InstallStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        UpdateInstaller.onInstallStatus(context, intent)
    }
}
