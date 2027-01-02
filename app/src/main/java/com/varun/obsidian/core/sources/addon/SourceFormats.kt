package com.varun.obsidian.core.sources.addon

import com.varun.obsidian.core.utils.ObsidianLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

sealed interface DetectedFormat {
    data class Addon(val manifest: AddonManifest, val baseUrl: String) : DetectedFormat
    data class Unsupported(val reason: String) : DetectedFormat
}

object SourceFormats {
    private const val TAG = "SourceFormats"

    private val httpClient = com.varun.obsidian.core.network.NetworkModule.sharedClient.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor { chain ->
            val req = chain.request()
            val base = req.tag(String::class.java) ?: AddonClient.normalizeBase(req.url.toString())
            AddonClient.followRedirectsPreservingPrefix(chain, base, req)
        }
        .build()

    suspend fun identify(rawUrl: String): Result<DetectedFormat> = withContext(Dispatchers.IO) {
        val trimmed = rawUrl.trim()
        val url = when {
            trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            trimmed.isNotBlank() -> "https://$trimmed"
            else -> return@withContext Result.success(DetectedFormat.Unsupported("URL cannot be empty"))
        }

        val parsedInput = url.toHttpUrlOrNull()
        if (parsedInput == null) {
            return@withContext Result.success(
                DetectedFormat.Unsupported("Invalid web address: $url")
            )
        }
        if (!AddonClient.isAllowedUrlScheme(parsedInput)) {
            return@withContext Result.success(
                DetectedFormat.Unsupported("HTTPS required — plain http:// is not allowed for remote addons")
            )
        }

        val base = AddonClient.normalizeBase(url)
        val isDocument = url.substringBefore('?').endsWith(".json", ignoreCase = true)

        // When a user explicitly pastes a .json / manifest.json URL, never silently ignore 404/error
        // by falling back to other paths — verify that exact manifest document directly.
        if (isDocument) {
            val body = fetch(url, base).getOrElse { failure ->
                return@withContext Result.failure(failure)
            }
            val detected = detect(body, base).let { result ->
                if (result is DetectedFormat.Addon) {
                    val query = parsedInput.encodedQuery?.takeIf { it.isNotBlank() }
                    val resolvedBase = if (query != null && !result.baseUrl.contains('?')) {
                        "${result.baseUrl}?$query"
                    } else {
                        result.baseUrl
                    }
                    result.copy(baseUrl = resolvedBase)
                } else {
                    result
                }
            }
            return@withContext Result.success(detected)
        }

        val attempts = buildList {
            add(AddonClient.manifestUrl(base))
            add(base)
            add("$base/info")
            add("$base/health")
            val baseNoQuery = base.substringBefore('?')
            val queryPart = parsedInput.encodedQuery?.takeIf { it.isNotBlank() }
            val subsonicUrl = buildString {
                append(baseNoQuery.trimEnd('/'))
                if (!baseNoQuery.endsWith("/rest", ignoreCase = true)) append("/rest")
                append("/ping.view?")
                if (queryPart != null) {
                    append(queryPart)
                    if (!queryPart.contains("f=")) append("&f=json")
                } else {
                    append("f=json&v=1.16.1&c=Obsidian")
                }
            }
            add(subsonicUrl)
            add("$baseNoQuery/System/Info/Public")
        }.distinct()

        var lastFailure: Throwable? = null
        var primaryFailure: Throwable? = null
        var firstUnsupported: DetectedFormat.Unsupported? = null

        for ((index, attempt) in attempts.withIndex()) {
            val bodyResult = fetch(attempt, base)
            val body = bodyResult.getOrElse { failure ->
                if (index == 0) primaryFailure = failure
                val httpCode = (failure as? AddonClient.HttpStatusException)?.code
                if (index == 0 && (httpCode == 401 || httpCode == 403)) {
                    return@withContext Result.failure(failure)
                }
                lastFailure = failure
                null
            } ?: continue

            when (val found = detect(body, base)) {
                is DetectedFormat.Unsupported -> {
                    firstUnsupported = firstUnsupported ?: found
                }
                is DetectedFormat.Addon -> {
                    val query = url.toHttpUrlOrNull()?.encodedQuery?.takeIf { it.isNotBlank() }
                    val resolvedBase = if (query != null && !found.baseUrl.contains('?')) {
                        "${found.baseUrl}?$query"
                    } else {
                        found.baseUrl
                    }
                    return@withContext Result.success(found.copy(baseUrl = resolvedBase))
                }
            }
        }

        // Fallback: If no manifest was readable, probe /search directly
        val storedBase = AddonClient.normalizeStoredUrl(url)
        val probed = AddonClient(storedBase).probeSearch(forceRefresh = true)
        if (probed.isSuccess) {
            ObsidianLog.d(TAG, "No manifest found, but /search responded at $storedBase")
            return@withContext Result.success(
                DetectedFormat.Addon(manifest = synthesised(base), baseUrl = storedBase)
            )
        }

        firstUnsupported?.let { return@withContext Result.success(it) }
        val searchFailure = probed.exceptionOrNull()
        val chosenFailure = searchFailure ?: primaryFailure ?: lastFailure
            ?: IllegalStateException("Could not connect to server at $base")
        Result.failure(chosenFailure)
    }

