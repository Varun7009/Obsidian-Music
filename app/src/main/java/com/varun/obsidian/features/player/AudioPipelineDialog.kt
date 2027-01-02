package com.varun.obsidian.features.player

import com.varun.obsidian.theme.ObsidianChrome
import com.varun.obsidian.core.components.LightModalStyle
import android.content.Context
import android.media.AudioManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.varun.obsidian.core.audio.AudioOutputStatus
import com.varun.obsidian.core.audio.AudioQuality
import com.varun.obsidian.core.audio.AudioRouting
import com.varun.obsidian.core.audio.OutputPcmMode
import com.varun.obsidian.core.audio.dsp.DbfbMode
import com.varun.obsidian.core.audio.dsp.JadooDspManager
import com.varun.obsidian.core.data.local.UserPreferencesManager
import com.varun.obsidian.core.playback.CrossfadeCoordinator
import com.varun.obsidian.core.sources.NerdStats

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.platform.LocalConfiguration

@Composable
fun AudioPipelineDialog(
    userPreferencesManager: UserPreferencesManager,
    crossfadeCoordinator: CrossfadeCoordinator,
    dspManager: JadooDspManager,
    onDismiss: () -> Unit,
    trackAudioQuality: AudioQuality? = null,
    mediaId: String? = null
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.screenWidthDp > configuration.screenHeightDp
    val maxDialogHeight = (configuration.screenHeightDp * (if (isLandscape) 0.88f else 0.85f)).dp.coerceAtLeast(if (isLandscape) 220.dp else 360.dp)

    val nerdStats by NerdStats.current.collectAsStateWithLifecycle()
    val racingLossless by NerdStats.racingLossless.collectAsStateWithLifecycle()
    val crossfadeState by crossfadeCoordinator.crossfadeState.collectAsStateWithLifecycle()

    val isStillRacing = mediaId != null && mediaId in racingLossless

    // ── Authoritative Quality & Format Resolution ─────────────────────────────
    val isLossless = trackAudioQuality?.lossless == true || nerdStats?.isLossless == true
    val resolvedBitDepth = trackAudioQuality?.bitDepth ?: nerdStats?.bitDepth ?: nerdStats?.claimed?.bitDepth
    val sampleRateHz = trackAudioQuality?.sampleRateHz
        ?: nerdStats?.sampleRateHz
        ?: nerdStats?.claimed?.sampleRateHz
        ?: if (isLossless) 44100 else 48000

    val isHiRes = isLossless && (
        (resolvedBitDepth ?: 0) > 16 ||
        sampleRateHz > 48_000 ||
        nerdStats?.isHiRes == true
    )

    val tierTitle = when {
        isHiRes -> "Hi-Res Lossless"
        isLossless -> "Lossless Audio"
        nerdStats?.isDolbyAtmos == true -> "Dolby Atmos"
        nerdStats?.isHiQuality == true -> "High Quality"
        else -> "Standard Quality"
    }

    val tierAccent = when {
        isHiRes -> Color(0xFFFFD54F) // Master Gold
        isLossless -> Color(0xFF64B5F6) // Lossless Blue
        nerdStats?.isDolbyAtmos == true -> Color(0xFFCE93D8) // Spatial Purple
        nerdStats?.isHiQuality == true -> Color(0xFF81D4FA) // Cyan
        else -> Color(0xFF81C784) // Balanced Green
    }

    // Source Provider
    val rawSource = trackAudioQuality?.sourceName ?: nerdStats?.sourceName ?: "YouTube Music"
    val sourceName = when {
        rawSource.contains("download", ignoreCase = true) -> "Downloaded Local File"
        isStillRacing -> "$rawSource (Upgrading...)"
        else -> rawSource
    }

    // Codec Format
    val codec = when {
        trackAudioQuality != null && trackAudioQuality.codec.isNotBlank() -> trackAudioQuality.codec.uppercase()
        nerdStats?.mimeType != null -> NerdStats.codecLabel(nerdStats?.mimeType)
        nerdStats?.claimed?.codec != null -> nerdStats?.claimed?.codec?.uppercase()
        isLossless -> "FLAC"
        else -> "Opus"
    } ?: "Opus"

    // Bit Depth
    val bitDepth = when {
        nerdStats?.isDolbyAtmos == true -> "Object-Based Immersive Spatial Audio"
        isHiRes -> "${resolvedBitDepth ?: 24}-bit (Studio Master)"
        isLossless -> "${resolvedBitDepth ?: 16}-bit (CD Quality)"
        else -> "Lossy (Compressed Stream)"
    }

    // Sample Rate
    val sampleRate = NerdStats.megahertzLabel(sampleRateHz) ?: "44.1 kHz"

    // Bitrate
    val channelCount = trackAudioQuality?.channels ?: nerdStats?.channels ?: 2
    val measuredKbps = nerdStats?.bitrateKbps?.takeIf { it > 0 } ?: nerdStats?.claimed?.kbps?.takeIf { it > 0 }
    val bitrate = when {
        isHiRes -> {
            val calc = ((sampleRateHz.toLong() * (resolvedBitDepth ?: 24) * channelCount) / 1000).toInt()
            measuredKbps?.let { "$it kbps (VBR FLAC)" } ?: "~${calc / 2} kbps (VBR Studio FLAC)"
        }
        isLossless -> {
            measuredKbps?.let { "$it kbps (Lossless)" } ?: "~920 kbps (VBR Lossless)"
        }
        measuredKbps != null -> "$measuredKbps kbps"
        else -> "160 kbps (VBR)"
    }

    // Channels
    val channels = when (channelCount) {
        1 -> "Mono (1.0 ch)"
        2 -> "Stereo (2.0 ch)"
        6 -> "5.1 Surround (6.0 ch)"
        else -> "$channelCount Channels"
    }

    // Active Audio Output Device (queried off the Main thread to avoid AudioPortEventHandler stalls)
    val outputDeviceName by produceState(initialValue = "Default Audio Output", key1 = context) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (am != null) {
                val devices = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                val active = AudioRouting.activeOf(devices, null)
                val prod = active?.productName?.toString()?.takeIf { it.isNotBlank() }
                when (active?.let { AudioRouting.kindOf(it.type) }) {
                    AudioRouting.Kind.BLUETOOTH -> if (prod != null) "Bluetooth ($prod)" else "Bluetooth Audio"
                    AudioRouting.Kind.WIRED -> if (prod != null) "Wired ($prod)" else "Wired Headphones / Headset"
                    AudioRouting.Kind.USB -> if (prod != null) "USB DAC ($prod)" else "USB DAC / Audio Interface"
                    AudioRouting.Kind.HDMI -> if (prod != null) "HDMI ($prod)" else "HDMI / External Display"
                    AudioRouting.Kind.PHONE -> "Internal Stereo Speakers"
                    else -> "Default Audio Output"
                }
            } else {
                "Default Audio Output"
            }
        }
    }

    // DSP States
    val audioOutputStatus by AudioOutputStatus.current.collectAsStateWithLifecycle()
    val bitPerfectMode by userPreferencesManager.bitPerfectModeFlow.collectAsStateWithLifecycle()
    val spatial8dReverb by userPreferencesManager.spatial8dReverbConfigFlow.collectAsStateWithLifecycle()
    val spatialEnabled = userPreferencesManager.spatialAudioEnabled
    val automixEnabled = userPreferencesManager.automixEnabled
    val pcmMode = userPreferencesManager.outputPcmMode

    val masterEnabled by dspManager.masterEnabled.collectAsStateWithLifecycle()
    val dspAttached by dspManager.isAttached.collectAsStateWithLifecycle()
    val dspAttachError by dspManager.attachError.collectAsStateWithLifecycle()
    val dspPreset by dspManager.selectedPresetName.collectAsStateWithLifecycle()
    val dbfbMode by dspManager.dbfbMode.collectAsStateWithLifecycle()
    val analogBass by dspManager.analogBassEnabled.collectAsStateWithLifecycle()
    val peqEnabled by dspManager.peqEnabled.collectAsStateWithLifecycle()
    val peqBands by dspManager.peqBandStates.collectAsStateWithLifecycle()

    val dspStatus = PipelineDspStatus(
        bitPerfect = bitPerfectMode,
        masterEnabled = masterEnabled,
        attached = dspAttached,
        attachFailed = dspAttachError != null,
        presetName = dspPreset,
        peqEnabled = peqEnabled,
        peqBandsOn = peqBands.count { it.isEnabled },
    )
    val effectiveSpatialEnabled = !bitPerfectMode && spatialEnabled

    val otherEffectsActive = effectiveSpatialEnabled || spatial8dReverb.isActive || crossfadeState.isCrossfading
    val isBitExact = isPipelineBitExact(
        lossless = isLossless,
        outputExact = audioOutputStatus.outputExact,
        dsp = dspStatus,
        otherEffectsActive = otherEffectsActive,
    )

    val pulseAnim = remember { Animatable(0.4f) }
    LaunchedEffect(isStillRacing) {
        if (isStillRacing) {
            pulseAnim.animateTo(
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(800, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Reverse
                )
            )
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                ),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.92f)
                    .then(if (isLandscape) Modifier.widthIn(max = 560.dp) else Modifier)
                    .heightIn(max = maxDialogHeight)
                    .clip(RoundedCornerShape(24.dp))
                    .background(ObsidianChrome.neutral(Color.Black, LightModalStyle.surface))
                    .border(1.dp, ObsidianChrome.neutral(Color.White.copy(alpha = 0.10f), LightModalStyle.border), RoundedCornerShape(24.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {} // Consume click inside dialog card so it doesn't dismiss
                    )
                    .padding(20.dp)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth()
                ) {
                    // Header Row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "Audio Pipeline",
                                    style = MaterialTheme.typography.titleLarge.copy(
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 20.sp
                                    ),
                                    color = ObsidianChrome.neutral(Color.White, LightModalStyle.title)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                // Top Tier Badge Chip
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(tierAccent.copy(alpha = 0.18f))
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = tierTitle.uppercase(),
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 9.sp,
                                            letterSpacing = 0.5.sp
                                        ),
                                        color = ObsidianChrome.neutral(tierAccent, LightModalStyle.selected)
                                    )
                                }
                            }
                        }

                        // Close Button
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(ObsidianChrome.neutral(Color(0xFF222226), LightModalStyle.disabled))
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = onDismiss
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Close",
                                tint = ObsidianChrome.neutral(Color.White, LightModalStyle.title),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    // Scrollable Pipeline Content
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState())
                    ) {
                        // Section 1: Source & Stream Info
                        PipelineSection(
                            icon = Icons.AutoMirrored.Rounded.InsertDriveFile,
                            title = "Source & Stream Metadata",
                            accentColor = ObsidianChrome.neutral(tierAccent, LightModalStyle.selected)
                        ) {
                            PipelineRow("Provider Source", sourceName)
                            PipelineRow("Codec Format", codec)
                            PipelineRow("Bit Depth", bitDepth)
                            PipelineRow("Sample Rate", sampleRate)
                            PipelineRow("Container Bitrate", bitrate)
                            PipelineRow("Channel Layout", channels)
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        // Section 2: Decoder Stage
                        val decoderLabel = when {
                            !nerdStats?.decoderName.isNullOrBlank() -> nerdStats!!.decoderName!!
                            isLossless -> "Media3 FLAC Lossless Decoder"
                            codec.equals("Opus", ignoreCase = true) -> "MediaCodec Opus Decoder"
                            codec.equals("AAC", ignoreCase = true) -> "MediaCodec AAC Hardware Decoder"
                            else -> "MediaCodec Audio Decoder"
                        }
                        PipelineSection(
                            icon = Icons.Rounded.Memory,
                            title = "Decoder Engine",
                            accentColor = ObsidianChrome.neutral(Color(0xFF64B5F6), LightModalStyle.selected)
                        ) {
                            PipelineRow("Decoder Engine", decoderLabel)
                            PipelineRow("Native Sample Rate", sampleRate)
                            PipelineRow("Internal Precision", if (audioOutputStatus.dspFormat == "Bit-Exact Bypass") "Direct Native PCM (Zero-Copy)" else "32-bit Float PCM (IEEE 754)")
                            PipelineRow("Processing Pipeline", when {
                                dspStatus.isProcessing && spatial8dReverb.isActive -> "JadOO Studio DSP + 8D/Reverb"
                                dspStatus.isProcessing -> "JadOO Studio DSP Engine"
                                spatial8dReverb.isActive -> "Obsidian 32-bit Float FX (8D/Reverb)"
                                dspStatus.isUnavailable -> "Direct Passthrough (EQ Unavailable)"
                                dspStatus.isActive -> "Waiting for Audio (EQ Enabled)"
                                else -> "Direct Zero-Copy Passthrough"
                            })
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        // Section 3: JadOO DSP Chain
                        PipelineSection(
                            icon = Icons.Rounded.GraphicEq,
                            title = "JadOO DSP & Effects Chain",
                            accentColor = ObsidianChrome.neutral(Color(0xFFFFB74D), Color(0xFF855214))
                        ) {
                            PipelineRow("Master DSP", dspStatus.masterLabel)
                            PipelineRow("Equalizer Profile", dspStatus.equalizerLabel)
                            PipelineRow("Parametric EQ", dspStatus.parametricLabel)
                            PipelineRow("Dynamic Bass (DBFB)", dspStatus.dbfbLabel(dbfbMode.toString(), dbfbMode != DbfbMode.Off))
                            PipelineRow("Analog Bass / Pultec", dspStatus.analogBassLabel(analogBass))
                            PipelineRow("Spatial Audio", when {
                                bitPerfectMode -> "Bypassed (Bit-Perfect)"
                                effectiveSpatialEnabled -> "Enabled (3D HRTF Binaural)"
                                else -> "Disabled (Stereo Passthrough)"
                            })
                            PipelineRow("8D & Reverb", when {
                                spatial8dReverb.enabled8d && spatial8dReverb.reverbEnabled ->
                                    "Active (8D + ${spatial8dReverb.reverbPreset.label})"
                                spatial8dReverb.enabled8d -> "Active (8D Audio)"
                                spatial8dReverb.reverbEnabled ->
                                    "Active (Reverb · ${spatial8dReverb.reverbPreset.label})"
                                else -> "Disabled"
                            })
                            PipelineRow("AutoMix Transition", if (crossfadeState.isCrossfading) "Active (Mixing Streams)" else if (automixEnabled) "Standby" else "Disabled")
                            PipelineRow("DSP Bit-Exactness", bitExactnessLabel(
                                bitExact = isBitExact,
                                lossless = isLossless,
                                dsp = dspStatus,
                                fx8dReverbActive = spatial8dReverb.isActive,
                                otherEffectsActive = otherEffectsActive,
                            ))
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        // Section 4: Audio Output Sink
                        val sinkPrecisionText = audioOutputStatus.outputExactDetail
                            ?.takeIf { it.isNotBlank() }
                            ?: if (pcmMode == OutputPcmMode.FLOAT_32) "32-bit Float AudioTrack" else "16-bit Integer AudioTrack"
                        val mixerModeText = when {
                            audioOutputStatus.hardwareBitPerfect ->
                                "API 34+ Hardware Bit-Perfect (${audioOutputStatus.hardwareBitPerfectDetail ?: "USB DAC"})"
                            bitPerfectMode && audioOutputStatus.outputExact ->
                                "App Bit-Exact PCM (Android OS Mixer)"
                            else -> "Standard Android OS Mixer"
                        }
                        val signalVerdict = when {
                            audioOutputStatus.hardwareBitPerfect && isBitExact -> "● Hardware Bit-Perfect Passthrough"
                            isBitExact -> "● Bit-Exact App PCM Passthrough"
                            isLossless && dspStatus.isProcessing -> "JadOO 32-bit Lossless Studio Chain"
                            isLossless -> "High-Fidelity Android AudioTrack"
                            dspStatus.isProcessing -> "JadOO DSP Enhanced Audio"
                            else -> "Standard Android AudioTrack"
                        }
                        PipelineSection(
                            icon = Icons.Rounded.Speaker,
                            title = "Audio Output Sink",
                            accentColor = ObsidianChrome.neutral(Color(0xFF81C784), Color(0xFF216238))
                        ) {
                            PipelineRow("Output Route", outputDeviceName)
                            PipelineRow("Sink Precision", sinkPrecisionText)
                            PipelineRow("Mixer Mode", mixerModeText)
                            PipelineRow("Sink Sample Rate", sampleRate)
                            PipelineRow(
                                label = "Signal Verdict",
                                value = signalVerdict,
                                highlight = isBitExact
                            )
                        }

                        Spacer(modifier = Modifier.height(14.dp))
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    // Done Button
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(ObsidianChrome.neutral(Color(0xFF222226), LightModalStyle.disabled))
                            .clickable { onDismiss() }
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Done",
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 15.sp
                            ),
                            color = ObsidianChrome.neutral(Color.White, LightModalStyle.title)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PipelineSection(
    icon: ImageVector,
    title: String,
    accentColor: Color,
    content: @Composable () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(ObsidianChrome.neutral(Color(0xFF141417), LightModalStyle.field))
            .padding(14.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(bottom = 8.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp
                ),
                color = ObsidianChrome.neutral(Color.White.copy(alpha = 0.92f), LightModalStyle.title)
            )
        }
        content()
    }
}

@Composable
private fun PipelineRow(
    label: String,
    value: String,
    highlight: Boolean = false
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
            color = ObsidianChrome.neutral(Color.White.copy(alpha = 0.55f), LightModalStyle.supporting)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall.copy(
                fontWeight = if (highlight) FontWeight.Bold else FontWeight.Medium,
                fontSize = 12.sp
            ),
            color = if (highlight) ObsidianChrome.neutral(Color(0xFF81C784), Color(0xFF216238)) else ObsidianChrome.neutral(Color.White.copy(alpha = 0.90f), LightModalStyle.title),
            textAlign = TextAlign.End
        )
    }
}
