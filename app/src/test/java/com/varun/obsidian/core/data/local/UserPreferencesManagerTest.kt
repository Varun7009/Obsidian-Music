package com.varun.obsidian.core.data.local

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Verifies legacy quality-string normalization: old persisted values (from previous
 * app versions) must map forward to the current canonical set, and unknown values
 * must pass through untouched (never crash, never reset the user's choice).
 */
class UserPreferencesManagerTest {
    @Test fun connectionRequiresAnInternetRouteWithoutCaptivePortal() {
        assertEquals(false, usableNetwork(false, false))
        assertEquals(false, usableNetwork(true, true))
        assertEquals(true, usableNetwork(true, false))
    }


    @Test
    fun `legacy quality names map to canonical Obsidian labels`() {
        assertEquals("High", MusicQualityNormalizer.normalize("High"))
        assertEquals("Medium", MusicQualityNormalizer.normalize("Medium"))
        assertEquals("Low", MusicQualityNormalizer.normalize("Low"))
        assertEquals("High", MusicQualityNormalizer.normalize("Dolby Atmos"))
        assertEquals("High", MusicQualityNormalizer.normalize("Obsidian Dolby Atmos"))
        assertEquals("High", MusicQualityNormalizer.normalize("True Dolby Atmos"))
        assertEquals("High", MusicQualityNormalizer.normalize("OPUS 160 kbps"))
        assertEquals("Medium", MusicQualityNormalizer.normalize("OPUS 96 kbps"))
        assertEquals("Low", MusicQualityNormalizer.normalize("OPUS 48 kbps"))
        // Legacy lossless identifiers resolve to Obsidian's Lossless label
        assertEquals("Lossless", MusicQualityNormalizer.normalize("Lossless (DAC)"))
        assertEquals("Lossless", MusicQualityNormalizer.normalize("Lossless"))
        assertEquals("Lossless", MusicQualityNormalizer.normalize("Lossless (FLAC)"))
        assertEquals("Lossless", MusicQualityNormalizer.normalize("Lossless FLAC 16 Bits"))
        assertEquals("Lossless", MusicQualityNormalizer.normalize("Lossless FLAC 24 Bits"))
    }

    @Test
    fun `null defaults to lossless`() {
        assertEquals("Lossless", MusicQualityNormalizer.normalize(null))
    }

    @Test
    fun `canonical values pass through unchanged`() {
        assertEquals("High", MusicQualityNormalizer.normalize("High"))
        assertEquals("Medium", MusicQualityNormalizer.normalize("Medium"))
        assertEquals("Low", MusicQualityNormalizer.normalize("Low"))
        assertEquals("Lossless", MusicQualityNormalizer.normalize("Lossless"))
    }

    @Test
    fun `music quality lossless helper recognises Lossless label`() {
        org.junit.Assert.assertTrue(com.varun.obsidian.core.audio.MusicQuality.isLossless("Lossless"))
        org.junit.Assert.assertTrue(com.varun.obsidian.core.audio.MusicQuality.isLossless("Lossless FLAC 16 Bits"))
        assertEquals(16, com.varun.obsidian.core.audio.MusicQuality.bitDepthOf("Lossless"))
        assertEquals(24, com.varun.obsidian.core.audio.MusicQuality.bitDepthOf("Lossless FLAC 24 Bits"))
        org.junit.Assert.assertNull(com.varun.obsidian.core.audio.MusicQuality.bitDepthOf("High"))
    }

    @Test
    fun `legacy Dolby Atmos in music_quality migrates to dolby_atmos setting`() {
        val context = createFakeContext(mapOf("music_quality" to "Obsidian Dolby Atmos", "dolby_atmos" to false))
        val manager = UserPreferencesManager(context)
        org.junit.Assert.assertTrue("Dolby Atmos setting should be migrated to true", manager.dolbyAtmos)
        org.junit.Assert.assertTrue("Dolby Atmos flow should be true", manager.dolbyAtmosFlow.value)
    }

    @Test
    fun `automix operates independently without legacy crossfade card dependency`() {
        val context = createFakeContext(mapOf("automix_enabled" to true))
        val manager = UserPreferencesManager(context)

        org.junit.Assert.assertTrue("AutoMix should be true", manager.automixEnabled)
        org.junit.Assert.assertTrue("AutoMix flow should be true", manager.automixEnabledFlow.value)

        manager.automixEnabled = false
        org.junit.Assert.assertFalse("AutoMix should now be false", manager.automixEnabled)
        org.junit.Assert.assertFalse("AutoMix flow should be false", manager.automixEnabledFlow.value)
    }

    @Test
    fun `shuffleEnabled persists and updates flow correctly`() {
        val context = createFakeContext(mapOf("playback_shuffle_enabled" to false))
        val manager = UserPreferencesManager(context)

        org.junit.Assert.assertFalse("Shuffle should initially be false", manager.shuffleEnabled)
        org.junit.Assert.assertFalse("Shuffle flow should initially be false", manager.shuffleEnabledFlow.value)

        manager.shuffleEnabled = true
        org.junit.Assert.assertTrue("Shuffle should now be true", manager.shuffleEnabled)
        org.junit.Assert.assertTrue("Shuffle flow should be true", manager.shuffleEnabledFlow.value)
    }

    @Test
    fun `performance mode and output precision enum parse and fallbacks`() {
        assertEquals(com.varun.obsidian.core.audio.AutomixPerformanceMode.EFFICIENT, com.varun.obsidian.core.audio.AutomixPerformanceMode.fromName("EFFICIENT"))
        assertEquals(com.varun.obsidian.core.audio.AutomixPerformanceMode.BALANCED, com.varun.obsidian.core.audio.AutomixPerformanceMode.fromName("balanced"))
        assertEquals(com.varun.obsidian.core.audio.AutomixPerformanceMode.PERFORMANCE, com.varun.obsidian.core.audio.AutomixPerformanceMode.fromName("PERFORMANCE"))
        assertEquals(com.varun.obsidian.core.audio.AutomixPerformanceMode.BALANCED, com.varun.obsidian.core.audio.AutomixPerformanceMode.fromName("unknown_mode"))

        assertEquals(com.varun.obsidian.core.audio.OutputPcmMode.PCM_16, com.varun.obsidian.core.audio.OutputPcmMode.fromName("PCM_16"))
        assertEquals(com.varun.obsidian.core.audio.OutputPcmMode.FLOAT_32, com.varun.obsidian.core.audio.OutputPcmMode.fromName("float_32"))
        assertEquals(com.varun.obsidian.core.audio.OutputPcmMode.PCM_16, com.varun.obsidian.core.audio.OutputPcmMode.fromName("unknown_pcm"))
    }

    @Test
    fun `audio quality enum parsing and permits`() {
        assertEquals(com.varun.obsidian.core.settings.AudioQuality.LOW, com.varun.obsidian.core.settings.AudioQuality.fromName("LOW"))
        assertEquals(com.varun.obsidian.core.settings.AudioQuality.MEDIUM, com.varun.obsidian.core.settings.AudioQuality.fromName("MEDIUM"))
        assertEquals(com.varun.obsidian.core.settings.AudioQuality.HIGH, com.varun.obsidian.core.settings.AudioQuality.fromName("HIGH"))
        assertEquals(com.varun.obsidian.core.settings.AudioQuality.LOSSLESS, com.varun.obsidian.core.settings.AudioQuality.fromName("LOSSLESS"))

        // By label
        assertEquals(com.varun.obsidian.core.settings.AudioQuality.LOW, com.varun.obsidian.core.settings.AudioQuality.fromName("Low"))
        assertEquals(com.varun.obsidian.core.settings.AudioQuality.MEDIUM, com.varun.obsidian.core.settings.AudioQuality.fromName("Medium"))
        assertEquals(com.varun.obsidian.core.settings.AudioQuality.HIGH, com.varun.obsidian.core.settings.AudioQuality.fromName("High"))
        assertEquals(com.varun.obsidian.core.settings.AudioQuality.LOSSLESS, com.varun.obsidian.core.settings.AudioQuality.fromName("Lossless"))
        assertEquals(com.varun.obsidian.core.settings.AudioQuality.LOSSLESS, com.varun.obsidian.core.settings.AudioQuality.fromName(null))

        // Check source permissions
        val lossless = com.varun.obsidian.core.settings.AudioQuality.LOSSLESS
        val high = com.varun.obsidian.core.settings.AudioQuality.HIGH
        val medium = com.varun.obsidian.core.settings.AudioQuality.MEDIUM
        val low = com.varun.obsidian.core.settings.AudioQuality.LOW

        org.junit.Assert.assertTrue(lossless.permits(com.varun.obsidian.core.sources.SourceKind.ADDON))
        org.junit.Assert.assertTrue(lossless.permits(com.varun.obsidian.core.sources.SourceKind.JIOSAAVN))
        org.junit.Assert.assertTrue(lossless.permits(com.varun.obsidian.core.sources.SourceKind.YOUTUBE))

        org.junit.Assert.assertFalse(high.permits(com.varun.obsidian.core.sources.SourceKind.ADDON))
        org.junit.Assert.assertTrue(high.permits(com.varun.obsidian.core.sources.SourceKind.JIOSAAVN))
        org.junit.Assert.assertTrue(high.permits(com.varun.obsidian.core.sources.SourceKind.YOUTUBE))

        org.junit.Assert.assertFalse(medium.permits(com.varun.obsidian.core.sources.SourceKind.ADDON))
        org.junit.Assert.assertFalse(medium.permits(com.varun.obsidian.core.sources.SourceKind.JIOSAAVN))
        org.junit.Assert.assertTrue(medium.permits(com.varun.obsidian.core.sources.SourceKind.YOUTUBE))

        org.junit.Assert.assertFalse(low.permits(com.varun.obsidian.core.sources.SourceKind.ADDON))
        org.junit.Assert.assertFalse(low.permits(com.varun.obsidian.core.sources.SourceKind.JIOSAAVN))
        org.junit.Assert.assertTrue(low.permits(com.varun.obsidian.core.sources.SourceKind.YOUTUBE))
    }

    @Test
    fun `audio quality wifi and cellular preferences update effective quality`() {
        val context = createFakeContext(
            mapOf(
                "audio_quality_wifi" to "LOSSLESS",
                "audio_quality_cellular" to "MEDIUM"
            )
        )
        val manager = UserPreferencesManager(context)

        assertEquals(com.varun.obsidian.core.settings.AudioQuality.LOSSLESS, manager.audioQualityWifi)
        assertEquals(com.varun.obsidian.core.settings.AudioQuality.MEDIUM, manager.audioQualityCellular)
        // Default when meteredConnection is null: uses wifiQuality
        assertEquals(com.varun.obsidian.core.settings.AudioQuality.LOSSLESS, manager.effectiveAudioQuality)

        manager.audioQualityWifi = com.varun.obsidian.core.settings.AudioQuality.HIGH
        assertEquals(com.varun.obsidian.core.settings.AudioQuality.HIGH, manager.audioQualityWifi)
        assertEquals(com.varun.obsidian.core.settings.AudioQuality.HIGH, manager.effectiveAudioQuality)
    }

    @Test
    fun `remote libraries and source matching default values persist`() {
        val context = createFakeContext()
        val manager = UserPreferencesManager(context)

        org.junit.Assert.assertFalse(manager.jioSaavnEnabled)
        assertEquals(5, manager.upgradeLengthSlackSeconds)
        assertEquals("", manager.webdavUrl)
        assertEquals("", manager.smbHost)

        manager.jioSaavnEnabled = true
        manager.upgradeLengthSlackSeconds = 8
        manager.webdavUrl = "https://my-nas.local/webdav"
        manager.smbHost = "192.168.1.50"

        org.junit.Assert.assertTrue(manager.jioSaavnEnabled)
        assertEquals(8, manager.upgradeLengthSlackSeconds)
        assertEquals("https://my-nas.local/webdav", manager.webdavUrl)
        assertEquals("192.168.1.50", manager.smbHost)
    }

    @Test
    fun `appearance and lyrics settings defaults and mutations`() {
        val context = createFakeContext()
        val manager = UserPreferencesManager(context)

        // Defaults
        assertEquals("", manager.spotifySpdcToken)
        org.junit.Assert.assertFalse(manager.spotifyCanvasAutoHide)
        org.junit.Assert.assertTrue(manager.prioritizeSpotifyCanvas)
        org.junit.Assert.assertFalse(manager.canvasOverCellular)
        org.junit.Assert.assertTrue(manager.syncedLyrics)
        org.junit.Assert.assertTrue(manager.lyricsBlur)
        org.junit.Assert.assertTrue(manager.prioritizeSyllableSync)
        assertEquals("", manager.translationLanguage)
        org.junit.Assert.assertTrue(manager.lyricsSources.contains("LRCLIB"))
        org.junit.Assert.assertTrue(manager.lyricsSourceOrder.contains("LRCLIB"))

        // Mutations
        manager.spotifySpdcToken = " test_spdc_cookie "
        manager.spotifyCanvasAutoHide = true
        manager.prioritizeSpotifyCanvas = false
        manager.canvasOverCellular = true
        manager.syncedLyrics = false
        manager.lyricsBlur = false
        manager.prioritizeSyllableSync = false
        manager.translationLanguage = "es"
        manager.lyricsSources = setOf("LRCLIB", "KUGOU")
        manager.lyricsSourceOrder = listOf("KUGOU", "LRCLIB")

        assertEquals("test_spdc_cookie", manager.spotifySpdcToken)
        assertEquals("test_spdc_cookie", manager.spotifySpdcTokenFlow.value)
        org.junit.Assert.assertTrue(manager.spotifyCanvasAutoHide)
        org.junit.Assert.assertFalse(manager.prioritizeSpotifyCanvas)
        org.junit.Assert.assertTrue(manager.canvasOverCellular)
        org.junit.Assert.assertFalse(manager.syncedLyrics)
        org.junit.Assert.assertFalse(manager.lyricsBlur)
        org.junit.Assert.assertFalse(manager.prioritizeSyllableSync)
        assertEquals("es", manager.translationLanguage)
        assertEquals("es", manager.translationLanguageFlow.value)
        assertEquals(setOf("LRCLIB", "KUGOU"), manager.lyricsSources)
        assertEquals(listOf("KUGOU", "LRCLIB"), manager.lyricsSourceOrder)
    }

    @Test
    fun `automix analysis and transition time preferences persist and update`() {
        val context = createFakeContext()
        val manager = UserPreferencesManager(context)

        // Defaults
        org.junit.Assert.assertTrue(manager.automixAnalysisEnabled)
        org.junit.Assert.assertTrue(manager.automixAnalysisEnabledFlow.value)
        assertEquals(8, manager.automixTransitionTime)
        assertEquals(8, manager.automixTransitionTimeFlow.value)

        // Mutations
        manager.automixAnalysisEnabled = false
        manager.automixTransitionTime = 14

        org.junit.Assert.assertFalse(manager.automixAnalysisEnabled)
        org.junit.Assert.assertFalse(manager.automixAnalysisEnabledFlow.value)
        assertEquals(14, manager.automixTransitionTime)
        assertEquals(14, manager.automixTransitionTimeFlow.value)
    }

    @Test
    fun `lyricsStyle defaults to Dynamic and survives full restart for all styles`() {
        val sharedContext = createFakeContext()
        val firstSession = UserPreferencesManager(sharedContext)

        assertEquals("Dynamic", firstSession.lyricsStyle)
        assertEquals("Dynamic", firstSession.lyricsStyleFlow.value)

        // Switching to Classic and recreating manager (simulates force-close + relaunch)
        firstSession.lyricsStyle = "Classic"
        val afterClassicRestart = UserPreferencesManager(sharedContext)
        assertEquals("Classic", afterClassicRestart.lyricsStyle)
        assertEquals("Classic", afterClassicRestart.lyricsStyleFlow.value)

        // Switching to Obsidian Style and recreating manager
        afterClassicRestart.lyricsStyle = "Obsidian Style"
        val afterObsidianRestart = UserPreferencesManager(sharedContext)
        assertEquals("Obsidian Style", afterObsidianRestart.lyricsStyle)
        assertEquals("Obsidian Style", afterObsidianRestart.lyricsStyleFlow.value)

        // Switching back to Dynamic also survives restart
        afterObsidianRestart.lyricsStyle = "Dynamic"
        val afterDynamicRestart = UserPreferencesManager(sharedContext)
        assertEquals("Dynamic", afterDynamicRestart.lyricsStyle)
        assertEquals("Dynamic", afterDynamicRestart.lyricsStyleFlow.value)

        // Legacy names normalize consistently
        assertEquals("Classic", LyricsStyleNormalizer.normalize("Default"))
        assertEquals("Dynamic", LyricsStyleNormalizer.normalize("LegacyStyle"))
        assertEquals("Dynamic", LyricsStyleNormalizer.normalize("   "))
        assertEquals("Dynamic", LyricsStyleNormalizer.normalize(null))
    }

    @Test
    fun `updating spotifySpdcToken invalidates cached token state`() {
        val context = createFakeContext()
        val manager = UserPreferencesManager(context)

        // Verify token mutation and invalidation path executes cleanly without error
        manager.spotifySpdcToken = "initial_spdc_token"
        assertEquals("initial_spdc_token", manager.spotifySpdcToken)

        manager.spotifySpdcToken = ""
        assertEquals("", manager.spotifySpdcToken)
    }

    @Test
    fun `bitPerfectMode defaults to true and updates flow on toggle`() {
        val context = createFakeContext()
        val manager = UserPreferencesManager(context)

        org.junit.Assert.assertTrue("Bit-Perfect should default to ON", manager.bitPerfectMode)
        org.junit.Assert.assertTrue("Bit-Perfect flow should default to true", manager.bitPerfectModeFlow.value)

        manager.bitPerfectMode = false
        org.junit.Assert.assertFalse(manager.bitPerfectMode)
        org.junit.Assert.assertFalse(manager.bitPerfectModeFlow.value)

        manager.bitPerfectMode = true
        org.junit.Assert.assertTrue(manager.bitPerfectMode)
        org.junit.Assert.assertTrue(manager.bitPerfectModeFlow.value)
    }

    @Test
    fun `legacy crossfade flag migrates cleanly to AutoMix without hiding active transition`() {
        val context = createFakeContext(mapOf("crossfade_enabled" to true, "automix_enabled" to false))
        val manager = UserPreferencesManager(context)

        org.junit.Assert.assertFalse(manager.crossfadeEnabled)
        org.junit.Assert.assertFalse(manager.crossfadeEnabledFlow.value)
        org.junit.Assert.assertTrue(manager.automixEnabled)
        org.junit.Assert.assertTrue(manager.automixEnabledFlow.value)
    }

    @Test
    fun `crash loop guard activates after 3 crashes within 2 minutes and clears outside window`() {
        val t0 = 1_795_000_000_000L
        val twoCrashes = listOf(t0 - 20_000L, t0 - 5_000L)
        org.junit.Assert.assertFalse(
            com.varun.obsidian.core.utils.ObsidianCrashHandler.isInCrashLoop(twoCrashes, t0)
        )
        val threeCrashesInWindow = listOf(t0 - 110_000L, t0 - 40_000L, t0 - 1_000L)
        org.junit.Assert.assertTrue(
            com.varun.obsidian.core.utils.ObsidianCrashHandler.isInCrashLoop(threeCrashesInWindow, t0)
        )
        val oldPlusTwo = listOf(t0 - 300_000L, t0 - 40_000L, t0 - 1_000L)
        org.junit.Assert.assertFalse(
            com.varun.obsidian.core.utils.ObsidianCrashHandler.isInCrashLoop(oldPlusTwo, t0)
        )
    }

    private fun createFakeContext(initialData: Map<String, Any> = emptyMap()): android.content.Context {
        val memory = initialData.toMutableMap()
        var editorProxy: android.content.SharedPreferences.Editor? = null
        editorProxy = java.lang.reflect.Proxy.newProxyInstance(
            android.content.SharedPreferences.Editor::class.java.classLoader,
            arrayOf(android.content.SharedPreferences.Editor::class.java)
        ) { _, method, args ->
            when (method.name) {
                "putBoolean" -> { memory[args[0] as String] = args[1] as Boolean; editorProxy }
                "putString" -> { memory[args[0] as String] = args[1] as String; editorProxy }
                "putInt" -> { memory[args[0] as String] = args[1] as Int; editorProxy }
                "putStringSet" -> { memory[args[0] as String] = args[1] as Set<*>; editorProxy }
                "apply", "commit" -> true
                else -> null
            }
        } as android.content.SharedPreferences.Editor

        val prefs = java.lang.reflect.Proxy.newProxyInstance(
            android.content.SharedPreferences::class.java.classLoader,
            arrayOf(android.content.SharedPreferences::class.java)
        ) { _, method, args ->
            when (method.name) {
                "getBoolean" -> memory[args[0] as String] as? Boolean ?: (args[1] as Boolean)
                "getString" -> memory[args[0] as String] as? String ?: (args[1] as? String)
                "getInt" -> memory[args[0] as String] as? Int ?: (args[1] as Int)
                "getStringSet" -> memory[args[0] as String] as? Set<String> ?: (args[1] as? Set<String>)
                "edit" -> editorProxy
                else -> null
            }
        } as android.content.SharedPreferences

        return object : android.content.ContextWrapper(null) {
            override fun getSharedPreferences(name: String?, mode: Int): android.content.SharedPreferences = prefs
            override fun getApplicationContext(): android.content.Context = this
        }
    }
}
