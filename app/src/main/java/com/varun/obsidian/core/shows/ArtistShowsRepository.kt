package com.varun.obsidian.core.shows

import androidx.compose.runtime.Immutable
import com.varun.obsidian.core.network.ObsidianDns
import com.varun.obsidian.core.utils.ObsidianLog
import java.net.URLEncoder
import java.text.Normalizer
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

@Immutable
data class ArtistShow(
    val id: String,
    val title: String,
    val startDateIso: String,
    val endDateIso: String?,
    val badgeMonth: String,
    val badgeDay: String,
    val formattedShortDate: String,
    val formattedFullDateTime: String,
    val formattedTime: String?,
    val venueName: String,
    val city: String,
    val region: String?,
    val country: String?,
    val streetAddress: String?,
    val whereSummary: String,
    val fullAddress: String,
    val latitude: Double?,
    val longitude: Double?,
    val imageUrl: String?,
    val eventUrl: String?,
    val ticketUrl: String?,
    val lineup: List<String>,
    val description: String?,
    val statusLabel: String,
    val isCancelledOrPostponed: Boolean,
    val isUpcoming: Boolean
)

@Immutable
data class ArtistShowsResult(
    val artistUrl: String?,
    val shows: List<ArtistShow>,
    val hasUpcoming: Boolean
)

/**
 * Fetches upcoming and recent live concerts/shows for an artist from public
 * Songkick search + Schema.org MusicEvent JSON-LD, cached per normalized artist name.
 */
object ArtistShowsRepository {
    private const val TAG = "ArtistShows"
    private const val BASE_URL = "https://www.songkick.com"
    private const val MAX_CACHE_SIZE = 64
    private const val MAX_UPCOMING_SHOWS = 20
    // Use an honest app User-Agent: Fastly/Songkick rejects OkHttp TLS paired with spoofed Chrome UAs (HTTP 406).
    private const val USER_AGENT = "ObsidianMusic/1.0 (Android)"

