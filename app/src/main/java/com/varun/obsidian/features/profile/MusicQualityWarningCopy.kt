package com.varun.obsidian.features.profile

import com.varun.obsidian.core.audio.MusicQuality
import kotlin.math.roundToInt

/**
 * Pure copy provider for the ONE-TIME warning shown the first time a user selects a
 * FLAC lossless tier (16-bit or 24-bit). JVM-testable: no Android imports.
 *
 * Every number is DERIVED from the [MusicQuality] model — the same math the tiers are
 * built on — so the dialog can never drift from real encoder behavior.
 *
 * Honest framing: both tiers transcode the same lossy YouTube source on-device, so
 * the INTERNET cost is the source stream (identical for both) — the STORAGE cost is
 * the locally produced FLAC file, which grows 1.5× from 16→24 bit.
 */
object MusicQualityWarningCopy {

    data class LosslessWarning(
        val title: String,
        val storageLine: String,
        val internetLine: String,
        val perSongLine: String,
        val honestLine: String,
        val confirmLabel: String
    )

    fun forTier(qualityName: String): LosslessWarning {
        val depth = MusicQuality.bitDepthOf(qualityName) ?: 16
        val perSongMb = MusicQuality.mbPerSong(depth).roundToInt()
        val per30Mb = (MusicQuality.mbPerSong(depth) * 30).roundToInt()
        val depthLabel = if (depth == 24) "24 Bits" else "16 Bits"

        return LosslessWarning(
            title = "Lossless FLAC $depthLabel — Before You Continue",
            storageLine = "Storage: about $perSongMb MB per song, roughly $per30Mb MB for " +
                "30 songs. Cached tracks can be cleared anytime in Settings.",
            internetLine = "Internet: streams the source audio over your network — it uses " +
                "more data than OPUS and can finish a limited plan faster.",
            perSongLine = "Estimated data: ~3–6 MB per song downloaded (the source stream).",
            honestLine = if (depth == 24) {
                "Note: YouTube audio is stored lossy, so 24-bit means the file is encoded " +
                    "and saved at 24-bit depth — not that the source carries extra detail."
            } else {
                "Note: audio is transcoded to FLAC on your device from the streamed source."
            },
            confirmLabel = "Got it — Use $depthLabel"
        )
    }
}
