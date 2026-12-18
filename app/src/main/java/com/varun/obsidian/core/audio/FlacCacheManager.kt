package com.varun.obsidian.core.audio

import android.content.Context
import com.varun.obsidian.core.utils.ObsidianLog
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Disk cache for locally transcoded FLAC files (Lossless quality tier).
 *
 * Layout: <filesDir>/lossless_cache/<videoId>.flac
 * Eviction: LRU by lastModified, oldest first, until total size fits [MAX_CACHE_BYTES]
 * (or the storage budget permits a single new entry even if over budget, so one huge
 * track can still be cached on roomy devices).
 */
@Singleton
class FlacCacheManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    companion object {
        /** ~2 GB budget. */
        private const val MAX_CACHE_BYTES = 2L * 1024 * 1024 * 1024

        /** Max age for any entry regardless of budget (30 days). */
        private const val MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000

        /**
         * Bump when the ENCODER's output contract changes in a way that makes previously
         * cached files invalid. On first access after a bump, the entire legacy cache is
         * purged once (marker file records which format version produced the cache).
         *
         * v2: encoder fixed to pass per-channel sample counts to libFLAC. Files from v1
         * can contain corrupt sample streams (the audible crackle on some devices).
         *
         * v3: encoder now takes the sample rate from the DECODER's actual output format.
         * v2 files from HE-AAC/SBR sources carry the container's CORE rate in STREAMINFO
         * while holding full-rate samples — Media3 plays them ~2x slow with shifted
         * pitch. All v2-era files are purged on first launch of this version.
         */
        private const val CACHE_FORMAT_VERSION = 3
    }

    private val cacheDir: File
        get() = File(context.filesDir, "lossless_cache").apply { mkdirs() }

    /**
     * Cache filename for [videoId] at [bitDepth]. 16-bit (the historical default)
     * keeps the legacy `<videoId>.flac` name; 24-bit gets a depth suffix so the two
     * variants never collide (different sizes/depths for the same track).
     */
    fun fileName(videoId: String, bitDepth: Int): String =
        if (bitDepth == 24) "${videoId}_24.flac" else "$videoId.flac"

    /** One-time purge of caches written by an older encoder format. */
    fun purgeLegacyFormatIfNeeded() {
        val marker = File(context.filesDir, "lossless_cache_format_v$CACHE_FORMAT_VERSION")
        if (marker.exists()) return
        // Delete every stale version marker, then the cache itself.
        context.filesDir.listFiles()
            ?.filter { it.name.startsWith("lossless_cache_format_v") }
            ?.forEach { it.delete() }
        val purged = cacheDir.listFiles()?.count { it.isFile } ?: 0
        cacheDir.listFiles()?.forEach { it.delete() }
        try {
            marker.createNewFile()
        } catch (_: Exception) {}
        if (purged > 0) {
            ObsidianLog.w("FlacCache", "Purged $purged legacy FLAC cache entries (encoder format v$CACHE_FORMAT_VERSION)")
        }
    }

    /** Validated-cache lookup for the default (16-bit) tier. */
    fun get(videoId: String): File? = get(videoId, 16)

    /** Cached FLAC for [videoId] at [bitDepth], or null. */
    fun get(videoId: String, bitDepth: Int): File? {
        if (videoId.isBlank()) return null
        val f = File(cacheDir, fileName(videoId, bitDepth))
        return if (f.exists() && f.length() > 0L) f else null
    }

    /** Final destination for a completed transcoded file (default 16-bit tier). */
    fun destination(videoId: String): File = destination(videoId, 16)

    /** Final destination for a completed transcoded file at [bitDepth]. */
    fun destination(videoId: String, bitDepth: Int): File = File(cacheDir, fileName(videoId, bitDepth))

    /**
     * Atomically promotes a temp file into the cache and trims old entries.
     * Returns the cached file, or null if the promote failed.
     */
    fun promoteTemp(temp: File, videoId: String, bitDepth: Int = 16): File? {
        if (!temp.exists() || temp.length() <= 0L) {
            temp.delete()
            return null
        }
        val dest = destination(videoId, bitDepth)
        val moved = temp.renameTo(dest) || run {
            temp.copyTo(dest, overwrite = true)
            temp.delete()
            dest.exists()
        }
        if (!moved) {
            ObsidianLog.w("FlacCache", "Failed to promote temp FLAC for $videoId")
            temp.delete()
            return null
        }
        trim()
        return dest
    }

    fun delete(videoId: String, bitDepth: Int = 16) {
        destination(videoId, bitDepth).delete()
    }

    fun clear() {
        cacheDir.listFiles()?.forEach { it.delete() }
    }

    private fun trim() {
        val files = cacheDir.listFiles()?.filter { it.isFile && it.name.endsWith(".flac") } ?: return
        var total = files.sumOf { it.length() }
        val now = System.currentTimeMillis()
        val sorted = files.sortedBy { it.lastModified() }
        for (f in sorted) {
            if (total <= MAX_CACHE_BYTES && now - f.lastModified() <= MAX_AGE_MS) break
            val len = f.length()
            if (f.delete()) total -= len
        }
    }
}
