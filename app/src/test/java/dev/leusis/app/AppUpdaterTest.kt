package dev.leusis.app

import dev.leusis.app.core.AppUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {

    @Test
    fun parseVersion_handlesPrefixesAndSuffixes() {
        assertEquals(listOf(0, 3, 1), AppUpdater.parseVersion("v0.3.1"))
        assertEquals(listOf(0, 3, 2), AppUpdater.parseVersion("0.3.2-rc1"))
        assertEquals(listOf(1, 10, 0), AppUpdater.parseVersion("V1.10.0+build5"))
        assertEquals(emptyList<Int>(), AppUpdater.parseVersion("invalid"))
        assertEquals(emptyList<Int>(), AppUpdater.parseVersion(""))
    }

    @Test
    fun isNewerVersion_comparesSemverNumerically() {
        assertTrue(AppUpdater.isNewerVersion("v0.3.2", "0.3.1"))
        assertTrue(AppUpdater.isNewerVersion("v0.10.0", "0.3.1"))
        assertTrue(AppUpdater.isNewerVersion("v1.0.0", "0.9.9"))
        assertTrue(AppUpdater.isNewerVersion("v0.3.1.1", "0.3.1"))
        assertFalse(AppUpdater.isNewerVersion("v0.3.1", "0.3.1"))
        assertFalse(AppUpdater.isNewerVersion("v0.3.0", "0.3.1"))
        assertFalse(AppUpdater.isNewerVersion("invalid", "0.3.1"))
    }

    @Test
    fun parseReleaseJson_extractsApkAssetAndReleaseNotes() {
        val sample = """
            {
              "tag_name": "v0.3.2",
              "name": "Leusis v0.3.2",
              "body": "### Highlights\n- In-app updater improvements",
              "html_url": "https://github.com/PerseusArkouda/leusis/releases/tag/v0.3.2",
              "draft": false,
              "prerelease": false,
              "assets": [
                {
                  "name": "checksums.sha256",
                  "size": 128,
                  "browser_download_url": "https://example.com/checksums.sha256"
                },
                {
                  "name": "leusis-v0.3.2.apk",
                  "size": 63600196,
                  "browser_download_url": "https://github.com/PerseusArkouda/leusis/releases/download/v0.3.2/leusis-v0.3.2.apk"
                }
              ]
            }
        """.trimIndent()

        val info = AppUpdater.parseReleaseJson(sample, "0.3.1")
        assertNotNull(info)
        assertEquals("v0.3.2", info!!.tagName)
        assertEquals("0.3.2", info.versionName)
        assertEquals("Leusis v0.3.2", info.title)
        assertEquals("leusis-v0.3.2.apk", info.apkName)
        assertEquals(63600196L, info.apkSizeBytes)
        assertTrue(info.releaseNotes.contains("In-app updater improvements"))
        assertTrue(info.isNewer)
    }

    @Test
    fun parseReleaseJson_skipsDraftsPrereleasesAndMissingApk() {
        val draft = """{"tag_name":"v0.4.0","draft":true,"prerelease":false,"assets":[{"name":"app.apk","size":10,"browser_download_url":"https://x/app.apk"}]}"""
        val pre = """{"tag_name":"v0.4.0","draft":false,"prerelease":true,"assets":[{"name":"app.apk","size":10,"browser_download_url":"https://x/app.apk"}]}"""
        val noApk = """{"tag_name":"v0.4.0","draft":false,"prerelease":false,"assets":[{"name":"notes.txt","size":10,"browser_download_url":"https://x/notes.txt"}]}"""

        assertNull(AppUpdater.parseReleaseJson(draft, "0.3.1"))
        assertNull(AppUpdater.parseReleaseJson(pre, "0.3.1"))
        assertNull(AppUpdater.parseReleaseJson(noApk, "0.3.1"))
        assertNull(AppUpdater.parseReleaseJson("not-json", "0.3.1"))
    }

    @Test
    fun formatBytes_formatsKbAndMb() {
        assertEquals("0 KB", AppUpdater.formatBytes(0L))
        assertEquals("1 KB", AppUpdater.formatBytes(512L))
        assertEquals("500 KB", AppUpdater.formatBytes(500L * 1024L))
        assertEquals("60.7 MB", AppUpdater.formatBytes(63600196L))
    }
}
