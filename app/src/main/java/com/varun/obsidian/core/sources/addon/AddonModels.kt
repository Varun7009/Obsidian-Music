package com.varun.obsidian.core.sources.addon

import org.json.JSONObject
import java.util.Locale

data class AddonSetting(
    val key: String = "",
    val defaultValue: String? = null,
    val options: List<String> = emptyList(),
)

private val ADDON_ATMOS_HINT = Regex(
    """atmos|dolby|eac3[_-]?joc|e-?ac-?3|ec-?3|ac-?4|ac4|joc|dd\+|ddp|true-?hd|360\s*ra|spatial""",
    RegexOption.IGNORE_CASE
)
private val ADDON_LOSSLESS_QUALITY_HINT = Regex(
    """hi[_-]?res|hires|24[_-]?bit|lossless|studio[_\s-]?master|master[_\s-]?quality""",
    RegexOption.IGNORE_CASE
)
private val ADDON_HI_RES_QUALITY_HINT = Regex(
    """hi[_-]?res|hires|24[_-]?bit|studio[_\s-]?master|master[_\s-]?quality""",
    RegexOption.IGNORE_CASE
)

enum class AddonProtocol {
    REST,
    OPENSUBSONIC,
    JELLYFIN,
}

data class AddonManifest(
    val id: String = "",
    val name: String = "",
    val version: String = "",
    val resources: List<String> = emptyList(),
    val settings: List<AddonSetting> = emptyList(),
    val downloadsAllowed: Boolean = true,
    val requiresLosslessOutput: Boolean = false,
    val protocol: AddonProtocol = AddonProtocol.REST,
    val capabilitiesLossless: Boolean = false,
    val capabilitiesHiRes: Boolean = false,
    val capabilitiesDolbyAtmos: Boolean = false,
) {
    val displayName: String get() = name.ifBlank { id }
    val isPlayable: Boolean get() = resources.isEmpty() || resources.any { it.equals("search", ignoreCase = true) }

    val supportsDolbyAtmos: Boolean
        get() {
            if (capabilitiesDolbyAtmos) return true
            val atmosSetting = settings.firstOrNull { it.key.equals("atmos", ignoreCase = true) }
            if (atmosSetting != null) {
                val disabled = setOf("off", "false", "0", "no", "none", "never", "disabled")
                val hasActiveOpt = atmosSetting.options.any { it.trim().lowercase(Locale.ROOT) !in disabled }
                val defaultActive = atmosSetting.defaultValue?.trim()?.lowercase(Locale.ROOT)?.let { it !in disabled } == true
                if (hasActiveOpt || defaultActive || atmosSetting.options.isEmpty()) return true
            }
            val qualitySetting = settings.firstOrNull { it.key.equals("quality", ignoreCase = true) }
            if (qualitySetting != null) {
                val allOpts = qualitySetting.options + listOfNotNull(qualitySetting.defaultValue)
                if (allOpts.any { ADDON_ATMOS_HINT.containsMatchIn(it) }) return true
            }
            return false
        }

    val supportsHiRes: Boolean
        get() {
            if (capabilitiesHiRes) return true
            val qualitySetting = settings.firstOrNull { it.key.equals("quality", ignoreCase = true) } ?: return false
            val allOpts = qualitySetting.options + listOfNotNull(qualitySetting.defaultValue)
            return allOpts.any { opt ->
                val trimmed = opt.trim()
                ADDON_HI_RES_QUALITY_HINT.containsMatchIn(trimmed) ||
                    trimmed.equals("max", ignoreCase = true) ||
                    trimmed.equals("master", ignoreCase = true)
            }
        }

    val supportsLossless: Boolean
        get() {
            if (capabilitiesLossless || requiresLosslessOutput || supportsHiRes) return true
            if (protocol == AddonProtocol.OPENSUBSONIC || protocol == AddonProtocol.JELLYFIN) return true
            val qualitySetting = settings.firstOrNull { it.key.equals("quality", ignoreCase = true) } ?: return false
            val allOpts = qualitySetting.options + listOfNotNull(qualitySetting.defaultValue)
            return allOpts.any { opt ->
                ADDON_LOSSLESS_QUALITY_HINT.containsMatchIn(opt) ||
                    com.varun.obsidian.core.sources.NerdStats.isLosslessMime(opt)
            }
        }

    companion object {
        private fun optFlexibleBoolean(json: JSONObject, key: String, defaultValue: Boolean): Boolean {
            if (!json.has(key) || json.isNull(key)) return defaultValue
            return when (val v = json.opt(key)) {
                is Boolean -> v
                is Number -> v.toInt() != 0
                is String -> when (v.trim().lowercase(Locale.ROOT)) {
                    "true", "1", "yes" -> true
                    "false", "0", "no" -> false
                    else -> defaultValue
                }
                else -> defaultValue
            }
        }

        fun fromJson(json: JSONObject): AddonManifest {
            // OpenSubsonic / Subsonic ping response envelope
            val subsonic = json.optJSONObject("subsonic-response")
            if (subsonic != null) {
                val status = subsonic.optString("status", "")
                if (status.equals("ok", ignoreCase = true)) {
                    val serverType = subsonic.optString("type", "OpenSubsonic").ifBlank { "OpenSubsonic" }
                    val ver = subsonic.optString("serverVersion", subsonic.optString("version", ""))
                    return AddonManifest(
                        id = serverType.lowercase(Locale.ROOT),
                        name = serverType,
                        version = ver,
                        resources = listOf("search", "stream"),
                        downloadsAllowed = true,
                        requiresLosslessOutput = false,
                        protocol = AddonProtocol.OPENSUBSONIC,
                    )
                }
            }

            // Jellyfin / Emby /System/Info/Public response
            if (json.has("ServerName") && json.has("Id") && json.has("Version")) {
                return AddonManifest(
                    id = json.optString("Id", "jellyfin"),
                    name = json.optString("ServerName", "Jellyfin").ifBlank { "Jellyfin" },
                    version = json.optString("Version", ""),
                    resources = listOf("search", "stream"),
                    downloadsAllowed = true,
                    requiresLosslessOutput = false,
                    protocol = AddonProtocol.JELLYFIN,
                )
            }

            val resourcesList = mutableListOf<String>()
            json.optJSONArray("resources")?.let { arr ->
                for (i in 0 until arr.length()) {
                    resourcesList.add(arr.optString(i))
                }
            }
            if (resourcesList.isEmpty()) {
                val capObj = json.optJSONObject("capabilities") ?: json.optJSONObject("endpoints")
                if (capObj != null) {
                    if (capObj.opt("search") != null && capObj.opt("search") != false) resourcesList.add("search")
                    if (capObj.opt("stream") != null && capObj.opt("stream") != false) resourcesList.add("stream")
                }
            }
            val settingsList = mutableListOf<AddonSetting>()
            json.optJSONArray("settings")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val sObj = arr.optJSONObject(i) ?: continue
                    val key = sObj.optString("key", "").trim()
                    if (key.isBlank()) continue
                    val defVal = if (sObj.has("default")) sObj.opt("default")?.toString()?.trim() else null
                    val optionsList = mutableListOf<String>()
                    sObj.optJSONArray("options")?.let { optArr ->
                        for (j in 0 until optArr.length()) {
                            val optObj = optArr.optJSONObject(j)
                            val v = optObj?.opt("value")?.toString() ?: optArr.optString(j)
                            if (v.isNotBlank()) optionsList.add(v)
                        }
                    }
                    settingsList.add(AddonSetting(key = key, defaultValue = defVal, options = optionsList))
                }
            }
            val capObj = json.optJSONObject("capabilities")
            val capDownloads = when {
                json.has("allowDownloads") && !json.isNull("allowDownloads") ->
                    optFlexibleBoolean(json, "allowDownloads", true)
                json.has("downloads") && !json.isNull("downloads") ->
                    optFlexibleBoolean(json, "downloads", true)
                capObj != null && capObj.has("allowDownloads") ->
                    optFlexibleBoolean(capObj, "allowDownloads", true)
                capObj != null && capObj.has("downloads") ->
                    optFlexibleBoolean(capObj, "downloads", true)
                else -> true
            }
            val capLossless = optFlexibleBoolean(json, "lossless", false) ||
                (capObj != null && optFlexibleBoolean(capObj, "lossless", false))
            val capHiRes = optFlexibleBoolean(json, "hiRes", false) ||
                optFlexibleBoolean(json, "hi_res", false) ||
                (capObj != null && (optFlexibleBoolean(capObj, "hiRes", false) || optFlexibleBoolean(capObj, "hi_res", false)))
            val capAtmos = optFlexibleBoolean(json, "atmos", false) ||
                optFlexibleBoolean(json, "dolbyAtmos", false) ||
                optFlexibleBoolean(json, "dolby_atmos", false) ||
                (capObj != null && (
                    optFlexibleBoolean(capObj, "atmos", false) ||
                        optFlexibleBoolean(capObj, "dolbyAtmos", false) ||
                        optFlexibleBoolean(capObj, "dolby_atmos", false)
                    ))

            return AddonManifest(
                id = json.optString("id", ""),
                name = json.optString("name", ""),
                version = json.optString("version", ""),
                resources = resourcesList,
                settings = settingsList,
                downloadsAllowed = capDownloads,
                requiresLosslessOutput = optFlexibleBoolean(json, "checkValidLossless", false),
                protocol = AddonProtocol.REST,
                capabilitiesLossless = capLossless,
                capabilitiesHiRes = capHiRes,
                capabilitiesDolbyAtmos = capAtmos,
            )
        }
    }
}

