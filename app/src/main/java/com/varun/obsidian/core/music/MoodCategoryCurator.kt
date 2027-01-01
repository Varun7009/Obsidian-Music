package com.varun.obsidian.core.music

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance

data class CuratedMoodInfo(
    val title: String,
    val gradientColors: List<Color>
)

object MoodCategoryCurator {

    /** Card titles are always white; server colors such as yellow or pale blue need darkening to stay legible. */
    internal fun readableUnderWhite(color: Color): Color {
        var result = color
        repeat(12) {
            val contrast = 1.05f / (result.luminance() + 0.05f)
            if (contrast >= MIN_TITLE_CONTRAST) return result
            result = lerp(result, Color.Black, 0.1f)
        }
        return result
    }

    private const val MIN_TITLE_CONTRAST = 4.5f

    fun curate(item: MoodGenre): CuratedMoodInfo {
        val lower = item.title.lowercase().trim()

        return when {
            // RELAX / CHILL
            lower.contains("chill") || lower.contains("relax") || lower.contains("calm") || lower.contains("unwind") -> CuratedMoodInfo(
                title = if (lower.contains("chill")) "Chill & Relax" else "Relax & Unwind",
                gradientColors = listOf(Color(0xFF007A78), Color(0xFF00A896))
            )

            // SLEEP
            lower.contains("sleep") || lower.contains("bedtime") || lower.contains("night") -> CuratedMoodInfo(
                title = "Night & Sleep",
                gradientColors = listOf(Color(0xFF1E1B4B), Color(0xFF312E81))
            )

            // WORKOUT / FITNESS / GYM
            lower.contains("workout") || lower.contains("fitness") || lower.contains("gym") || lower.contains("run") -> CuratedMoodInfo(
                title = "Workout & Gym",
                gradientColors = listOf(Color(0xFFE13300), Color(0xFFFF5722))
            )

            // FOCUS / STUDY / WORK
            lower.contains("focus") || lower.contains("study") || lower.contains("work") || lower.contains("reading") -> CuratedMoodInfo(
                title = "Focus & Study",
                gradientColors = listOf(Color(0xFF148A08), Color(0xFF059669))
            )

            // ENERGY / ENERGIZE
            lower.contains("energ") || lower.contains("boost") -> CuratedMoodInfo(
                title = "Pure Energy",
                gradientColors = listOf(Color(0xFFD97706), Color(0xFFF59E0B))
            )

            // PARTY / DANCE
            lower.contains("party") || lower.contains("dance") || lower.contains("club") -> CuratedMoodInfo(
                title = "Party & Dance",
                gradientColors = listOf(Color(0xFF8D67AB), Color(0xFFC026D3))
            )

            // ROMANCE / LOVE
            lower.contains("romance") || lower.contains("love") || lower.contains("date") -> CuratedMoodInfo(
                title = "Love & Romance",
                gradientColors = listOf(Color(0xFFE8115B), Color(0xFFF43F5E))
            )

            // FEEL GOOD / HAPPY
            lower.contains("feel good") || lower.contains("happy") || lower.contains("joy") -> CuratedMoodInfo(
                title = "Feel Good",
                gradientColors = listOf(Color(0xFFF59B23), Color(0xFFFB923C))
            )

            // SAD / MELANCHOLY
            lower.contains("sad") || lower.contains("heartbreak") || lower.contains("melanchol") -> CuratedMoodInfo(
                title = "Sad & Melancholy",
                gradientColors = listOf(Color(0xFF506B7B), Color(0xFF334155))
            )

            // COMMUTE / DRIVE
            lower.contains("commute") || lower.contains("drive") || lower.contains("road") -> CuratedMoodInfo(
                title = "On The Road",
                gradientColors = listOf(Color(0xFF1E3264), Color(0xFF2563EB))
            )

            // HIP-HOP / RAP
            lower.contains("hip-hop") || lower.contains("hip hop") || lower.contains("rap") -> CuratedMoodInfo(
                title = "Hip-Hop & Rap",
                gradientColors = listOf(Color(0xFFBA5D00), Color(0xFFD97706))
            )

            // POP
            lower.contains("pop") && !lower.contains("k-pop") && !lower.contains("j-pop") -> CuratedMoodInfo(
                title = "Pop Hits",
                gradientColors = listOf(Color(0xFFE8115B), Color(0xFFD946EF))
            )

            // ROCK
            lower.contains("rock") && !lower.contains("electronic") -> CuratedMoodInfo(
                title = "Rock Classics",
                gradientColors = listOf(Color(0xFF991B1B), Color(0xFFB91C1C))
            )

            // ELECTRONIC / EDM
            lower.contains("electronic") || lower.contains("edm") || lower.contains("techno") || lower.contains("house") -> CuratedMoodInfo(
                title = "Electronic & EDM",
                gradientColors = listOf(Color(0xFF0066CC), Color(0xFF0284C7))
            )

            // R&B / SOUL
            lower.contains("r&b") || lower.contains("soul") -> CuratedMoodInfo(
                title = "R&B & Soul",
                gradientColors = listOf(Color(0xFF701A75), Color(0xFF831843))
            )

            // INDIE / ALTERNATIVE
            lower.contains("indie") || lower.contains("alternative") || lower.contains("alt") -> CuratedMoodInfo(
                title = "Indie & Alt",
                gradientColors = listOf(Color(0xFF4D7C0F), Color(0xFF15803D))
            )

            // JAZZ
            lower.contains("jazz") -> CuratedMoodInfo(
                title = "Smooth Jazz",
                gradientColors = listOf(Color(0xFF78350F), Color(0xFF92400E))
            )

            // CLASSICAL
            lower.contains("classical") || lower.contains("orchestr") || lower.contains("piano") -> CuratedMoodInfo(
                title = "Classical",
                gradientColors = listOf(Color(0xFF1E3A8A), Color(0xFF2563EB))
            )

            // BOLLYWOOD / DESI
            lower.contains("bollywood") || lower.contains("desi") || lower.contains("hindi") || lower.contains("indian") -> CuratedMoodInfo(
                title = "Bollywood & Desi",
                gradientColors = listOf(Color(0xFFC2410C), Color(0xFFEA580C))
            )

            // PUNJABI
            lower.contains("punjabi") || lower.contains("bhangra") -> CuratedMoodInfo(
                title = "Punjabi Hits",
                gradientColors = listOf(Color(0xFFD97706), Color(0xFFF59E0B))
            )

            // DEVOTIONAL / SPIRITUAL
            lower.contains("devotional") || lower.contains("spiritual") || lower.contains("bhajan") || lower.contains("gospel") -> CuratedMoodInfo(
                title = "Spiritual & Divine",
                gradientColors = listOf(Color(0xFFEA580C), Color(0xFFF59E0B))
            )

            // GAMING
            lower.contains("gaming") || lower.contains("game") -> CuratedMoodInfo(
                title = "Gaming Beats",
                gradientColors = listOf(Color(0xFF059669), Color(0xFF10B981))
            )

            // METAL
            lower.contains("metal") -> CuratedMoodInfo(
                title = "Heavy Metal",
                gradientColors = listOf(Color(0xFF27272A), Color(0xFF3F3F46))
            )

            // COUNTRY / FOLK
            lower.contains("country") || lower.contains("folk") || lower.contains("acoustic") -> CuratedMoodInfo(
                title = "Country & Folk",
                gradientColors = listOf(Color(0xFFB45309), Color(0xFFD97706))
            )

            // LATIN
            lower.contains("latin") || lower.contains("reggaeton") -> CuratedMoodInfo(
                title = "Latin & Reggaeton",
                gradientColors = listOf(Color(0xFFDC2626), Color(0xFFEF4444))
            )

            // K-POP / J-POP
            lower.contains("k-pop") || lower.contains("j-pop") -> CuratedMoodInfo(
                title = "K-Pop",
                gradientColors = listOf(Color(0xFF9D174D), Color(0xFFBE185D))
            )

            // BLUES
            lower.contains("blues") -> CuratedMoodInfo(
                title = "Soulful Blues",
                gradientColors = listOf(Color(0xFF1E3A8A), Color(0xFF0284C7))
            )

            // AMBIENT
            lower.contains("ambient") || lower.contains("atmosphere") -> CuratedMoodInfo(
                title = "Ambient & Space",
                gradientColors = listOf(Color(0xFF312E81), Color(0xFF4338CA))
            )

            // FALLBACK
            else -> {
                val cleanTitle = item.title.trim().split(" ").joinToString(" ") { word ->
                    word.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
                }
                val colors = if (item.stripeColor != null) {
                    val base = readableUnderWhite(Color(item.stripeColor.toInt()))
                    listOf(base, lerp(base, Color.Black, 0.2f))
                } else {
                    val palettes = listOf(
                        listOf(Color(0xFF007A78), Color(0xFF00A896)),
                        listOf(Color(0xFF8D67AB), Color(0xFFC026D3)),
                        listOf(Color(0xFFE8115B), Color(0xFFF43F5E)),
                        listOf(Color(0xFFBA5D00), Color(0xFFD97706)),
                        listOf(Color(0xFF1E3264), Color(0xFF2563EB)),
                        listOf(Color(0xFF148A08), Color(0xFF059669)),
                        listOf(Color(0xFFC2410C), Color(0xFFEA580C)),
                        listOf(Color(0xFF506B7B), Color(0xFF334155))
                    )
                    palettes[(item.title.hashCode() and Int.MAX_VALUE) % palettes.size]
                }
                CuratedMoodInfo(
                    title = cleanTitle,
                    gradientColors = colors
                )
            }
        }
    }
}
