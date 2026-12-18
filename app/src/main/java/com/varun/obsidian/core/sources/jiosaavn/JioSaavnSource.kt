package com.varun.obsidian.core.sources.jiosaavn

import com.varun.obsidian.core.sources.MusicSource
import com.varun.obsidian.core.sources.SourceCandidate
import com.varun.obsidian.core.sources.SourceConfig
import com.varun.obsidian.core.sources.SourceHealth
import com.varun.obsidian.core.sources.SourceKind
import com.varun.obsidian.core.sources.SourceStream
import com.varun.obsidian.core.sources.StreamFormat
import com.varun.obsidian.core.sources.StreamRequest
import com.varun.obsidian.core.utils.ObsidianLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

class JioSaavnSource(
    val config: SourceConfig
) : MusicSource {

    override val configId: String get() = config.id
    override val kind: SourceKind get() = SourceKind.JIOSAAVN
    override val displayName: String get() = config.label.ifBlank { SourceKind.JIOSAAVN.label }

    companion object {
        private const val TAG = "JioSaavnSource"
        private const val MIN_USABLE_KBPS = 160
    }

    override suspend fun health(): SourceHealth =
        if (JioSaavnService.isCoolingDown()) {
            SourceHealth.Unreachable("JioSaavn temporarily unavailable (network timeout cooldown)")
        } else {
            SourceHealth.Ok()
        }

    override suspend fun search(
        query: String,
        limit: Int,
        waitForAll: Boolean,
        request: StreamRequest?
    ): List<SourceCandidate> = withContext(Dispatchers.IO) {
        if (!config.enabled || query.isBlank()) return@withContext emptyList()
        val results = JioSaavnService.searchSongs(query)

        results.take(limit).map { raw ->
            SourceCandidate(
                trackId = raw.id,
                title = raw.title,
                artist = raw.artist,
                album = raw.album.ifBlank { null },
                durationSec = raw.durationSec,
                durationText = raw.durationSec?.let { seconds ->
                    val m = seconds / 60
                    val s = seconds % 60
                    String.format(Locale.ROOT, "%d:%02d", m, s)
                },
                thumbnailUrl = raw.image,
                format = "mp4",
                isLossless = false,
                isDolbyAtmos = false,
                isExplicit = raw.isExplicit,
                sourceQuality = if (raw.supports320) "HIGH" else "MEDIUM"
            )
        }
    }

    override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? = withContext(Dispatchers.IO) {
        if (!config.enabled) return@withContext null
        val stream = JioSaavnService.getStreamUrl(trackId)
        if (stream == null || stream.url.isBlank()) {
            ObsidianLog.w(TAG, "JioSaavn had no stream URL for $trackId")
            return@withContext null
        }
        if (stream.kbps != null && stream.kbps <= MIN_USABLE_KBPS) {
            ObsidianLog.w(TAG, "JioSaavn only offered ${stream.kbps}kbps for $trackId; below minimum")
            return@withContext null
        }

        SourceStream(
            url = stream.url,
            format = StreamFormat(codec = "aac", kbps = stream.kbps ?: 320, isLossless = false),
            sourceConfigId = configId
        )
    }
}
