package com.babycam.update

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A newer BabyCam release than the one installed. */
data class AvailableUpdate(
    val version: String,
    val installed: String,
    val pageUrl: String,
    /** Direct link to the APK, if the release has one. */
    val apkUrl: String?,
)

/** What a check found out. */
enum class CheckResult { UPDATE_AVAILABLE, UP_TO_DATE, FAILED }

/**
 * Asks GitHub whether a newer BabyCam release exists: once each time the app starts, if the last answer is at
 * least an hour old, and whenever the user asks (pull to refresh on the start screen).
 *
 * Privacy: a single anonymous HTTPS request to api.github.com, with no account, device or usage data.
 * Automatic checks fail silently (offline, GitHub down, rate limit) and are tried again at the next start.
 * The last answer is kept, so the notice still shows between checks, and "Not now" hides it until the next
 * version comes out or the user checks by hand.
 */
object UpdateCheck {
    private const val LATEST_URL = "https://api.github.com/repos/mirbach/BabyCam/releases/latest"
    /** Automatic checks stay at least this far apart, well within GitHub's 60 anonymous requests an hour. */
    private const val MIN_INTERVAL_MS = 60L * 60 * 1000
    private const val MAX_BODY = 512 * 1024

    private const val PREFS = "update_check"
    private const val KEY_CHECKED_AT = "checked_at"
    private const val KEY_TAG = "tag"
    private const val KEY_PAGE = "page_url"
    private const val KEY_APK = "apk_url"
    private const val KEY_DISMISSED = "dismissed_tag"

    private val _available = MutableStateFlow<AvailableUpdate?>(null)
    val available: StateFlow<AvailableUpdate?> = _available.asStateFlow()

    private val lock = Mutex()

    /** Whether this process already made its automatic check (or decided it was not due). */
    @Volatile private var autoChecked = false

    /**
     * Shows the last known answer at once, then asks GitHub. Without [force] this happens only once per app start
     * and only if the last answer is at least an hour old. With [force] GitHub is asked now and a dismissed notice
     * comes back, since the user asked for it.
     */
    suspend fun refresh(ctx: Context, force: Boolean = false): CheckResult {
        val app = ctx.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val installed = installedVersion(app) ?: return CheckResult.FAILED
        if (force) prefs.edit().remove(KEY_DISMISSED).apply()
        publish(app, installed)

        if (!force) {
            if (autoChecked) return current()
            autoChecked = true
            val since = System.currentTimeMillis() - prefs.getLong(KEY_CHECKED_AT, 0)
            // A negative gap means the clock was turned back; check again rather than wait for it to catch up.
            if (since in 0 until MIN_INTERVAL_MS) return current()
            // Another check is already running; it will publish its answer.
            if (lock.isLocked) return current()
        }
        return lock.withLock {
            try {
                // Null: GitHub answered, but not with 200 (rate limit, outage). Not marked as checked, so the next start tries again.
                val body = withContext(Dispatchers.IO) { fetchLatest() } ?: return@withLock CheckResult.FAILED
                val release = ReleaseParser.parse(body)
                prefs.edit().apply {
                    putLong(KEY_CHECKED_AT, System.currentTimeMillis())
                    if (release != null) {
                        putString(KEY_TAG, release.tag)
                        putString(KEY_PAGE, release.pageUrl)
                        putString(KEY_APK, release.apkUrl)
                    }
                }.apply()
                publish(app, installed)
                current()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Offline or unreachable: automatic checks stay quiet and try again next time the app starts.
                CheckResult.FAILED
            }
        }
    }

    private fun current(): CheckResult =
        if (_available.value != null) CheckResult.UPDATE_AVAILABLE else CheckResult.UP_TO_DATE

    /** Hides the notice for this version; it comes back when a newer one is released. */
    fun dismiss(ctx: Context, update: AvailableUpdate) {
        val prefs = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_DISMISSED, prefs.getString(KEY_TAG, null)).apply()
        if (_available.value == update) _available.value = null
    }

    private fun publish(app: Context, installed: String) {
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val tag = prefs.getString(KEY_TAG, null)
        val page = prefs.getString(KEY_PAGE, null)
        _available.value =
            if (tag != null && page != null && tag != prefs.getString(KEY_DISMISSED, null) &&
                AppVersion.isNewer(tag, installed)
            ) {
                AvailableUpdate(AppVersion.display(tag), installed, page, prefs.getString(KEY_APK, null))
            } else {
                null
            }
    }

    /** The JSON of the latest release, or null if GitHub answered with anything but 200. Throws when offline. */
    private fun fetchLatest(): String? {
        val conn = URL(LATEST_URL).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            conn.useCaches = false
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            // GitHub rejects requests without a User-Agent; this one names only the app.
            conn.setRequestProperty("User-Agent", "BabyCam-Android")
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
            return conn.inputStream.use { readBounded(it) }
        } finally {
            conn.disconnect()
        }
    }

    private fun readBounded(input: InputStream): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > MAX_BODY) throw IOException("Release answer too large")
        }
        return out.toString(Charsets.UTF_8.name())
    }

    /** The installed versionName, e.g. "1.2.0". */
    fun installedVersion(ctx: Context): String? = runCatching {
        val app = ctx.applicationContext
        val pm = app.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(app.packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(app.packageName, 0)
        }
        info.versionName
    }.getOrNull()
}
