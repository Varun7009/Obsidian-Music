package com.varun.obsidian.core.network

import com.varun.obsidian.core.sources.YouTubeInnertubeResolver
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import okhttp3.CacheControl
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

class BasicDownloader(@Suppress("UNUSED_PARAMETER") cacheDir: File? = null) : Downloader() {
    companion object {
        private const val NEXT_ENDPOINT = "/youtubei/v1/next"
        private const val EMPTY_NEXT_RESPONSE =
            """{"responseContext":{},"contents":{},"currentVideoEndpoint":{},"trackingParams":""}"""
        private const val DEFAULT_BROWSER_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"

        @Volatile
        private var initialized = false

        @Synchronized
        fun ensureInitialized(cacheDir: File? = null) {
            // Do NOT force setFetchIosClient(true): let the extractor use its
            // default VisionOS/Web extraction. Forcing iOS produced c=IOS URLs that failed
            // HTTP 403 on every fallback retry in live device logs.
            runCatching {
                org.schabi.newpipe.extractor.services.youtube.extractors.YoutubeStreamExtractor
                    .setFetchIosClient(false)
            }
            runCatching {
                org.schabi.newpipe.extractor.services.youtube.extractors.YoutubeStreamExtractor
                    .setPoTokenProvider(com.varun.obsidian.core.sources.ObsidianPoTokenBridge)
            }
            if (!initialized || org.schabi.newpipe.extractor.NewPipe.getDownloader() == null) {
                org.schabi.newpipe.extractor.NewPipe.init(BasicDownloader(cacheDir))
                initialized = true
            }
        }
    }

    private val downloaderPool = ConnectionPool(4, 30, TimeUnit.SECONDS).also {
        NetworkModule.registerConnectionPool(it)
    }

    private val client = NetworkModule.sharedClient.newBuilder()
        .connectionPool(downloaderPool)
        // Short ping + 5s callTimeout
        // so stale pooled HTTP/2 sockets fail fast and retry on a fresh socket.
        .pingInterval(5, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
        .build()

    class RateLimitedException(
        val retryAfter: String?,
        val url: String,
    ) : IOException("HTTP 429 rate limited")

    @Throws(IOException::class, ReCaptchaException::class)
    override fun execute(request: Request): Response {
        // Skip the unrelated `next` endpoint when building StreamExtractor to prevent long stalls.
        if (NEXT_ENDPOINT in request.url()) {
            return Response(200, "OK", emptyMap(), EMPTY_NEXT_RESPONSE, request.url())
        }
        val playbackRequest = YouTubeInnertubeResolver.isYouTubeMediaHost(request.url()) &&
            (request.url().contains("/watch?") || request.url().contains("/youtubei/v1/player"))
        if (playbackRequest && YouTubeInnertubeResolver.isPlaybackRequestRateLimited()) {
            throw RateLimitedException(null, request.url())
        }
        client.newCall(buildOkHttpRequest(request)).execute().use { response ->
            if (response.code == 429) {
                if (playbackRequest) YouTubeInnertubeResolver.recordPlaybackRateLimit(response.header("Retry-After"))
                throw RateLimitedException(response.header("Retry-After"), request.url())
            }
            return response.toNewPipeResponse(request)
        }
    }

    private fun okhttp3.Response.toNewPipeResponse(request: Request): Response {
        val responseBody = body?.string() ?: ""
        return Response(
            code,
            message,
            headers.toMultimap(),
            responseBody,
            request.url()
        )
    }

    private fun buildOkHttpRequest(request: Request): okhttp3.Request {
        val builder = okhttp3.Request.Builder()
            .cacheControl(CacheControl.FORCE_NETWORK)
            .method(request.httpMethod(), request.dataToSend()?.toRequestBody())
            .url(request.url())

        val hasExplicitUserAgent = request.headers().keys.any {
            it.equals("User-Agent", ignoreCase = true)
        }
        if (!hasExplicitUserAgent) {
            builder.header("User-Agent", DEFAULT_BROWSER_UA)
        }

        request.headers().forEach { (headerName, headerValueList) ->
            if (headerValueList.size > 1) {
                builder.removeHeader(headerName)
                headerValueList.forEach { headerValue ->
                    builder.addHeader(headerName, headerValue)
                }
            } else if (headerValueList.size == 1) {
                builder.header(headerName, headerValueList[0])
            }
        }
        return builder.build()
    }
}
