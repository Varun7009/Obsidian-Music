package com.varun.obsidian.core.sources

import com.varun.obsidian.core.data.local.UserPreferencesManager
import com.varun.obsidian.core.sources.addon.AddonClient
import com.varun.obsidian.core.sources.addon.AddonSource
import com.varun.obsidian.core.sources.addon.DetectedFormat
import com.varun.obsidian.core.sources.addon.SourceFormats
import com.varun.obsidian.core.utils.ObsidianLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

object SourceRegistry {

    private const val TAG = "SourceRegistry"

    private var prefsManager: UserPreferencesManager? = null

    private val _configs = MutableStateFlow<List<SourceConfig>>(emptyList())
    val configs: StateFlow<List<SourceConfig>> = _configs.asStateFlow()

    private val _healthTick = MutableStateFlow(0)
    val healthTick: StateFlow<Int> = _healthTick.asStateFlow()

    private val cachedAddonSources = java.util.concurrent.ConcurrentHashMap<String, AddonSource>()
    private val cachedMonochromeSources = java.util.concurrent.ConcurrentHashMap<String, com.varun.obsidian.core.sources.monochrome.MonochromeSource>()
    private val cachedJioSaavnSources = java.util.concurrent.ConcurrentHashMap<String, com.varun.obsidian.core.sources.jiosaavn.JioSaavnSource>()

    fun init(manager: UserPreferencesManager) {
        prefsManager = manager
        refreshConfigs()
    }

    fun refreshConfigs() {
        val manager = prefsManager ?: return
        val addons = loadAddons(manager.addonSourcesJson)
        val monochrome = SourceConfig(
            id = "monochrome",
            kind = SourceKind.MONOCHROME,
            label = "Native Lossless",
            enabled = manager.isMonochromeSelectedAnywhere,
            allowDownloads = manager.downloadQuality == com.varun.obsidian.core.download.DownloadQuality.MONOCHROME_LOSSLESS,
            checkValidLossless = manager.monochromeFocusQuality.isLosslessTier,
            supportsLossless = true,
            supportsHiRes = true,
            supportsDolbyAtmos = true,
        )
        val jioSaavn = SourceConfig(
            id = "jiosaavn",
            kind = SourceKind.JIOSAAVN,
            label = "JioSaavn",
            enabled = manager.jioSaavnEnabled
        )
        val youtube = SourceConfig(
            id = "youtube",
            kind = SourceKind.YOUTUBE,
            label = "YouTube Music",
            enabled = true
        )
        _configs.value = addons + listOf(monochrome, jioSaavn, youtube)
    }

