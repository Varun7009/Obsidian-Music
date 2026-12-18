package com.varun.obsidian.core.updater

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

class UpdateManagerPersistenceTest {
    @Test
    fun missingAndNullNotesAreSafeForNotifications() {
        val gson = com.google.gson.Gson()
        val fields = """"versionCode":16,"versionName":"3.5.2","downloadUrl":"https://example.com/update.apk""""
        for (extra in listOf("", ""","releaseNotes":null""")) {
            assertEquals("", gson.parseUpdateInfo("{$fields$extra}").releaseNotes)
        }
        assertTrue(runCatching { gson.parseUpdateInfo("{}") }.isFailure)
        assertTrue(parseReleaseNotesToChangelog(null).isEmpty())
        assertTrue(parseReleaseNotesToChangelog("   ").isEmpty())
        val nullNotes = gson.parseUpdateInfo(
            "{\"versionCode\":16,\"versionName\":\"3.5.2\",\"downloadUrl\":\"https://example.com/u.apk\",\"releaseNotes\":null}"
        )
        assertTrue(nullNotes.releaseNotes.orEmpty().isBlank())
        assertTrue(parseReleaseNotesToChangelog(nullNotes.releaseNotes).isEmpty())
        // Null required fields must fail parsing cleanly instead of NPE later.
        assertTrue(runCatching {
            gson.parseUpdateInfo("{\"versionCode\":16,\"versionName\":null,\"downloadUrl\":\"https://example.com/u.apk\"}")
        }.isFailure)
    }


    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun testParseReleaseNotesToChangelog_bulletWithColon() {
        val notes = """
            • Lossless Engine: Bit-perfect passthrough enabled.
            • Dynamic Equalizer: 15-band smooth glide.
            - Spotify Scraper: Zero-token public import.
        """.trimIndent()

        val items = parseReleaseNotesToChangelog(notes)
        assertEquals(3, items.size)

        assertEquals("Lossless Engine", items[0].title)
        assertEquals("Bit-perfect passthrough enabled.", items[0].description)

        assertEquals("Dynamic Equalizer", items[1].title)
        assertEquals("15-band smooth glide.", items[1].description)

        assertEquals("Spotify Scraper", items[2].title)
        assertEquals("Zero-token public import.", items[2].description)
    }

    @Test
    fun testParseReleaseNotesToChangelog_headings() {
        val notes = """
            # New Audio Features
            Supports up to 32-bit floating point processing.
            # Fixes
            Resolved DBFB band index out-of-bounds crash.
        """.trimIndent()

        val items = parseReleaseNotesToChangelog(notes)
        assertEquals(2, items.size)
        assertEquals("New Audio Features", items[0].title)
        assertEquals("Supports up to 32-bit floating point processing.", items[0].description)
        assertEquals("Fixes", items[1].title)
        assertEquals("Resolved DBFB band index out-of-bounds crash.", items[1].description)
    }

    @Test
    fun testParseReleaseNotesToChangelog_emptyNotes() {
        val items = parseReleaseNotesToChangelog("")
        assertTrue(items.isEmpty())

        val whitespaceItems = parseReleaseNotesToChangelog("   \n\n  ")
        assertTrue(whitespaceItems.isEmpty())
    }

    @Test
    fun testApkFileIntegrityAndCleanupSimulation() {
        val testApk = tempFolder.newFile("update.apk")
        testApk.writeBytes("mock-apk-payload-content".toByteArray())
        assertTrue(testApk.exists())
        assertTrue(testApk.length() > 0)

        // Compute SHA-256
        val digest = MessageDigest.getInstance("SHA-256")
        val expectedSha = testApk.readBytes().let { bytes ->
            digest.digest(bytes).joinToString("") { "%02x".format(it) }
        }

        // Verify SHA computation
        val actualSha = testApk.inputStream().use { input ->
            val buf = ByteArray(1024)
            var read: Int
            val d = MessageDigest.getInstance("SHA-256")
            while (input.read(buf).also { read = it } != -1) {
                d.update(buf, 0, read)
            }
            d.digest().joinToString("") { "%02x".format(it) }
        }
        assertEquals(expectedSha, actualSha)

        // Simulate post-install cleanup: currentVersionCode >= downloadedVersionCode
        val currentVersionCode = 12
        val downloadedVersionCode = 12
        if (currentVersionCode >= downloadedVersionCode && testApk.exists()) {
            testApk.delete()
        }
        assertFalse("Installed APK should be purged from disk after update installation", testApk.exists())
    }

    @Test
    fun bannerHashMatchDoesNotSkipOptimizationWhenOversizedOnDisk() {
        assertFalse(UpdateBannerManager.shouldSkipBannerRewrite(matchesHash = true, cachedSizeBytes = 4_021_975L))
        assertFalse(UpdateBannerManager.shouldSkipBannerRewrite(matchesHash = true, cachedSizeBytes = 0L))
        assertFalse(UpdateBannerManager.shouldSkipBannerRewrite(matchesHash = false, cachedSizeBytes = 250_000L))
        assertTrue(UpdateBannerManager.shouldSkipBannerRewrite(matchesHash = true, cachedSizeBytes = 250_000L))
    }
}