    fun detect(body: String, baseUrl: String): DetectedFormat {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) {
            return DetectedFormat.Unsupported("Empty response from server")
        }
        if (trimmed.startsWith("[")) {
            return DetectedFormat.Unsupported("That JSON is a list, but an addon manifest must be a JSON object")
        }
        if (!trimmed.startsWith("{")) {
            return DetectedFormat.Unsupported("Address did not return valid JSON")
        }

        val json = runCatching { JSONObject(trimmed) }.getOrNull()
            ?: return DetectedFormat.Unsupported("Invalid JSON structure")

        AddonClient.extractErrorMessage(json)?.let { errorMsg ->
            return DetectedFormat.Unsupported(errorMsg)
        }

        val looksLikeManifest = json.has("resources") ||
            json.has("subsonic-response") ||
            (json.has("ServerName") && json.has("Id") && json.has("Version")) ||
            json.has("endpoints") ||
            json.has("capabilities") ||
            (json.has("id") && (json.has("name") || json.has("version")))

        if (looksLikeManifest) {
            val manifest = runCatching { AddonManifest.fromJson(json) }.getOrNull()
                ?: return DetectedFormat.Unsupported("Addon manifest could not be parsed")

            if (manifest.resources.isNotEmpty() && !manifest.isPlayable) {
                val declared = manifest.resources.joinToString(", ")
                return DetectedFormat.Unsupported("Addon declares [$declared] — Obsidian requires search capability")
            }
            return DetectedFormat.Addon(manifest, baseUrl)
        }

        return DetectedFormat.Unsupported("Unrecognized JSON object — not an addon manifest")
    }

    private fun synthesised(base: String): AddonManifest {
        val host = base.toHttpUrlOrNull()?.host.orEmpty().ifBlank { base }
        return AddonManifest(
            id = base,
            name = host,
            resources = listOf("search", "stream")
        )
    }

    private fun fetch(url: String, baseUrl: String): Result<String> = runCatching {
        val req = Request.Builder()
            .url(url)
            .tag(String::class.java, baseUrl)
            .header("Accept", "application/json")
            .header("User-Agent", "Obsidian/1.0")
            .build()
        httpClient.newCall(req).execute().use { response ->
            if (!response.isSuccessful) {
                throw AddonClient.HttpStatusException(response.code, "HTTP ${response.code}")
            }
            val body = response.body?.string().orEmpty()
            if (body.isBlank()) throw IllegalStateException("Empty response body")
            body
        }
    }
}
