package com.varun.obsidian.core.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class LocalFolderPathTest {

    @Test
    fun relativePathIdentifiesTheDirectFolder() {
        assertEquals("Music/Top", LocalFolderScanner.folderPathOf("Music/Top/", "/storage/emulated/0/Music/Top/a.flac"))
    }

    @Test
    fun subfoldersAndSimilarNamesAreDifferentFolders() {
        val top = LocalFolderScanner.folderPathOf("Music/Top/", "")
        assertNotEquals(top, LocalFolderScanner.folderPathOf("Music/Top/Disc1/", ""))
        assertNotEquals(top, LocalFolderScanner.folderPathOf("Music/Top 2/", ""))
    }

    @Test
    fun legacyRowsFallBackToTheFileParent() {
        assertEquals("/storage/emulated/0/Music", LocalFolderScanner.folderPathOf(null, "/storage/emulated/0/Music/a.mp3"))
        assertEquals("Music", LocalFolderScanner.folderPathOf(null, ""))
    }
}