data class AddonTrack(
    val id: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val durationSec: Int? = null,
    val artworkURL: String? = null,
    val format: String = "",
    val audioQuality: String = "",
    val streamURL: String? = null,
    val isDolbyAtmos: Boolean = false,
    val isrc: String? = null,
) {
    val isHiRes: Boolean
        get() = !isDolbyAtmos && (
            ADDON_HI_RES_QUALITY_HINT.containsMatchIn("$format $audioQuality") ||
                audioQuality.trim().equals("MAX", ignoreCase = true) ||
                audioQuality.trim().equals("MASTER", ignoreCase = true)
            )

    val isLossless: Boolean
        get() = !isDolbyAtmos && (
            isHiRes ||
                com.varun.obsidian.core.sources.NerdStats.isLosslessMime(format) ||
                com.varun.obsidian.core.sources.NerdStats.isLosslessMime(audioQuality) ||
                ADDON_LOSSLESS_QUALITY_HINT.containsMatchIn("$format $audioQuality")
            )

    companion object {
        private fun optNonBlankString(json: JSONObject, vararg keys: String): String {
            for (key in keys) {
                if (!json.has(key) || json.isNull(key)) continue
                val value = json.opt(key)
                if (value is String) {
                    val clean = value.trim()
                    if (clean.isNotEmpty()) return clean
                } else if (value is Number) {
                    return value.toString()
                }
            }
            return ""
        }

        private fun extractNameField(json: JSONObject, vararg keys: String): String {
            for (key in keys) {
                if (!json.has(key) || json.isNull(key)) continue
                when (val raw = json.opt(key)) {
                    is String -> raw.trim().takeIf { it.isNotEmpty() }?.let { return it }
                    is JSONObject -> {
                        optNonBlankString(raw, "name", "title", "artistName", "Name")
                            .takeIf { it.isNotEmpty() }
                            ?.let { return it }
                    }
                    is org.json.JSONArray -> {
                        val names = buildList {
                            for (i in 0 until raw.length()) {
                                when (val el = raw.opt(i)) {
                                    is String -> el.trim().takeIf { it.isNotEmpty() }?.let(::add)
                                    is JSONObject -> optNonBlankString(el, "name", "title", "Name")
                                        .takeIf { it.isNotEmpty() }
                                        ?.let(::add)
                                }
                            }
                        }
                        if (names.isNotEmpty()) return names.joinToString(", ")
                    }
                }
            }
            return ""
        }

        fun fromJson(json: JSONObject): AddonTrack {
            val durMs = listOf("durationMs", "duration_ms")
                .firstNotNullOfOrNull { key -> json.optDouble(key, 0.0).takeIf { it > 0 } }
            val runTimeTicks = json.optLong("RunTimeTicks", 0L).takeIf { it > 0L }
            val durSecField = listOf("duration", "durationSec", "duration_sec", "length")
                .firstNotNullOfOrNull { key -> json.optDouble(key, 0.0).takeIf { it > 0 } }
            val dur = when {
                durMs != null -> (durMs / 1000.0).toInt().coerceAtLeast(1)
                runTimeTicks != null -> (runTimeTicks / 10_000_000L).toInt().coerceAtLeast(1)
                durSecField != null -> durSecField.toInt().coerceAtLeast(1)
                else -> null
            }

            val fmt = optNonBlankString(json, "format", "suffix", "codec", "container", "Container")
            val quality = optNonBlankString(json, "audioQuality", "quality", "bitRate", "bitrate")
            val audioMode = optNonBlankString(json, "audioMode", "channelLayout")
            val tagHints = buildList {
                listOf(
                    json.optJSONObject("mediaMetadata")?.optJSONArray("tags"),
                    json.optJSONArray("audioModes"),
                    json.optJSONArray("tags"),
                ).forEach { arr ->
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            arr.optString(i).trim().takeIf { it.isNotEmpty() }?.let(::add)
                        }
                    }
                }
            }.joinToString(" ")
            val atmos = json.optBoolean("atmos", false) ||
                json.optBoolean("isDolbyAtmos", false) ||
                ADDON_ATMOS_HINT.containsMatchIn("$fmt $quality $audioMode $tagHints")

            val id = optNonBlankString(json, "id", "trackId", "track_id", "songId", "song_id", "videoId", "Id")
            val title = optNonBlankString(json, "title", "name", "trackName", "Name")
            val artist = extractNameField(json, "artist", "artistName", "artists", "Artists", "albumArtist", "uploader", "author")
            val album = extractNameField(json, "album", "albumName", "albumTitle", "Album")
            val artwork = optNonBlankString(
                json,
                "artworkURL",
                "artworkUrl",
                "albumArtworkURL",
                "coverArt",
                "cover",
                "thumbnail",
                "thumbnailUrl",
                "image"
            ).ifBlank { null }

            return AddonTrack(
                id = id,
                title = title,
                artist = artist,
                album = album,
                durationSec = dur,
                artworkURL = artwork,
                format = fmt,
                audioQuality = quality,
                streamURL = optNonBlankString(json, "streamURL", "streamUrl", "url").ifBlank { null },
                isDolbyAtmos = atmos,
                isrc = optNonBlankString(json, "isrc", "ISRC").ifBlank { null },
            )
        }
    }
}

