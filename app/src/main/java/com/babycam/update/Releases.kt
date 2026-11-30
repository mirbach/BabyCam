package com.babycam.update

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Dotted version numbers like "1.0.1" or tags like "v1.0.2". */
internal object AppVersion {
    private val TAG = Regex("""v?(\d{1,6}(?:\.\d{1,6}){0,3})""")
    private val LEADING = Regex("""^v?(\d{1,6}(?:\.\d{1,6}){0,3})""")
    private val PREVIEW = Regex("""-(preview|beta|rc)""", RegexOption.IGNORE_CASE)

    /** A release tag must be a plain version, nothing else. */
    fun parseTag(tag: String): List<Int>? =
        TAG.matchEntire(tag.trim())?.groupValues?.get(1)?.split('.')?.map { it.toInt() }

    /** The installed versionName may carry a suffix ("1.0.1-debug"); only the numbers count. */
    fun parseInstalled(name: String): List<Int>? =
        LEADING.find(name.trim())?.groupValues?.get(1)?.split('.')?.map { it.toInt() }

    /**
     * True only when [tag] is a clearly higher version than [installed]; anything unreadable is not newer.
     * A preview build ("1.1.0-preview1") counts as older than the release of the same number.
     */
    fun isNewer(tag: String, installed: String): Boolean {
        val a = parseTag(tag) ?: return false
        val b = parseInstalled(installed) ?: return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return PREVIEW.containsMatchIn(installed)
    }

    /** "v1.0.2" -> "1.0.2", for display. */
    fun display(tag: String): String = tag.trim().removePrefix("v")
}

/** The latest published release, with links that are known to point at this app's GitHub releases. */
internal data class LatestRelease(val tag: String, val pageUrl: String, val apkUrl: String?)

internal object ReleaseParser {
    /** Only links into the app's own releases are ever opened. */
    const val RELEASES_PREFIX = "https://github.com/mirbach/BabyCam/releases/"

    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private class GitHubRelease(
        @SerialName("tag_name") val tag: String,
        @SerialName("html_url") val htmlUrl: String,
        val draft: Boolean = false,
        val prerelease: Boolean = false,
        val assets: List<GitHubAsset> = emptyList(),
    )

    @Serializable
    private class GitHubAsset(
        val name: String,
        @SerialName("browser_download_url") val url: String,
    )

    /** Reads GitHub's "latest release" answer; null if it is not a usable, published BabyCam release. */
    fun parse(body: String): LatestRelease? {
        val r = runCatching { json.decodeFromString<GitHubRelease>(body) }.getOrNull() ?: return null
        if (r.draft || r.prerelease) return null
        if (AppVersion.parseTag(r.tag) == null) return null
        if (!isOwnLink(r.htmlUrl)) return null
        val apk = r.assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) && isOwnLink(it.url) }?.url
        return LatestRelease(r.tag.trim(), r.htmlUrl, apk)
    }

    fun isOwnLink(url: String): Boolean =
        url.startsWith(RELEASES_PREFIX) && url.length < 300 && url.none { it.isWhitespace() }
}
