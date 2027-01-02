package com.varun.obsidian.core.sources

import com.varun.obsidian.core.network.BasicDownloader
import com.varun.obsidian.core.utils.ObsidianLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.DeliveryMethod

class YouTubeSource : MusicSource {
    override val configId: String get() = "youtube"
    override val kind: SourceKind get() = SourceKind.YOUTUBE
    override val displayName: String get() = "YouTube Music"

    companion object {
        private const val TAG = "YouTubeSource"
    }

    override suspend fun health(): SourceHealth = SourceHealth.Ok()

    override suspend fun search(
        query: String,
        limit: Int,
        waitForAll: Boolean,
        request: StreamRequest?
    ): List<SourceCandidate> = emptyList() // Handled via PipePipe/NewPipe extractor in main search

    override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? = withContext(Dispatchers.IO) {
        if (!com.varun.obsidian.core.data.repository.AudioStreamRepository.isValidYouTubeVideoId(trackId)) {
            return@withContext null
        }
        YouTubeInnertubeResolver.resolve(trackId)?.let { innertube ->
            val audio = innertube.candidates.firstOrNull { !it.isHls } ?: innertube.candidates.firstOrNull()
            if (audio != null) {
                return@withContext SourceStream(
                    url = audio.url,
                    format = audio.format,
                    headers = audio.headers,
                    durationSec = innertube.durationSec,
                    sourceConfigId = configId
                )
            }
            if (!innertube.blockedStatus.isNullOrBlank() || !innertube.blockedReason.isNullOrBlank()) {
                return@withContext null
            }
        }
        try {
            BasicDownloader.ensureInitialized()
            val extractor = ServiceList.YouTube.getStreamExtractor(
                "https://www.youtube.com/watch?v=$trackId"
            )
            extractor.fetchPage()
            val sortedStreams = extractor.audioStreams
                .filter { !it.content.isNullOrBlank() && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
                .sortedWith(
                    compareByDescending<org.schabi.newpipe.extractor.stream.AudioStream> { it.bitrate }
                        .thenByDescending { it.codec?.contains("opus", ignoreCase = true) == true }
                )
            val chosen = sortedStreams.firstOrNull { stream ->
                val candidateUrl = stream.content ?: return@firstOrNull false
                when (StreamHealthProber.probe(candidateUrl, allowVideoMime = false)) {
                    StreamHealthProber.Verdict.RATE_LIMITED -> return@withContext null
                    StreamHealthProber.Verdict.REFUSED -> false
                    else -> true
                }
            }
            val fallbackVideo = if (chosen == null) {
                extractor.videoStreams.firstOrNull { it.isVideoOnly == false && !it.content.isNullOrBlank() }
            } else null
            val url = chosen?.content ?: fallbackVideo?.content ?: return@withContext null
            val isOpus = chosen?.codec?.contains("opus", ignoreCase = true) == true
            val bitrateKbps = if ((chosen?.bitrate ?: 0) > 0) chosen!!.bitrate / 1000 else 160
            val durSec = runCatching { extractor.length.toInt() }.getOrNull()?.takeIf { it > 0 }

            SourceStream(
                url = url,
                format = StreamFormat(
                    codec = if (isOpus) "opus" else "aac",
                    kbps = bitrateKbps,
                    sampleRateHz = 48000,
                    isLossless = false
                ),
                headers = YouTubeInnertubeResolver.clientHeadersForStreamUrl(url),
                durationSec = durSec,
                sourceConfigId = configId
            )
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ObsidianLog.w(TAG, "YouTube stream extraction failed for $trackId: ${e.message}")
            null
        }
    }
}