    private fun loadAddons(jsonStr: String): List<SourceConfig> {
        return runCatching {
            val list = mutableListOf<SourceConfig>()
            val array = JSONArray(jsonStr)
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                list.add(
                    SourceConfig(
                        id = obj.optString("id", UUID.randomUUID().toString()),
                        kind = SourceKind.ADDON,
                        label = obj.optString("label", ""),
                        baseUrl = obj.optString("baseUrl", ""),
                        enabled = obj.optBoolean("enabled", true),
                        allowDownloads = obj.optBoolean("allowDownloads", true),
                        checkValidLossless = obj.optBoolean("checkValidLossless", false),
                        supportsLossless = obj.optBoolean("supportsLossless", false),
                        supportsHiRes = obj.optBoolean("supportsHiRes", false),
                        supportsDolbyAtmos = obj.optBoolean("supportsDolbyAtmos", false),
                        customHeaders = obj.optJSONObject("customHeaders")?.let { hdr ->
                            buildMap {
                                val keys = hdr.keys()
                                while (keys.hasNext()) {
                                    val k = keys.next()?.trim().orEmpty()
                                    val v = hdr.optString(k, "").trim()
                                    if (k.isNotEmpty() && v.isNotEmpty()) put(k, v)
                                }
                            }
                        } ?: emptyMap()
                    )
                )
            }
            list
        }.getOrElse { emptyList() }
    }

    private fun saveAddons(addons: List<SourceConfig>) {
        val manager = prefsManager ?: return
        val array = JSONArray()
        addons.forEach { cfg ->
            val obj = JSONObject().apply {
                put("id", cfg.id)
                put("label", cfg.label)
                put("baseUrl", cfg.baseUrl)
                put("enabled", cfg.enabled)
                put("allowDownloads", cfg.allowDownloads)
                put("checkValidLossless", cfg.checkValidLossless)
                put("supportsLossless", cfg.supportsLossless)
                put("supportsHiRes", cfg.supportsHiRes)
                put("supportsDolbyAtmos", cfg.supportsDolbyAtmos)
                if (cfg.customHeaders.isNotEmpty()) {
                    put("customHeaders", JSONObject(cfg.customHeaders))
                }
            }
            array.put(obj)
        }
        manager.addonSourcesJson = array.toString()
        val validKeys = addons.filter { it.baseUrl.isNotBlank() }.mapTo(HashSet()) { addonCacheKey(it) }
        cachedAddonSources.keys.retainAll(validKeys)
        refreshConfigs()
        _healthTick.value = _healthTick.value + 1
    }

    private fun addonCacheKey(cfg: SourceConfig): String =
        "${cfg.id}|${cfg.baseUrl}|${cfg.label}|${cfg.allowDownloads}|${cfg.checkValidLossless}|${cfg.customHeaders.hashCode()}"

    private fun addonSourceFor(cfg: SourceConfig): AddonSource =
        cachedAddonSources.computeIfAbsent(addonCacheKey(cfg)) {
            AddonSource(cfg) { _healthTick.value = _healthTick.value + 1 }
        }

    fun currentRuntimeHealth(config: SourceConfig): SourceHealth? {
        if (config.kind != SourceKind.ADDON || config.baseUrl.isBlank() || !config.enabled) return null
        return cachedAddonSources[addonCacheKey(config)]?.currentRuntimeHealth()
    }

    fun diagnoseConnectionError(error: Throwable): SourceHealth {
        val summary = AddonClient.describeError(error)
        return if (summary.isRejected) {
            SourceHealth.Rejected(summary.reason)
        } else {
            SourceHealth.Unreachable(summary.reason)
        }
    }

    fun add(config: SourceConfig) {
        val manager = prefsManager ?: return
        val current = loadAddons(manager.addonSourcesJson).toMutableList()
        val normalized = config.copy(baseUrl = AddonClient.normalizeStoredUrl(config.baseUrl))
        if (current.any { canonicalUrl(it.baseUrl) == canonicalUrl(normalized.baseUrl) }) return
        current.add(0, normalized)
        saveAddons(current)
    }

    fun update(config: SourceConfig) {
        val manager = prefsManager ?: return
        val normalized = config.copy(baseUrl = AddonClient.normalizeStoredUrl(config.baseUrl))
        val current = loadAddons(manager.addonSourcesJson).map {
            if (it.id == normalized.id) normalized else it
        }
        saveAddons(current)
    }

    fun addAddon(baseUrl: String, label: String = "") {
        add(
            SourceConfig(
                kind = SourceKind.ADDON,
                baseUrl = AddonClient.normalizeStoredUrl(baseUrl),
                label = label.trim()
            )
        )
    }

    fun removeAddon(id: String) {
        val manager = prefsManager ?: return
        val current = loadAddons(manager.addonSourcesJson).filterNot { it.id == id }
        saveAddons(current)
    }

    fun toggleSource(id: String, enabled: Boolean) {
        val manager = prefsManager ?: return
        if (id == "jiosaavn") {
            manager.jioSaavnEnabled = enabled
            refreshConfigs()
            return
        }
        if (id == "youtube") return // YouTube cannot be disabled
        val current = loadAddons(manager.addonSourcesJson).map {
            if (it.id == id) it.copy(enabled = enabled) else it
        }
        saveAddons(current)
    }

    fun reorderAddons(orderedIds: List<String>) {
        val manager = prefsManager ?: return
        val current = loadAddons(manager.addonSourcesJson)
        if (current.size < 2) return
        val byId = current.associateBy { it.id }
        val moved = orderedIds.mapNotNull(byId::get)
        val missed = current.filterNot { config -> moved.any { it.id == config.id } }
        val reordered = moved + missed
        if (reordered.map { it.id } == current.map { it.id }) return
        saveAddons(reordered)
    }

    suspend fun identify(url: String, existing: SourceConfig? = null): Result<SourceConfig> {
        val detected = SourceFormats.identify(url).getOrElse { return Result.failure(it) }
        return when (detected) {
            is DetectedFormat.Addon -> Result.success(
                (existing ?: SourceConfig(kind = SourceKind.ADDON)).copy(
                    kind = SourceKind.ADDON,
                    baseUrl = detected.baseUrl,
                    label = existing?.label?.ifBlank { detected.manifest.displayName } ?: detected.manifest.displayName,
                    allowDownloads = detected.manifest.downloadsAllowed,
                    checkValidLossless = detected.manifest.requiresLosslessOutput,
                    supportsLossless = detected.manifest.supportsLossless,
                    supportsHiRes = detected.manifest.supportsHiRes,
                    supportsDolbyAtmos = detected.manifest.supportsDolbyAtmos,
                )
            )
            is DetectedFormat.Unsupported -> Result.failure(IllegalArgumentException(detected.reason))
        }
    }

    fun duplicateOf(url: String, exceptId: String? = null): SourceConfig? {
        val wanted = canonicalUrl(url)
        if (wanted.isEmpty()) return null
        return configs.value.firstOrNull { it.id != exceptId && canonicalUrl(it.baseUrl) == wanted }
    }

    fun canonicalUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
            .replace(Regex("/manifest\\.json$", RegexOption.IGNORE_CASE), "")
            .trimEnd('/')
        val parsed = trimmed.toHttpUrlOrNull() ?: return trimmed.lowercase(Locale.ROOT)
        val path = parsed.encodedPath.trimEnd('/')
        val query = parsed.encodedQuery?.let { "?$it" }.orEmpty()
        val portPart = if (parsed.port != defaultPort(parsed.scheme)) ":${parsed.port}" else ""
        return "${parsed.scheme}://${parsed.host}$portPart$path$query".lowercase(Locale.ROOT)
    }

    private fun defaultPort(scheme: String) = if (scheme == "https") 443 else 80

    fun capabilitiesFor(
        config: SourceConfig,
        health: SourceHealth? = currentRuntimeHealth(config),
    ): SourceCapabilities {
        return when (config.kind) {
            SourceKind.YOUTUBE -> SourceCapabilities(
                lossless = false,
                hiRes = false,
                dolbyAtmos = false,
                downloads = config.allowDownloads,
                verified = true,
            )
            SourceKind.JIOSAAVN -> SourceCapabilities(
                lossless = false,
                hiRes = false,
                dolbyAtmos = false,
                downloads = config.allowDownloads,
                verified = true,
            )
            SourceKind.MONOCHROME -> SourceCapabilities(
                lossless = true,
                hiRes = true,
                dolbyAtmos = true,
                downloads = config.allowDownloads,
                verified = prefsManager?.hasValidMonochromeSession() == true,
            )
            SourceKind.ADDON -> {
                val cached = if (config.enabled && config.baseUrl.isNotBlank()) {
                    cachedAddonSources[addonCacheKey(config)]
                } else {
                    null
                }
                if (cached != null && (cached.currentManifest() != null || health is SourceHealth.Ok)) {
                    cached.capabilities(health)
                } else {
                    SourceCapabilities(
                        lossless = config.supportsLossless || config.supportsHiRes || config.checkValidLossless,
                        hiRes = config.supportsHiRes,
                        dolbyAtmos = config.supportsDolbyAtmos,
                        downloads = config.allowDownloads,
                        verified = health is SourceHealth.Ok,
                    )
                }
            }
        }
    }

    suspend fun probeCandidate(
        config: SourceConfig,
        deepVerifyStream: Boolean = false,
    ): SourceHealth = probeCandidateWithCapabilities(config, deepVerifyStream).first

    suspend fun probeCandidateWithCapabilities(
        config: SourceConfig,
        deepVerifyStream: Boolean = false,
    ): Pair<SourceHealth, SourceCapabilities> = withContext(Dispatchers.IO) {
        if (config.kind != SourceKind.ADDON) {
            val ok = SourceHealth.Ok(config.kind.label)
            return@withContext ok to capabilitiesFor(config, ok)
        }
        val isSaved = _configs.value.any { it.id == config.id && addonCacheKey(it) == addonCacheKey(config) }
        val source = if (isSaved && config.baseUrl.isNotBlank()) addonSourceFor(config) else AddonSource(config)
        val health = if (deepVerifyStream) source.verifyDeep() else source.health()
        val caps = source.capabilities(health)
        if (isSaved && health is SourceHealth.Ok) {
            val manifest = source.currentManifest()
            val currentSaved = _configs.value.firstOrNull { it.id == config.id }
            if (currentSaved != null) {
                val updated = currentSaved.copy(
                    label = if (currentSaved.label.isBlank() && manifest != null) manifest.displayName else currentSaved.label,
                    allowDownloads = manifest?.downloadsAllowed ?: caps.downloads,
                    checkValidLossless = manifest?.requiresLosslessOutput ?: currentSaved.checkValidLossless,
                    supportsLossless = caps.lossless,
                    supportsHiRes = caps.hiRes,
                    supportsDolbyAtmos = caps.dolbyAtmos,
                )
                if (updated != currentSaved) {
                    update(updated)
                }
            }
        }
        health to caps
    }

    suspend fun probeCandidate(url: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val detected = identify(url).getOrElse { return@withContext false to (it.message ?: "Identification failed") }
        val health = probeCandidate(detected, deepVerifyStream = true)
        when (health) {
            is SourceHealth.Ok -> true to listOfNotNull("Connected", health.detail).joinToString(" · ")
            is SourceHealth.Unreachable -> false to "Unreachable: ${health.reason}"
            is SourceHealth.Rejected -> false to "Rejected: ${health.reason}"
        }
    }

    fun config(id: String): SourceConfig? = _configs.value.firstOrNull { it.id == id }

    @androidx.annotation.VisibleForTesting
    internal fun setConfigsForTest(configs: List<SourceConfig>) {
        _configs.value = configs
        cachedAddonSources.clear()
        cachedMonochromeSources.clear()
        cachedJioSaavnSources.clear()
    }

    internal fun isDownloadEligible(cfg: SourceConfig): Boolean = cfg.enabled && cfg.allowDownloads

    fun activeForPlayback(): List<MusicSource> = activeSources(forDownloads = false)

    fun activeForDownloads(): List<MusicSource> = activeSources(forDownloads = true)

    private fun activeSources(forDownloads: Boolean): List<MusicSource> {
        val all = _configs.value
        val sources = mutableListOf<MusicSource>()
        for (cfg in all) {
            if (!cfg.enabled) continue
            if (forDownloads && !isDownloadEligible(cfg)) continue
            when (cfg.kind) {
                SourceKind.ADDON -> {
                    if (cfg.baseUrl.isNotBlank()) {
                        sources.add(addonSourceFor(cfg))
                    }
                }
                SourceKind.MONOCHROME -> {
                    val allowedForMode = if (forDownloads) {
                        prefsManager?.downloadQuality == com.varun.obsidian.core.download.DownloadQuality.MONOCHROME_LOSSLESS
                    } else {
                        prefsManager?.effectiveAudioQuality == com.varun.obsidian.core.settings.AudioQuality.MONOCHROME_LOSSLESS
                    }
                    if (allowedForMode) {
                        sources.add(
                            cachedMonochromeSources.computeIfAbsent(cfg.id) {
                                com.varun.obsidian.core.sources.monochrome.MonochromeSource(cfg, prefsManager)
                            }
                        )
                    }
                }
                SourceKind.JIOSAAVN -> {
                    sources.add(
                        cachedJioSaavnSources.computeIfAbsent(cfg.id) {
                            com.varun.obsidian.core.sources.jiosaavn.JioSaavnSource(cfg)
                        }
                    )
                }
                SourceKind.YOUTUBE -> {
                    sources.add(YouTubeSource())
                }
            }
        }
        if (sources.none { it is YouTubeSource }) {
            sources.add(YouTubeSource())
        }
        return sources
    }

    fun trackUri(configId: String, trackId: String): String = "obsidian://source?s=$configId&t=$trackId"

    fun trackKey(configId: String, trackId: String): String = "$configId:$trackId"

    fun parseTrackKey(key: String): Pair<String, String>? {
        val colon = key.indexOf(':')
        if (colon <= 0 || colon >= key.length - 1) return null
        return key.substring(0, colon) to key.substring(colon + 1)
    }
}
