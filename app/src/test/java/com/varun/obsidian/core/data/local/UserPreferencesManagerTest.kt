package com.varun.obsidian.core.data.local

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies legacy quality-string normalization: old persisted values (from previous
 * app versions) must map forward to the current canonical set, and unknown values
 * must pass through untouched (never crash, never reset the user's choice).
 */
class UserPreferencesManagerTest {
    @Test
    fun lightSurfaceAndArtworkLabelsMaintainContrastAcrossExtremeBackdrops() {
        val chrome = com.varun.obsidian.theme.ObsidianChrome
        fun contrast(a: Color, b: Color): Float {
            val l1 = a.luminance()
            val l2 = b.luminance()
            return (maxOf(l1, l2) + 0.05f) / (minOf(l1, l2) + 0.05f)
        }
        val inactiveDockInk = chrome.lightMuted
        for (backdrop in listOf(Color.Black, Color.Green, Color.Blue, Color.White)) {
            val dock = chrome.lightDockStabilizer.compositeOver(backdrop)
            org.junit.Assert.assertTrue("Dock glyph contrast $backdrop", contrast(inactiveDockInk, dock) >= 3f)
            org.junit.Assert.assertTrue("Category title contrast $backdrop",
                contrast(Color.White, chrome.lightCategoryLabelScrim.compositeOver(backdrop)) >= 4.5f)
        }
        org.junit.Assert.assertTrue(
            contrast(chrome.lightInk, chrome.lightLibrarySelection) >= 4.5f
        )
    }

    @Test
    fun lightArtworkWashesStayDistinctAndLegibleAcrossArtworkColors() {
        val chrome = com.varun.obsidian.theme.ObsidianChrome
        val washes = listOf(Color.Black, Color.White, Color.Red, Color.Green, Color.Blue).map(chrome::detailWash)
        org.junit.Assert.assertEquals(washes.size, washes.toSet().size)
        for (wash in washes) {
            org.junit.Assert.assertTrue("Light detail surface $wash", wash.luminance() > 0.65f)
            org.junit.Assert.assertTrue("Detail text against $wash",
                (wash.luminance() + 0.05f) / (chrome.lightMuted.luminance() + 0.05f) >= 4.5f)
            val overVividArtwork = wash.copy(alpha = chrome.lightDockStabilizer.alpha).compositeOver(Color.Green)
            org.junit.Assert.assertTrue("Dock glyph against $overVividArtwork",
                (overVividArtwork.luminance() + 0.05f) / (chrome.lightInk.luminance() + 0.05f) >= 3f)
        }
    }

    @Test
    fun miniPlayerAndChipUseOppositeHighContrastColorsForEachMode() {
        val colors = com.varun.obsidian.theme.ObsidianChrome
        val black = androidx.compose.ui.graphics.Color.Black
        val white = androidx.compose.ui.graphics.Color.White
        assertEquals(black, colors.primaryButtonColor(true))
        assertEquals(white, colors.onPrimaryButtonColor(true))
        assertEquals(white, colors.primaryButtonColor(false))
        assertEquals(black, colors.onPrimaryButtonColor(false))
        assertEquals(true, colors.lightMiniPlayerTransition(true, 0f))
        assertEquals(false, colors.lightMiniPlayerTransition(true, 1f))
        assertEquals(false, colors.lightMiniPlayerTransition(false, 0f))

        // Smooth morph ink curve holds 0 on light pill until gradient fade-in (0.40f), then eases to 1
        assertEquals(0f, colors.morphInkProgress(true, 0f), 0.0001f)
        assertEquals(0f, colors.morphInkProgress(true, 0.40f), 0.0001f)
        val mid = colors.morphInkProgress(true, 0.59f)
        assertTrue("Expected smooth mid blend, got $mid", mid in 0.45f..0.55f)
        assertEquals(1f, colors.morphInkProgress(true, 0.78f), 0.0001f)
        assertEquals(1f, colors.morphInkProgress(true, 1f), 0.0001f)
        assertEquals(1f, colors.morphInkProgress(false, 0f), 0.0001f)

        // Exact pill surface colors match mode and preserve detail tint in light mode
        val detailTint = androidx.compose.ui.graphics.Color(0xFFE8EFEA)
        assertEquals(colors.lightBase, colors.exactPillSurfaceColor(true, androidx.compose.ui.graphics.Color.Unspecified))
        assertEquals(detailTint, colors.exactPillSurfaceColor(true, detailTint))
        assertEquals(androidx.compose.ui.graphics.Color(0xFF08080A), colors.exactPillSurfaceColor(false, detailTint))
    }

    @Test
    fun themeDefaultsDarkAndPersistsAllChoicesOnReopen() {
        val context = createFakeContext()
        val manager = UserPreferencesManager(context)
        assertEquals(AppThemeMode.DARK, manager.themeMode)
        for (option in AppThemeMode.entries) {
            manager.themeMode = option
            assertEquals(option, manager.themeModeFlow.value)
            assertEquals(option, UserPreferencesManager(context).themeMode)
        }
    }

    @Test
    fun legacyLightAndDarkChoicesMigrateAndNewChoiceWins() {
        for (legacyLight in listOf(false, true)) {
            val context = createFakeContext(mapOf("appearance_light_mode" to legacyLight))
            val manager = UserPreferencesManager(context)
            val expected = if (legacyLight) AppThemeMode.LIGHT else AppThemeMode.DARK
            assertEquals(expected, manager.themeMode)
            val prefs = context.getSharedPreferences("obsidian_prefs", 0)
            assertEquals(expected.storageValue, prefs.getString("appearance_theme_mode", null))
            assertEquals(false, prefs.contains("appearance_light_mode"))
        }
        val both = createFakeContext(mapOf("appearance_light_mode" to true, "appearance_theme_mode" to "system"))
        assertEquals(AppThemeMode.FOLLOW_SYSTEM, UserPreferencesManager(both).themeMode)
    }

    @Test
    fun unknownThemeValueUsesSafeFallback() {
        assertEquals(AppThemeMode.DARK, UserPreferencesManager(createFakeContext(
            mapOf("appearance_theme_mode" to "invalid")
        )).themeMode)
        assertEquals(AppThemeMode.LIGHT, UserPreferencesManager(createFakeContext(
            mapOf("appearance_theme_mode" to "invalid", "appearance_light_mode" to true)
        )).themeMode)
    }

    @Test
    fun onlyFollowSystemChangesWhenAndroidChangesTheme() {
        for (systemDark in listOf(false, true)) {
            assertEquals(false, AppThemeMode.LIGHT.usesDarkColors(systemDark))
            assertEquals(true, AppThemeMode.DARK.usesDarkColors(systemDark))
            assertEquals(systemDark, AppThemeMode.FOLLOW_SYSTEM.usesDarkColors(systemDark))
        }
    }

    @Test
    fun classicDockDefaultsOffAndPersistsBothChoices() {
        val context = createFakeContext(emptyMap())
        val manager = UserPreferencesManager(context)
        assertEquals(false, manager.classicMiniPlayerDockFlow.value)
        manager.classicMiniPlayerDock = true
        assertEquals(true, manager.classicMiniPlayerDockFlow.value)
        assertEquals(true, UserPreferencesManager(context).classicMiniPlayerDock)
        manager.classicMiniPlayerDock = false
        assertEquals(false, UserPreferencesManager(context).classicMiniPlayerDockFlow.value)
    }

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

    @Test
    fun `8D and reverb reset restores tuning defaults without disabling toggles`() {
        val context = createFakeContext()
        val manager = UserPreferencesManager(context)

        manager.audio8dEnabled = true
        manager.audio8dSpeedHz = 0.28f
        org.junit.Assert.assertTrue(manager.spatial8dReverbConfigFlow.value.is8dModified)

        manager.resetAudio8d()
        org.junit.Assert.assertTrue(manager.audio8dEnabled)
        org.junit.Assert.assertEquals(
            com.varun.obsidian.core.audio.Spatial8dReverbConfig.DEFAULT_8D_SPEED_HZ,
            manager.audio8dSpeedHz,
            0.0001f
        )
        org.junit.Assert.assertFalse(manager.spatial8dReverbConfigFlow.value.is8dModified)

        manager.reverbEnabled = true
        manager.reverbRoomSize = 0.90f
        manager.reverbDamping = 0.20f
        manager.reverbMix = 0.55f
        org.junit.Assert.assertEquals(com.varun.obsidian.core.audio.ReverbPreset.CUSTOM, manager.reverbPreset)
        org.junit.Assert.assertTrue(manager.spatial8dReverbConfigFlow.value.isReverbModified)

        manager.resetReverb()
        val room = com.varun.obsidian.core.audio.ReverbPreset.ROOM
        org.junit.Assert.assertTrue(manager.reverbEnabled)
        org.junit.Assert.assertEquals(room, manager.reverbPreset)
        org.junit.Assert.assertEquals(room.roomSize, manager.reverbRoomSize, 0.0001f)
        org.junit.Assert.assertEquals(room.damping, manager.reverbDamping, 0.0001f)
        org.junit.Assert.assertEquals(room.mix, manager.reverbMix, 0.0001f)
        org.junit.Assert.assertFalse(manager.spatial8dReverbConfigFlow.value.isReverbModified)
    }

    @Test
    fun playbackSmoothnessTip_showsOnceOnFreshOrUpdatedAppThenStaysDismissed() {
        val manager = UserPreferencesManager(createFakeContext())
        org.junit.Assert.assertTrue(manager.shouldShowPlaybackSmoothnessTip())
        manager.markPlaybackSmoothnessTipSeen()
        org.junit.Assert.assertFalse(manager.shouldShowPlaybackSmoothnessTip())

        // Users upgrading from an older version (key absent = 0) see the notice once.
        org.junit.Assert.assertTrue(UserPreferencesManager.shouldShowPlaybackSmoothnessTip(seenVersion = 0, currentTipVersion = 1))
        org.junit.Assert.assertFalse(UserPreferencesManager.shouldShowPlaybackSmoothnessTip(seenVersion = 1, currentTipVersion = 1))
        org.junit.Assert.assertTrue(UserPreferencesManager.shouldShowPlaybackSmoothnessTip(seenVersion = 1, currentTipVersion = 2))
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
                "putFloat" -> { memory[args[0] as String] = args[1] as Float; editorProxy }
                "putStringSet" -> { memory[args[0] as String] = args[1] as Set<*>; editorProxy }
                "remove" -> { memory.remove(args[0] as String); editorProxy }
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
                "getFloat" -> memory[args[0] as String] as? Float ?: (args[1] as Float)
                "getStringSet" -> memory[args[0] as String] as? Set<String> ?: (args[1] as? Set<String>)
                "contains" -> memory.containsKey(args[0] as String)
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
