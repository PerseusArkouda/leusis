package dev.leusis.app

import dev.leusis.app.core.AppUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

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
    fun parseReleaseJson_extractsApkAssetDigestAndChecksumUrl() {
        val sampleDigest = "a".repeat(64)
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
                  "name": "leusis-v0.3.2.apk.sha256",
                  "size": 90,
                  "browser_download_url": "https://github.com/PerseusArkouda/leusis/releases/download/v0.3.2/leusis-v0.3.2.apk.sha256"
                },
                {
                  "name": "leusis-v0.3.2.apk",
                  "size": 63600196,
                  "digest": "sha256:$sampleDigest",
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
        assertEquals(sampleDigest, info.apkSha256)
        assertEquals(
            "https://github.com/PerseusArkouda/leusis/releases/download/v0.3.2/leusis-v0.3.2.apk.sha256",
            info.checksumDownloadUrl
        )
        assertTrue(info.releaseNotes.contains("In-app updater improvements"))
        assertTrue(info.isNewer)
    }

    @Test
    fun parseReleaseJson_skipsDraftsPrereleasesUntrustedAndMissingApk() {
        val trustedUrl = "https://github.com/PerseusArkouda/leusis/releases/download/v0.4.0/app.apk"
        val draft = """{"tag_name":"v0.4.0","draft":true,"prerelease":false,"assets":[{"name":"app.apk","size":10,"browser_download_url":"$trustedUrl"}]}"""
        val pre = """{"tag_name":"v0.4.0","draft":false,"prerelease":true,"assets":[{"name":"app.apk","size":10,"browser_download_url":"$trustedUrl"}]}"""
        val untrusted = """{"tag_name":"v0.4.0","draft":false,"prerelease":false,"assets":[{"name":"app.apk","size":10,"browser_download_url":"https://example.com/app.apk"}]}"""
        val cleartext = """{"tag_name":"v0.4.0","draft":false,"prerelease":false,"assets":[{"name":"app.apk","size":10,"browser_download_url":"http://github.com/PerseusArkouda/leusis/releases/download/v0.4.0/app.apk"}]}"""
        val traversal = """{"tag_name":"v0.4.0","draft":false,"prerelease":false,"assets":[{"name":"app.apk","size":10,"browser_download_url":"https://github.com/PerseusArkouda/leusis/releases/download/v0.4.0/../evil.apk"}]}"""
        val noApk = """{"tag_name":"v0.4.0","draft":false,"prerelease":false,"assets":[{"name":"notes.txt","size":10,"browser_download_url":"https://github.com/PerseusArkouda/leusis/releases/download/v0.4.0/notes.txt"}]}"""

        assertNull(AppUpdater.parseReleaseJson(draft, "0.3.1"))
        assertNull(AppUpdater.parseReleaseJson(pre, "0.3.1"))
        assertNull(AppUpdater.parseReleaseJson(untrusted, "0.3.1"))
        assertNull(AppUpdater.parseReleaseJson(cleartext, "0.3.1"))
        assertNull(AppUpdater.parseReleaseJson(traversal, "0.3.1"))
        assertNull(AppUpdater.parseReleaseJson(noApk, "0.3.1"))
        assertNull(AppUpdater.parseReleaseJson("not-json", "0.3.1"))
    }

    @Test
    fun checksumHelpers_parseAndVerifySha256() {
        val h1 = "0".repeat(64)
        val h2 = "f".repeat(64)
        assertEquals(h1, AppUpdater.parseSha256Digest("sha256:${h1.uppercase()}"))
        assertEquals(h2, AppUpdater.parseSha256Digest(h2))
        assertNull(AppUpdater.parseSha256Digest("sha256:short"))
        assertNull(AppUpdater.parseSha256Digest("z".repeat(64)))

        val checksumText = """
            # release checksums
            $h1  other.apk
            $h2 *leusis-v0.3.2.apk
        """.trimIndent()
        assertEquals(h2, AppUpdater.parseChecksumFile(checksumText, "leusis-v0.3.2.apk"))
        assertNull(AppUpdater.parseChecksumFile(checksumText, "missing.apk"))
        assertEquals(h1, AppUpdater.parseChecksumFile(h1, "anything.apk"))

        val tmpFile: File = Files.createTempFile("leusis-test", ".apk").toFile()
        try {
            val content = ByteArray(2048) { idx ->
                when (idx) {
                    0 -> 0x50
                    1 -> 0x4B
                    else -> (idx % 251).toByte()
                }
            }
            tmpFile.writeBytes(content)
            val digest = AppUpdater.computeSha256Hex(tmpFile)
            assertNotNull(digest)
            assertTrue(AppUpdater.isValidApkFile(tmpFile, content.size.toLong(), digest))
            assertFalse(AppUpdater.isValidApkFile(tmpFile, content.size.toLong(), h1))
        } finally {
            tmpFile.delete()
        }
    }

    @Test
    fun formatBytes_formatsKbAndMb() {
        assertEquals("0 KB", AppUpdater.formatBytes(0L))
        assertEquals("1 KB", AppUpdater.formatBytes(512L))
        assertEquals("500 KB", AppUpdater.formatBytes(500L * 1024L))
        assertEquals("60.7 MB", AppUpdater.formatBytes(63600196L))
    }
}