    private val httpClient: OkHttpClient by lazy {
        com.varun.obsidian.core.network.NetworkModule.sharedClient.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private data class CacheEntry(val result: ArtistShowsResult?)

    private val cache = object : LinkedHashMap<String, CacheEntry>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>?): Boolean =
            size > MAX_CACHE_SIZE
    }

    private val _updates = MutableStateFlow(0)
    val updates: StateFlow<Int> = _updates.asStateFlow()

    private val artistCardRegex = Regex("""<li class="artist">.*?</li>""", RegexOption.DOT_MATCHES_ALL)
    private val artistLinkRegex = Regex("""href="(/artists/\d+-[^"?#]+)"[^>]*>\s*<strong>(.*?)</strong>""", RegexOption.DOT_MATCHES_ALL)
    private val fallbackArtistLinkRegex = Regex("""href="(/artists/\d+-[^"?#]+)"""")
    private val upcomingCountRegex = Regex("""(\d+)\s+upcoming\s+event""", RegexOption.IGNORE_CASE)
    private val ldJsonRegex = Regex("""<script[^>]*type=["']application/ld\+json["'][^>]*>(.*?)</script>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val htmlTagRegex = Regex("""<[^>]+>""")
    private val whitespaceRegex = Regex("""\s+""")

    private val monthBadgeFormatter = DateTimeFormatter.ofPattern("MMM", Locale.ENGLISH)
    private val shortDateFormatter = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH)
    private val fullDateFormatter = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", Locale.ENGLISH)
    private val timeFormatter = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)

    fun cached(artistName: String): ArtistShowsResult? {
        val key = cleanArtistName(artistName).normalized()
        if (key.isEmpty()) return null
        return synchronized(cache) { cache[key]?.result }
    }

    suspend fun showsFor(artistName: String): ArtistShowsResult? {
        val clean = cleanArtistName(artistName)
        val key = clean.normalized()
        if (key.isEmpty()) return null
        synchronized(cache) { cache[key] }?.let { return it.result }

        val entry = withContext(Dispatchers.IO) {
            runCatching { lookup(clean) }
                .onFailure { ObsidianLog.d(TAG, "shows lookup failed for $clean: ${it.message}") }
                .getOrNull()
        } ?: return null

        synchronized(cache) { cache[key] = entry }
        _updates.value++
        return entry.result
    }

    private fun lookup(cleanArtistName: String): CacheEntry? {
        val encoded = URLEncoder.encode(cleanArtistName, "UTF-8")
        val searchHtml = get("$BASE_URL/search?utf8=%E2%9C%93&type=artists&query=$encoded") ?: return null
        val artistPath = selectBestArtistPath(searchHtml, cleanArtistName)
            ?: return CacheEntry(ArtistShowsResult(artistUrl = null, shows = emptyList(), hasUpcoming = false))

        val artistUrl = "$BASE_URL$artistPath"
        val artistHtml = get(artistUrl) ?: return null
        var result = parseMusicEventsFromHtml(
            html = artistHtml,
            targetArtistName = cleanArtistName,
            artistUrl = artistUrl
        )
        if (result.shows.isEmpty()) {
            val calendarUrl = "$artistUrl/calendar"
            get(calendarUrl)?.let { calHtml ->
                val calResult = parseMusicEventsFromHtml(
                    html = calHtml,
                    targetArtistName = cleanArtistName,
                    artistUrl = calendarUrl
                )
                if (calResult.shows.isNotEmpty()) {
                    result = calResult
                }
            }
        }
        return CacheEntry(result)
    }

    internal fun selectBestArtistPath(searchHtml: String, targetArtistName: String): String? {
        val targetClean = cleanArtistName(targetArtistName)
        val targetNorm = targetClean.normalized()
        if (targetNorm.isEmpty()) return null
        val targetAllowsTribute = containsTributeKeyword(targetClean)

        data class Candidate(
            val path: String,
            val name: String,
            val norm: String,
            val upcomingCount: Int,
            val isTribute: Boolean
        )

        val candidates = artistCardRegex.findAll(searchHtml).mapNotNull { match ->
            val block = match.value
            val linkMatch = artistLinkRegex.find(block)
            val path = linkMatch?.groupValues?.getOrNull(1)
                ?: fallbackArtistLinkRegex.find(block)?.groupValues?.getOrNull(1)
                ?: return@mapNotNull null
            val rawName = linkMatch?.groupValues?.getOrNull(2).orEmpty()
                .let { htmlTagRegex.replace(it, "") }
                .let(::unescapeHtml)
                .trim()
            val nameNorm = rawName.normalized()
            val upcomingCount = upcomingCountRegex.find(block)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            Candidate(
                path = path,
                name = rawName,
                norm = nameNorm,
                upcomingCount = upcomingCount,
                isTribute = containsTributeKeyword(rawName)
            )
        }.toList()

        if (candidates.isEmpty()) return null

        val nonTribute = if (targetAllowsTribute) candidates else candidates.filterNot { it.isTribute }
        val pool = nonTribute.ifEmpty { candidates }

        // 1. Prefer exact normalized name match, breaking ties by most upcoming events.
        val exactMatches = pool.filter { it.norm == targetNorm }
        if (exactMatches.isNotEmpty()) {
            return exactMatches.maxByOrNull { it.upcomingCount }?.path
        }

        // 2. Fallback: whole-token containment when artist name uses punctuation/aliases.
        val targetTokens = targetClean.lowercase(Locale.ROOT)
            .split(Regex("""[^\p{L}\p{N}]+"""))
            .filter { it.length >= 2 }
        if (targetTokens.isEmpty()) return null

        val fuzzyMatches = pool.filter { cand ->
            val candLower = cand.name.lowercase(Locale.ROOT)
            targetTokens.all { tok ->
                Regex("""\b${Regex.escape(tok)}\b""").containsMatchIn(candLower)
            }
        }
        return fuzzyMatches.maxByOrNull { it.upcomingCount }?.path
    }

    internal fun parseMusicEventsFromHtml(
        html: String,
        targetArtistName: String,
        artistUrl: String? = null,
        today: LocalDate = LocalDate.now()
    ): ArtistShowsResult {
        val targetNorm = cleanArtistName(targetArtistName).normalized()
        val targetTokens = cleanArtistName(targetArtistName).lowercase(Locale.ROOT)
            .split(Regex("""[^\p{L}\p{N}]+"""))
            .filter { it.length >= 2 }

        val parsed = mutableListOf<ArtistShow>()
        val seenKeys = HashSet<String>()

        for (blockMatch in ldJsonRegex.findAll(html)) {
            val rawJson = blockMatch.groupValues.getOrNull(1)?.trim().orEmpty()
            if (rawJson.isEmpty()) continue

            val objects = extractJsonObjects(rawJson)
            for (obj in objects) {
                val type = obj.optString("@type")
                if (!type.equals("MusicEvent", ignoreCase = true)) continue

                val performers = extractPerformers(obj.opt("performer"))
                val rawName = unescapeHtml(obj.optString("name")).trim()
                if (!matchesArtist(targetNorm, targetTokens, performers, rawName)) {
                    continue
                }

                val show = mapJsonEventToShow(obj, rawName, performers, today) ?: continue
                val dedupeKey = "${show.venueName.normalized()}|${show.startDateIso}|${show.title.normalized()}"
                if (seenKeys.add(dedupeKey)) {
                    parsed.add(show)
                }
            }
        }

        val upcoming = parsed.filter { it.isUpcoming }
            .sortedBy { it.startDateIso }
            .take(MAX_UPCOMING_SHOWS)
        return ArtistShowsResult(
            artistUrl = artistUrl,
            shows = upcoming,
            hasUpcoming = upcoming.isNotEmpty()
        )
    }

    private fun extractJsonObjects(rawJson: String): List<JSONObject> = runCatching {
        when {
            rawJson.startsWith("[") -> {
                val arr = JSONArray(rawJson)
                buildList(arr.length()) {
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let(::add)
                    }
                }
            }
            rawJson.startsWith("{") -> listOf(JSONObject(rawJson))
            else -> emptyList()
        }
    }.getOrDefault(emptyList())

    private fun extractPerformers(rawPerformer: Any?): List<String> {
        val out = mutableListOf<String>()
        when (rawPerformer) {
            is JSONArray -> {
                for (i in 0 until rawPerformer.length()) {
                    rawPerformer.optJSONObject(i)?.optString("name")?.let {
                        val cleaned = unescapeHtml(it).trim()
                        if (cleaned.isNotEmpty()) out.add(cleaned)
                    }
                }
            }
            is JSONObject -> {
                val cleaned = unescapeHtml(rawPerformer.optString("name")).trim()
                if (cleaned.isNotEmpty()) out.add(cleaned)
            }
        }
        return out
    }

    private fun matchesArtist(
        targetNorm: String,
        targetTokens: List<String>,
        performers: List<String>,
        eventName: String
    ): Boolean {
        if (targetNorm.isEmpty()) return true
        val candidates = if (performers.isNotEmpty()) performers else listOf(eventName)
        return candidates.any { cand ->
            val candNorm = cleanArtistName(cand).normalized()
            candNorm == targetNorm ||
                (targetNorm.length >= 4 && (candNorm.contains(targetNorm) || targetNorm.contains(candNorm))) ||
                (targetTokens.isNotEmpty() && targetTokens.all { tok ->
                    cand.lowercase(Locale.ROOT).contains(tok)
                })
        } || eventName.normalized().contains(targetNorm)
    }

    private fun mapJsonEventToShow(
        obj: JSONObject,
        rawName: String,
        performers: List<String>,
        today: LocalDate
    ): ArtistShow? {
        val startDateRaw = obj.optString("startDate").trim()
        if (startDateRaw.isEmpty()) return null
        val endDateRaw = obj.optString("endDate").trim().takeIf { it.isNotEmpty() }

        val dateInfo = parseDateInfo(startDateRaw, endDateRaw, today) ?: return null

        val locationObj = obj.optJSONObject("location")
        val venueName = unescapeHtml(locationObj?.optString("name").orEmpty()).trim()
        val addressObj = locationObj?.optJSONObject("address")
        val city = unescapeHtml(addressObj?.optString("addressLocality").orEmpty()).trim()
        val region = unescapeHtml(addressObj?.optString("addressRegion").orEmpty()).trim().takeIf { it.isNotEmpty() }
        val country = unescapeHtml(addressObj?.optString("addressCountry").orEmpty()).trim().takeIf { it.isNotEmpty() }
        val street = unescapeHtml(addressObj?.optString("streetAddress").orEmpty()).trim().takeIf { it.isNotEmpty() }

        if (venueName.isEmpty() && city.isEmpty()) return null

        val whereSummary = listOfNotNull(
            venueName.takeIf { it.isNotEmpty() },
            listOfNotNull(city.takeIf { it.isNotEmpty() }, country).joinToString(", ").takeIf { it.isNotEmpty() }
        ).joinToString(" · ").ifEmpty { "Venue TBA" }

        val cityRegionCountry = listOfNotNull(
            city.takeIf { it.isNotEmpty() },
            region,
            country
        ).distinct().joinToString(", ")
        val fullAddress = listOfNotNull(
            street,
            cityRegionCountry.takeIf { it.isNotEmpty() }
        ).joinToString(", ").ifEmpty { whereSummary }

        val geoObj = locationObj?.optJSONObject("geo")
        val lat = geoObj?.optDouble("latitude")?.takeIf { !it.isNaN() && it != 0.0 }
        val lon = geoObj?.optDouble("longitude")?.takeIf { !it.isNaN() && it != 0.0 }

        val rawStatus = obj.optString("eventStatus").lowercase(Locale.ROOT)
        if (rawStatus.contains("cancelled")) return null
        if (!dateInfo.isUpcoming) return null
        val isPostponed = rawStatus.contains("postponed") || rawStatus.contains("rescheduled")
        val statusLabel = when {
            rawStatus.contains("postponed") -> "Postponed"
            rawStatus.contains("rescheduled") -> "Rescheduled"
            else -> "Upcoming"
        }

        val eventUrl = normalizeWebUrl(obj.optString("url"))?.let(::stripTrackingParams)
        val offersArr = obj.optJSONArray("offers")
        val firstOfferUrl = offersArr?.optJSONObject(0)?.optString("url")
            ?: obj.optJSONObject("offers")?.optString("url")
        val ticketUrl = normalizeWebUrl(firstOfferUrl)?.let(::stripTrackingParams) ?: eventUrl

        val imageUrl = normalizeWebUrl(obj.optString("image"))
        val rawDesc = unescapeHtml(obj.optString("description")).trim()
            .let { whitespaceRegex.replace(it, " ") }
            .takeIf { it.isNotEmpty() }

        val stableId = (eventUrl ?: "${rawName}_${startDateRaw}_$venueName").hashCode().toString()

        return ArtistShow(
            id = stableId,
            title = rawName.ifEmpty { whereSummary },
            startDateIso = startDateRaw,
            endDateIso = endDateRaw,
            badgeMonth = dateInfo.badgeMonth,
            badgeDay = dateInfo.badgeDay,
            formattedShortDate = dateInfo.formattedShortDate,
            formattedFullDateTime = dateInfo.formattedFullDateTime,
            formattedTime = dateInfo.formattedTime,
            venueName = venueName.ifEmpty { city.ifEmpty { "Venue TBA" } },
            city = city,
            region = region,
            country = country,
            streetAddress = street,
            whereSummary = whereSummary,
            fullAddress = fullAddress,
            latitude = lat,
            longitude = lon,
            imageUrl = imageUrl,
            eventUrl = eventUrl,
            ticketUrl = ticketUrl,
            lineup = performers.distinct(),
            description = rawDesc,
            statusLabel = statusLabel,
            isCancelledOrPostponed = isPostponed,
            isUpcoming = true
        )
    }

    private data class ParsedDateInfo(
        val badgeMonth: String,
        val badgeDay: String,
        val formattedShortDate: String,
        val formattedFullDateTime: String,
        val formattedTime: String?,
        val isUpcoming: Boolean
    )

    internal fun formatShowDateForTest(startIso: String, endIso: String?, today: LocalDate): Pair<String, Boolean>? =
        parseDateInfo(startIso, endIso, today)?.let { it.formattedFullDateTime to it.isUpcoming }

    private fun parseDateInfo(startIso: String, endIso: String?, today: LocalDate): ParsedDateInfo? {
        val startDate = parseLocalDate(startIso) ?: return null
        val endDate = endIso?.let(::parseLocalDate) ?: startDate
        val effectiveEndDate = if (endDate.isBefore(startDate)) startDate else endDate

        val localTime = parseLocalTimeString(startIso)
        val shortDate = startDate.format(shortDateFormatter)
        val fullDate = startDate.format(fullDateFormatter)
        val fullDateTime = if (localTime != null) "$fullDate · $localTime" else fullDate

        return ParsedDateInfo(
            badgeMonth = startDate.format(monthBadgeFormatter).uppercase(Locale.ENGLISH),
            badgeDay = startDate.dayOfMonth.toString(),
            formattedShortDate = shortDate,
            formattedFullDateTime = fullDateTime,
            formattedTime = localTime,
            isUpcoming = !effectiveEndDate.isBefore(today)
        )
    }

    private fun parseLocalDate(raw: String): LocalDate? = runCatching {
        val datePart = raw.substringBefore('T').trim()
        LocalDate.parse(datePart, DateTimeFormatter.ISO_LOCAL_DATE)
    }.getOrNull()

    private fun parseLocalTimeString(raw: String): String? {
        if (!raw.contains('T')) return null
        return runCatching {
            val ldt = runCatching { OffsetDateTime.parse(raw).toLocalDateTime() }.getOrNull()
                ?: LocalDateTime.parse(raw)
            // Midnight 00:00:00 in event feeds usually denotes unspecified doors time
            if (ldt.hour == 0 && ldt.minute == 0) null else ldt.format(timeFormatter)
        }.getOrNull()
    }

    internal fun normalizeWebUrl(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) } ?: return null
        return when {
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("http://", ignoreCase = true) -> "https://" + trimmed.substring(7)
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            else -> null
        }
    }

    private fun stripTrackingParams(url: String): String {
        val idx = url.indexOf("?utm_")
        return if (idx >= 0) url.substring(0, idx) else url
    }

    private fun containsTributeKeyword(name: String): Boolean {
        val lower = name.lowercase(Locale.ROOT)
        return lower.contains("tribute") ||
            lower.contains("karaoke") ||
            lower.contains("cover band")
    }

    private fun cleanArtistName(raw: String): String {
        var name = raw.trim()
        val suffixes = listOf(
            " - Topic", " Topic", " - Official", " (Official)", " Official", " VEVO", " - VEVO"
        )
        for (suffix in suffixes) {
            if (name.endsWith(suffix, ignoreCase = true)) {
                name = name.substring(0, name.length - suffix.length).trim()
            }
        }
        return name
    }

    private fun String.normalized(): String =
        Normalizer.normalize(lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .filter { it.isLetterOrDigit() }

    private fun unescapeHtml(raw: String): String {
        if (raw.isEmpty()) return ""
        return raw
            .replace("\\u0026", "&")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&#x27;", "'")
    }

    private fun get(url: String): String? {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "*/*")
            .header("Accept-Language", "en-US,en;q=0.9")
            .build()
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                ObsidianLog.w(TAG, "HTTP ${response.code} for ${request.url.encodedPath}")
                return null
            }
            return response.body?.string()
        }
    }
}
