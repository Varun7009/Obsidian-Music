package com.varun.obsidian.core.playback.auto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoArtworkContentProviderTest {

    @Test
    fun `parses valid remote and local artwork requests`() {
        val remoteUrl = "https://lh3.googleusercontent.com/cover=w512-h512"
        val encodedRemote = AutoMediaIds.encodeUrlSafeBase64(remoteUrl)
        val parsedRemote = AutoArtworkUris.parseArtworkRequest(listOf("remote", encodedRemote))
        assertEquals(ArtworkRequest.Remote(remoteUrl), parsedRemote)

        val localPath = "/data/user/0/com.varun.obsidian/files/art/cover.jpg"
        val encodedLocal = AutoMediaIds.encodeUrlSafeBase64(localPath)
        val parsedLocal = AutoArtworkUris.parseArtworkRequest(listOf("local", encodedLocal))
        assertEquals(ArtworkRequest.Local(localPath), parsedLocal)
    }

    @Test
    fun `rejects path traversal and malformed artwork requests`() {
        val traversal = AutoMediaIds.encodeUrlSafeBase64("/data/user/0/com.varun.obsidian/files/../../etc/passwd")
        assertNull(AutoArtworkUris.parseArtworkRequest(listOf("local", traversal)))
        assertTrue(AutoArtworkUris.hasPathTraversal("foo\\..\\bar"))

        val nonHttpRemote = AutoMediaIds.encodeUrlSafeBase64("file:///etc/passwd")
        assertNull(AutoArtworkUris.parseArtworkRequest(listOf("remote", nonHttpRemote)))

        val nullByte = AutoMediaIds.encodeUrlSafeBase64("/data/art\u0000.jpg")
        assertNull(AutoArtworkUris.parseArtworkRequest(listOf("local", nullByte)))

        assertNull(AutoArtworkUris.parseArtworkRequest(listOf("unknown", AutoMediaIds.encodeUrlSafeBase64("https://a.com/b.jpg"))))
        assertNull(AutoArtworkUris.parseArtworkRequest(listOf("remote")))
        assertNull(AutoArtworkUris.parseArtworkRequest(emptyList()))
    }
}
