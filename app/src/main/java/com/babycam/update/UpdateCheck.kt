package com.babycam.update

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** A newer BabyCam release than the one installed. */
data class AvailableUpdate(
    val version: String,
    val installed: String,
    val pageUrl: String,
    /** Direct link to the APK, if the release has one. */
    val apkUrl: String?,
)

/**
 * Asks GitHub at most once a day whether a newer BabyCam release exists.
 *
 * Privacy: a single anonymous HTTPS request to api.github.com, with no account, device or usage data.
 * Any failure (offline, GitHub down, rate limit) is silent. The last answer is kept, so the notice
 * still shows between checks, and "Not now" hides it until the next version comes out.
 */
object UpdateCheck {
    private const val LATEST_URL = "https://api.github.com/repos/mirbach/BabyCam/releases/latest"
    private const val INTERVAL_MS = 24L * 60 * 60 * 1000
    private const val MAX_BODY = 512 * 1024

    private const val PREFS = "update_check"
    private const val KEY_CHECKED_AT = "checked_at"
    private const val KEY_TAG = "tag"
    private const val KEY_PAGE = "page_url"
    private const val KEY_APK = "apk_url"
    private const val KEY_DISMISSED = "dismissed_tag"

    private val _available = MutableStateFlow<AvailableUpdate?>(null)
    val available: StateFlow<AvailableUpdate?> = _available.asStateFlow()

    private val checking = AtomicBoolean(false)

    /** Shows the last known answer at once, then asks GitHub again if the last check is a day old. */
    suspend fun refresh(ctx: Context) {
        val app = ctx.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val installed = installedVersion(app) ?: return
        publish(app, installed)

        val since = System.currentTimeMillis() - prefs.getLong(KEY_CHECKED_AT, 0)
        // A negative gap means the clock was turned back; check again rather than wait for it to catch up.
        if (since in 0 until INTERVAL_MS) return
        if (!checking.compareAndSet(false, true)) return
        try {
            val body = withContext(Dispatchers.IO) { fetchLatest() }
            val release = body?.let { ReleaseParser.parse(it) }
            prefs.edit().apply {
                putLong(KEY_CHECKED_AT, System.currentTimeMillis())
                if (release != null) {
                    putString(KEY_TAG, release.tag)
                    putString(KEY_PAGE, release.pageUrl)
                    putString(KEY_APK, release.apkUrl)
                }
            }.apply()
            publish(app, installed)
        } catch (_: Exception) {
            // Offline or unreachable: stay quiet and try again next time the app opens.
        } finally {
            checking.set(false)
        }
    }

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

    private fun installedVersion(app: Context): String? = runCatching {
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
