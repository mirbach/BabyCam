package com.babycam

import com.babycam.update.AppVersion
import com.babycam.update.ReleaseParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckTest {
    @Test
    fun newerVersionsDetected() {
        assertTrue(AppVersion.isNewer("v1.0.2", "1.0.1"))
        assertTrue(AppVersion.isNewer("v1.1", "1.0.1"))
        assertTrue(AppVersion.isNewer("v2.0", "1.9.9"))
        assertTrue(AppVersion.isNewer("1.0.10", "1.0.9"))
        assertTrue(AppVersion.isNewer("v1.0.2", "1.0.1-debug"))
        assertTrue(AppVersion.isNewer("v1.1.0", "1.1.0-preview1"))
    }

    @Test
    fun sameOrOlderVersionsIgnored() {
        assertFalse(AppVersion.isNewer("v1.0.1", "1.0.1"))
        assertFalse(AppVersion.isNewer("v1.0", "1.0.0"))
        assertFalse(AppVersion.isNewer("v1.0", "1.0.1"))
        assertFalse(AppVersion.isNewer("v0.9", "1.0"))
        assertFalse(AppVersion.isNewer("v1.0.3", "1.1.0-preview1"))
        assertFalse(AppVersion.isNewer("v1.1.0", "1.1.0-debug"))
    }

    @Test
    fun oddTagsIgnored() {
        assertFalse(AppVersion.isNewer("v2.0-beta", "1.0.1"))
        assertFalse(AppVersion.isNewer("latest", "1.0.1"))
        assertFalse(AppVersion.isNewer("", "1.0.1"))
        assertFalse(AppVersion.isNewer("v2.0", "unknown"))
    }

    private fun release(
        tag: String = "v1.0.2",
        page: String = "https://github.com/mirbach/BabyCam/releases/tag/v1.0.2",
        apk: String = "https://github.com/mirbach/BabyCam/releases/download/v1.0.2/BabyCam.apk",
        prerelease: Boolean = false,
    ) = """
        {"tag_name":"$tag","html_url":"$page","draft":false,"prerelease":$prerelease,"id":1,
         "assets":[{"name":"notes.txt","browser_download_url":"https://github.com/mirbach/BabyCam/releases/download/v1.0.2/notes.txt"},
                   {"name":"BabyCam.apk","browser_download_url":"$apk","size":123}]}
    """.trimIndent()

    @Test
    fun parsesRelease() {
        val r = ReleaseParser.parse(release())!!
        assertEquals("v1.0.2", r.tag)
        assertEquals("https://github.com/mirbach/BabyCam/releases/tag/v1.0.2", r.pageUrl)
        assertEquals("https://github.com/mirbach/BabyCam/releases/download/v1.0.2/BabyCam.apk", r.apkUrl)
    }

    @Test
    fun rejectsForeignLinksAndPrereleases() {
        assertNull(ReleaseParser.parse(release(page = "https://evil.example/BabyCam")))
        assertNull(ReleaseParser.parse(release(prerelease = true)))
        assertNull(ReleaseParser.parse(release(tag = "nightly")))
        assertNull(ReleaseParser.parse("not json"))
        // A foreign APK link is dropped; the release page is still offered.
        val r = ReleaseParser.parse(release(apk = "https://evil.example/BabyCam.apk"))!!
        assertNull(r.apkUrl)
    }

    /** GitHub's real answer for v1.2.0 (2026-12-02), with the author and uploader objects left out. */
    private val realV120 = """
        {"url":"https://api.github.com/repos/mirbach/BabyCam/releases/466358465",
         "assets_url":"https://api.github.com/repos/mirbach/BabyCam/releases/466358465/assets",
         "upload_url":"https://uploads.github.com/repos/mirbach/BabyCam/releases/466358465/assets{?name,label}",
         "html_url":"https://github.com/mirbach/BabyCam/releases/tag/v1.2.0","id":466358465,
         "node_id":"RE_kwDOWAaK9M4bzBDB","tag_name":"v1.2.0","target_commitish":"main","name":"BabyCam 1.2.0",
         "draft":false,"immutable":false,"prerelease":false,"created_at":"2026-12-02T13:36:34Z",
         "updated_at":"2026-12-02T13:39:15Z","published_at":"2026-12-02T13:39:15Z",
         "assets":[{"url":"https://api.github.com/repos/mirbach/BabyCam/releases/assets/822407377","id":822407377,
           "node_id":"RA_kwDOWAaK9M4xBPDR","name":"BabyCam.apk","label":"",
           "content_type":"application/vnd.android.package-archive","state":"uploaded","size":97584940,
           "digest":"sha256:f6af170b840cbaad3e4aabd23d8992537fdb61d1d4a81e5b71c5ee5eca82a292","download_count":0,
           "created_at":"2026-12-02T13:36:42Z","updated_at":"2026-12-02T13:39:14Z",
           "browser_download_url":"https://github.com/mirbach/BabyCam/releases/download/v1.2.0/BabyCam.apk"}]}
    """.trimIndent()

    @Test
    fun realV120ReleaseIsOfferedToV110() {
        val r = ReleaseParser.parse(realV120)!!
        assertEquals("v1.2.0", r.tag)
        assertEquals("https://github.com/mirbach/BabyCam/releases/tag/v1.2.0", r.pageUrl)
        assertEquals("https://github.com/mirbach/BabyCam/releases/download/v1.2.0/BabyCam.apk", r.apkUrl)
        assertTrue(AppVersion.isNewer(r.tag, "1.1.0"))
        assertTrue(AppVersion.isNewer(r.tag, "1.1.0-preview1"))
        assertFalse(AppVersion.isNewer(r.tag, "1.2.0"))
        assertEquals("1.2.0", AppVersion.display(r.tag))
    }
}
