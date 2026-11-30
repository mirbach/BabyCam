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
}
