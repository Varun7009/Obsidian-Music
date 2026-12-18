package com.varun.obsidian.core.artwork

/**
 * Canonical identity of one piece of album/song artwork.
 *
 * Every surface in the app (Home, Search, Library, Queue, Mini Player, Full Player,
 * Notification) must resolve the SAME [ArtworkKey] for the SAME track artwork, regardless of
 * which resolution variant a particular screen happened to be handed by the provider. Two URLs
 * that differ only in size segment (`=w544-h544-l90-rj` vs `=w2048-h2048-l90-rj`,
 * `hqdefault.jpg` vs `maxresdefault.jpg`, `100x100bb.jpg` vs `3000x3000bb.jpg`) normalize to the
 * same key; URLs of genuinely different images (different provider resource) normalize to
 * different keys.
 *
 * The key is a pure value — no Android dependencies — so it is unit-testable on the JVM.
 *
 * @param value the canonical identity string (provider host + stable resource path, size info
 *   stripped). Two parsed keys are equal iff they represent the same artwork image.
 */
data class ArtworkKey(val value: String) {

    /** The provider this artwork came from. Determines how tier URLs are rebuilt. */
    val provider: Provider = detectProvider(value)

    /**
     * Builds a concrete URL for a display tier. [longestSidePx] is the longest side the UI will
     * actually draw; the provider returns a suitable size. The returned URL for a given
     * (key, size bucket) is stable app-wide, so Coil's memory/disk caches hold exactly one entry
     * per logical artwork per size bucket — shared by every screen.
     */
    fun tierUrl(longestSidePx: Int): String {
        val side = longestSidePx.coerceAtLeast(16)
        return when (provider) {
            Provider.GOOGLE_USER_CONTENT -> {
                val base = if (value.contains("=")) value.substringBefore("=") else value
                "$base=w$side-h$side-l90-rj"
            }
            Provider.YOUTUBE_THUMB ->
                // hqdefault (480x360) is guaranteed on 100% of YouTube videos with zero 404s.
                // sddefault (640x480) provides high-resolution rendering without the chronic
                // 404 failures of maxresdefault (which only exists for 720p+ video uploads).
                if (value.endsWith("/")) {
                    if (side > 640) "${value}sddefault.jpg" else "${value}hqdefault.jpg"
                } else {
                    value
                }
            Provider.CATALOG_MZSTATIC -> "${value}${side}x${side}bb.jpg"
            Provider.DEEZER -> {
                val capped = side.coerceAtMost(DEEZER_MAX_PX)
                "${value}${capped}x$capped-000000-80-0-0.jpg"
            }
            Provider.RAW -> value
        }
    }

    // Only the foreground player has a lower-tier image to fall back to if maxres is absent.
    fun playerUrl(): String =
        if (provider == Provider.YOUTUBE_THUMB && value.endsWith("/")) value + "maxresdefault.jpg"
        else tierUrl(PLAYER_SOURCE_PX)

    enum class Provider { GOOGLE_USER_CONTENT, YOUTUBE_THUMB, CATALOG_MZSTATIC, DEEZER, RAW }

    companion object {
        const val PLAYER_SOURCE_PX = 3840
        const val DEEZER_MAX_PX = 1400

        /** YouTube video thumbnail path: .../(vi|vi_webp)/<videoId>/... */
        private val YT_VIDEO_ID_REGEX = Regex("/(?:vi|vi_webp)/([^/?#]+)", RegexOption.IGNORE_CASE)

        /** Catalog CDN size file: .../<NNNxNNNbb>.jpg | .../{w}x{h}bb.jpg */
        private val MZ_SIZE_FILE = Regex("/\\d+x\\d+(?:bb|cc)?\\.jpg$|/\\{w\\}x\\{h\\}(?:bb|cc)?\\.jpg$", RegexOption.IGNORE_CASE)

        /** Deezer CDN size file: .../<NNNxNNN-000000-80-0-0.jpg> */
        private val DEEZER_SIZE_FILE = Regex("/\\d+x\\d+-[0-9a-f-]+\\.jpg$", RegexOption.IGNORE_CASE)

        private val MZ_HOST = Regex("^https?://[^/]*mzstatic\\.com/", RegexOption.IGNORE_CASE)
        private val DEEZER_HOST = Regex("^https?://[^/]*(?:dzcdn|deezer)\\.(?:net|com)/", RegexOption.IGNORE_CASE)
        private val GOOGLE_HOST = Regex("^https?://[^/]*(?:googleusercontent|ggpht)\\.com/", RegexOption.IGNORE_CASE)

        /**
         * Parses any artwork URL variant into its canonical key. Unknown/local schemes
         * (`content://`, `file://`, plain http paths without size segments) become RAW keys over
         * the exact string — identity is still stable for them.
         */
        fun parse(url: String?): ArtworkKey? {
            if (url.isNullOrBlank()) return null
            val trimmed = url.trim()
            if (!trimmed.startsWith("http", ignoreCase = true)) return ArtworkKey(trimmed)

            // YouTube video thumbnails canonicalize to "https://i.ytimg.com/vi/<videoId>/"
            val ytMatch = YT_VIDEO_ID_REGEX.find(trimmed)
            if (ytMatch != null) {
                val videoId = ytMatch.groupValues[1]
                return ArtworkKey("https://i.ytimg.com/vi/$videoId/")
            }

            val key = when {
                GOOGLE_HOST.containsMatchIn(trimmed) -> {
                    // Identity = host + path; everything from the '=' size params onward is
                    // resolution metadata.
                    if (trimmed.contains("=")) {
                        val base = trimmed.substringBefore("=")
                        if (base.isBlank()) trimmed else base
                    } else trimmed
                }
                MZ_HOST.containsMatchIn(trimmed) -> MZ_SIZE_FILE.replace(trimmed, "/")
                DEEZER_HOST.containsMatchIn(trimmed) -> DEEZER_SIZE_FILE.replace(trimmed, "/")
                else -> trimmed
            }
            // Defensive: never hand back an empty identity.
            return if (key.isBlank()) ArtworkKey(trimmed) else ArtworkKey(key)
        }

        private fun detectProvider(value: String): Provider = when {
            value.startsWith("https://i.ytimg.com/vi/") || YT_VIDEO_ID_REGEX.containsMatchIn(value) -> Provider.YOUTUBE_THUMB
            GOOGLE_HOST.containsMatchIn(value) -> Provider.GOOGLE_USER_CONTENT
            MZ_HOST.containsMatchIn(value) -> Provider.CATALOG_MZSTATIC
            DEEZER_HOST.containsMatchIn(value) -> Provider.DEEZER
            else -> Provider.RAW
        }
    }
}