data class AddonStream(
    val url: String = "",
    val format: String = "",
    val quality: String = "",
    val streamQuality: String = "",
    val audioQuality: String = "",
    val codec: String? = null,
    val fileCodec: String? = null,
    val container: String? = null,
    val containerFormat: String? = null,
    val manifest: String? = null,
    val manifestMimeType: String? = null,
    val mediaType: String? = null,
    val mimeType: String? = null,
    val sampleRate: Double? = null,
    val bitDepth: Double? = null,
    val bitrate: Double? = null,
    val audioMode: String? = null,
    val isEncrypted: Boolean = false,
    val error: String? = null,
    val headers: Map<String, String> = emptyMap(),
) {
    val statedCodec: String?
        get() = (codec?.ifBlank { null } ?: fileCodec?.ifBlank { null })?.lowercase(Locale.ROOT)

    val statedContainer: String?
        get() = (container?.ifBlank { null } ?: containerFormat?.ifBlank { null })?.lowercase(Locale.ROOT)

    val qualityText: String
        get() = "$quality $streamQuality $audioQuality $format"

    val resolvedStreamUrl: String?
        get() {
            url.trim().takeIf { it.isNotEmpty() }?.let { return it }
            val rawManifest = manifest?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            if (rawManifest.startsWith("data:", ignoreCase = true) ||
                rawManifest.startsWith("http://", ignoreCase = true) ||
                rawManifest.startsWith("https://", ignoreCase = true)
            ) {
                return rawManifest
            }
            val declaredMime = listOfNotNull(manifestMimeType, mimeType, mediaType)
                .map { it.trim().lowercase(Locale.ROOT) }
                .firstOrNull { it.contains("dash") || it.contains("mpd") || it.contains("mpegurl") || it.contains("hls") }
            if (rawManifest.startsWith("<") || rawManifest.startsWith("#EXTM3U", ignoreCase = true)) {
                val mime = declaredMime ?: if (rawManifest.startsWith("#EXTM3U", ignoreCase = true)) {
                    "application/vnd.apple.mpegurl"
                } else {
                    "application/dash+xml"
                }
                val b64 = java.util.Base64.getEncoder().encodeToString(rawManifest.toByteArray(Charsets.UTF_8))
                return "data:$mime;base64,$b64"
            }
            val decoded = runCatching {
                String(java.util.Base64.getDecoder().decode(rawManifest), Charsets.UTF_8)
            }.getOrNull()?.trimStart()
            if (decoded != null && (decoded.startsWith("<") || decoded.startsWith("#EXTM3U", ignoreCase = true) || declaredMime != null)) {
                val mime = when {
                    declaredMime?.contains("mpegurl") == true || declaredMime?.contains("hls") == true -> "application/vnd.apple.mpegurl"
                    declaredMime?.contains("dash") == true || declaredMime?.contains("mpd") == true -> "application/dash+xml"
                    decoded.startsWith("#EXTM3U", ignoreCase = true) -> "application/vnd.apple.mpegurl"
                    else -> "application/dash+xml"
                }
                return "data:$mime;base64,$rawManifest"
            }
            return null
        }

    val transport: String?
        get() {
            val candidates = listOfNotNull(
                manifestMimeType,
                mimeType,
                mediaType,
                statedContainer,
                format.ifBlank { null },
                manifest?.take(64)?.ifBlank { null },
                resolvedStreamUrl?.take(128)
            )
            for (raw in candidates) {
                val lower = raw.lowercase(Locale.ROOT).trim()
                if (lower.startsWith("#extm3u") ||
                    lower.contains("mpegurl") ||
                    lower == "hls" ||
                    lower == "m3u8" ||
                    lower.contains(".m3u8")
                ) {
                    return "hls"
                }
                if (lower.contains("<mpd") ||
                    lower.contains("dash+xml") ||
                    lower == "dash" ||
                    lower == "mpd" ||
                    lower.contains(".mpd")
                ) {
                    return "dash"
                }
            }
            return null
        }

    val sampleRateHz: Int?
        get() = sampleRate?.takeIf { it > 0 }?.let {
            if (it < 1000) (it * 1000).toInt() else it.toInt()
        } ?: KHZ_LABEL.find(qualityText)?.groupValues?.get(1)?.toDoubleOrNull()
            ?.takeIf { it > 0 }?.let { (it * 1000).toInt() }

    val bits: Int?
        get() = bitDepth?.takeIf { it > 0 }?.toInt()
            ?: BIT_DEPTH_LABEL.find(qualityText)?.groupValues?.get(1)?.toIntOrNull()
                ?.takeIf { it in 8..32 }

    val kbps: Int?
        get() = bitrate?.takeIf { it > 0 }?.let { if (it > 3000) (it / 1000).toInt() else it.toInt() }
            ?: KBPS_LABEL.find(qualityText)?.groupValues?.get(1)?.toIntOrNull()

    val isDolbyAtmos: Boolean
        get() = ADDON_ATMOS_HINT.containsMatchIn(
            "$format $qualityText ${audioMode.orEmpty()} ${statedCodec.orEmpty()} ${mimeType.orEmpty()}"
        )

    val isLossless: Boolean
        get() = !isDolbyAtmos && (
            com.varun.obsidian.core.sources.NerdStats.isLosslessMime(format) ||
                com.varun.obsidian.core.sources.NerdStats.isLosslessMime(statedCodec) ||
                com.varun.obsidian.core.sources.NerdStats.isLosslessMime(statedContainer) ||
                com.varun.obsidian.core.sources.NerdStats.isLosslessMime(qualityText) ||
                ADDON_LOSSLESS_QUALITY_HINT.containsMatchIn("$format $qualityText") ||
                (bits != null && bits!! >= 16 && (sampleRateHz ?: 0) >= 44100)
            )

    companion object {
        private val KBPS_LABEL = Regex("""(\d{2,4})\s*kbps""", RegexOption.IGNORE_CASE)
        private val KHZ_LABEL = Regex("""([\d.]+)\s*kHz""", RegexOption.IGNORE_CASE)
        private val BIT_DEPTH_LABEL = Regex("""(\d{1,2})\s*-?\s*bit""", RegexOption.IGNORE_CASE)

        private fun streamScore(candidate: AddonStream, tier: String, wantsDolbyAtmos: Boolean): Int {
            if (candidate.isEncrypted || !candidate.error.isNullOrBlank()) return Int.MIN_VALUE
            if (candidate.resolvedStreamUrl.isNullOrBlank()) return Int.MIN_VALUE

            if (wantsDolbyAtmos && candidate.isDolbyAtmos) return 100_000 + (candidate.kbps ?: 768)
            val isLowTier = tier.equals("low", ignoreCase = true)
            if (isLowTier) {
                val bw = candidate.kbps ?: if (candidate.isLossless) 900 else 160
                return 10_000 - bw
            }
            if (candidate.isLossless) {
                val depth = candidate.bits ?: 16
                val rate = candidate.sampleRateHz ?: 44_100
                return 50_000 + depth * 100 + (rate / 1000)
            }
            return 20_000 + (candidate.kbps ?: 192)
        }

        fun fromStreamResponse(
            json: JSONObject,
            tier: String = "lossless",
            wantsDolbyAtmos: Boolean = false,
        ): AddonStream {
            val unwrapped = when {
                listOf("url", "streamUrl", "streamURL", "stream_url", "link", "src", "manifest", "streams", "sources", "urls", "formats", "qualities")
                    .any { json.has(it) && !json.isNull(it) } -> json
                json.optJSONObject("data") != null -> json.optJSONObject("data")!!
                json.optJSONObject("result") != null -> json.optJSONObject("result")!!
                else -> json
            }

            val arrayCandidateKey = listOf("streams", "sources", "urls", "formats", "qualities")
                .firstOrNull { key -> (unwrapped.optJSONArray(key)?.length() ?: 0) > 0 }
            if (arrayCandidateKey != null) {
                val arr = unwrapped.optJSONArray(arrayCandidateKey)!!
                val parsed = buildList {
                    for (i in 0 until arr.length()) {
                        when (val entry = arr.opt(i)) {
                            is JSONObject -> add(fromJson(entry))
                            is String -> entry.trim().takeIf { it.isNotEmpty() }?.let { add(AddonStream(url = it)) }
                        }
                    }
                }
                val best = parsed.maxByOrNull { streamScore(it, tier, wantsDolbyAtmos) }
                if (best != null) return best
            }
            return fromJson(unwrapped)
        }

        fun fromJson(json: JSONObject): AddonStream {
            val encryptedVal = json.opt("encrypted")
            val isEnc = when (encryptedVal) {
                is Boolean -> encryptedVal
                is String -> encryptedVal.isNotBlank() && !encryptedVal.equals("false", ignoreCase = true) && !encryptedVal.equals("none", ignoreCase = true)
                else -> false
            }

            val resolvedUrl = listOf("url", "streamUrl", "streamURL", "stream_url", "link", "src", "manifestUrl", "mpdUrl", "hlsUrl")
                .firstNotNullOfOrNull { key -> json.optString(key, "").trim().ifBlank { null } }
                .orEmpty()

            val parsedHeaders = linkedMapOf<String, String>()
            val headersObj = json.optJSONObject("headers")
                ?: json.optJSONObject("requestHeaders")
                ?: json.optJSONObject("httpHeaders")
            if (headersObj != null) {
                val keys = headersObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()?.trim().orEmpty()
                    val value = headersObj.optString(key, "").trim()
                    if (key.isNotEmpty() && value.isNotEmpty()) {
                        parsedHeaders[key] = value
                    }
                }
            }

            val rawSampleRate = listOf("sampleRate", "sampleRateHz", "sample_rate")
                .firstNotNullOfOrNull { json.optDouble(it, 0.0).takeIf { v -> v > 0 } }
            val rawBitDepth = listOf("bitDepth", "bit_depth", "bitsPerSample")
                .firstNotNullOfOrNull { json.optDouble(it, 0.0).takeIf { v -> v > 0 } }
            val rawBitrate = listOf("bitrate", "kbps")
                .firstNotNullOfOrNull { json.optDouble(it, 0.0).takeIf { v -> v > 0 } }
                ?.let { br -> if (br >= 20_000.0) br / 1000.0 else br }

            return AddonStream(
                url = resolvedUrl,
                format = json.optString("format", ""),
                quality = json.optString("quality", ""),
                streamQuality = json.optString("streamQuality", ""),
                audioQuality = json.optString("audioQuality", ""),
                codec = json.optString("codec", "").ifBlank { null },
                fileCodec = json.optString("fileCodec", "").ifBlank { null },
                container = json.optString("container", "").ifBlank { null },
                containerFormat = json.optString("containerFormat", "").ifBlank { null },
                manifest = json.optString("manifest", "").ifBlank { null },
                manifestMimeType = json.optString("manifestMimeType", json.optString("manifest_mime_type", "")).ifBlank { null },
                mediaType = json.optString("mediaType", "").ifBlank { null },
                mimeType = json.optString("mimeType", "").ifBlank { null },
                sampleRate = rawSampleRate,
                bitDepth = rawBitDepth,
                bitrate = rawBitrate,
                audioMode = json.optString("audioMode", "").ifBlank { null },
                isEncrypted = isEnc,
                error = json.optString("error", "").ifBlank { null },
                headers = parsedHeaders
            )
        }
    }
}
