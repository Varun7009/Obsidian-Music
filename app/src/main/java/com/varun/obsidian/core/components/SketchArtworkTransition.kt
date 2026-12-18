package com.varun.obsidian.core.components

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint as AndroidPaint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.varun.obsidian.core.artwork.ArtworkContourExtractor
import com.varun.obsidian.core.artwork.ArtworkKey
import com.varun.obsidian.core.artwork.ArtworkState
import com.varun.obsidian.core.data.local.TrackTransitionStyle
import com.varun.obsidian.core.playback.CrossfadeCoordinator
import com.varun.obsidian.core.playback.PlaybackState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin

internal object SketchTransitionTimeline {
    const val MASTER_DURATION_MS = 2900
    const val STAGE1_END_MS = 680f
    const val STAGE2_END_MS = 1220f
    const val STAGE3_END_MS = 1980f
    const val STAGE4_HOLD_END_MS = 2160f

    const val STAGE1_FRACTION = STAGE1_END_MS / MASTER_DURATION_MS
    const val STAGE2_FRACTION = STAGE2_END_MS / MASTER_DURATION_MS

    /**
     * Maps live Crossfade / AutoMix progress [0f..1f] monotonically across all 4 transition stages
     * so visual speed matches audio duration seamlessly without ever skipping any stage.
     */
    fun stageMsFromMixProgress(mixProgress: Float): Float {
        val p = mixProgress.coerceIn(0f, 1f)
        return when {
            p < 0.24f -> (p / 0.24f) * STAGE1_END_MS
            p < 0.48f -> STAGE1_END_MS + ((p - 0.24f) / 0.24f) * (STAGE2_END_MS - STAGE1_END_MS)
            p < 0.72f -> STAGE2_END_MS + ((p - 0.48f) / 0.24f) * (STAGE3_END_MS - STAGE2_END_MS)
            p < 0.77f -> STAGE3_END_MS + ((p - 0.72f) / 0.05f) * (STAGE4_HOLD_END_MS - STAGE3_END_MS)
            else -> STAGE4_HOLD_END_MS + ((p - 0.77f) / 0.23f) * (MASTER_DURATION_MS - STAGE4_HOLD_END_MS)
        }.coerceIn(0f, MASTER_DURATION_MS.toFloat())
    }

    /** Inverse lookup used when a mix settles early so residual wall-clock completion continues cleanly. */
    fun progressFractionFromMix(mixProgress: Float): Float =
        progressFractionFromMix(mixProgress, TrackTransitionStyle.SKETCH)

    /** Style-aware mix progress lookup: continuous 0..1 for Shatter, 4-stage curve for Sketch. */
    fun progressFractionFromMix(
        mixProgress: Float,
        transitionStyle: TrackTransitionStyle,
    ): Float = when (transitionStyle) {
        TrackTransitionStyle.SHATTER -> mixProgress.coerceIn(0f, 1f)
        TrackTransitionStyle.SKETCH -> (stageMsFromMixProgress(mixProgress) / MASTER_DURATION_MS.toFloat()).coerceIn(0f, 1f)
        TrackTransitionStyle.CLASSIC -> 1f
    }

    /**
     * Prevents duplicate transition replays or backwards jumps when live Crossfade / AutoMix
     * state catches up slightly after the card already started animating the same incoming track.
     */
    fun resolveAdoptedMixFraction(
        currentWallFraction: Float,
        incomingMixFraction: Float,
        isSameTrackTransitionInFlight: Boolean,
        transitionStyle: TrackTransitionStyle = TrackTransitionStyle.SKETCH,
    ): Float {
        val mixFrac = progressFractionFromMix(incomingMixFraction, transitionStyle)
        return if (isSameTrackTransitionInFlight && currentWallFraction in 0.001f..0.989f) {
            maxOf(currentWallFraction, mixFrac)
        } else {
            mixFrac
        }
    }
}

private const val MASTER_DURATION_MS = SketchTransitionTimeline.MASTER_DURATION_MS
private const val STAGE1_END_MS = SketchTransitionTimeline.STAGE1_END_MS
private const val STAGE2_END_MS = SketchTransitionTimeline.STAGE2_END_MS
private const val STAGE3_END_MS = SketchTransitionTimeline.STAGE3_END_MS
private const val STAGE4_HOLD_END_MS = SketchTransitionTimeline.STAGE4_HOLD_END_MS

private val SweepEase = CubicBezierEasing(0.28f, 0.0f, 0.18f, 1.0f)

/**
 * Full-Resolution GPU Graphite Pencil + Sculpted Diagonal Lens-Prism Wave Shader.
 *
 * Visual Craft:
 * - Sculpted diagonal + parabolic arc frontier with multi-harmonic silk ripple and optical
 *   refraction + subtle prismatic RGB split strictly along the moving crest (0 at start/end).
 * - Crisp ColorDodge Graphite Pencil Drawing with multi-weight contours, 45° / -45° cross-hatching,
 *   and subtle cold-press sketchbook paper grain.
 * - Stage 4 directional-radial watercolor color bloom expanding from incoming side across shadows ->
 *   highlights with a soft amber-ivory wash rim before settling seamlessly 1:1.
 * - Strict Adreno SkSL/AGSL NaN safety (all smoothstep edges strictly lo < hi; zero pow(0) calls;
 *   premultiplied alpha invariant strictly enforced).
 */
private const val CINEMATIC_PENCIL_WAVE_AGSL = """
uniform shader uArt;
uniform float2 uSize;
uniform float uProgress;
uniform float uMode;
uniform float uDir;
uniform float uBand;
uniform float uGlow;

float lumOf(half3 c) {
    return dot(float3(c), float3(0.299, 0.587, 0.114));
}

half4 main(float2 fragCoord) {
    float u = clamp(fragCoord.x / max(uSize.x, 1.0), 0.0, 1.0);
    float v = clamp(fragCoord.y / max(uSize.y, 1.0), 0.0, 1.0);
    float axis = (uDir > 0.0) ? u : (1.0 - u);

    // Sculpted calligraphic diagonal + parabolic arc frontier with organic multi-harmonic ripples
    float band = max(uBand, 0.04);
    float vCentered = v - 0.5;
    float diag = vCentered * 0.16;
    float bow = (vCentered * vCentered) * 0.44;
    float silk = sin(v * 7.2 + uProgress * 6.0) * 0.030
               + sin(v * 17.0 - uProgress * 8.5) * 0.012
               + cos(axis * 9.0 + v * 11.0) * 0.012;
    float frontPos = clamp(axis + diag + bow + silk, 0.0, 1.24);
    float mWave = smoothstep(0.0, 1.0, (uProgress * (1.28 + band) - frontPos) / band);
    float zWave = clamp(sin(mWave * 3.14159265), 0.0, 1.0);

    // Optical refraction + subtle chromatic prism split ONLY along active wave crest (0 at m=0 & m=1)
    float refractAmt = (uMode < 2.5) ? (zWave * zWave) : 0.0;
    float2 refractDelta = float2(
        -uDir * refractAmt * 13.0,
        cos(v * 12.0 + uProgress * 6.0) * refractAmt * 5.5
    );
    float2 sampleCoord = fragCoord + refractDelta;

    half4 center = uArt.eval(sampleCoord);
    half4 rawCenter = uArt.eval(fragCoord);

    // Subtle RGB dispersion shimmer on the lens crest; blends cleanly to exact center when zWave==0
    float splitPx = refractAmt * 4.2;
    half rSplit = uArt.eval(sampleCoord + float2(uDir * splitPx, 0.0)).r;
    half bSplit = uArt.eval(sampleCoord - float2(uDir * splitPx, 0.0)).b;
    half4 lensCenter = half4(
        mix(center.r, rSplit, half(refractAmt * 0.65)),
        center.g,
        mix(center.b, bSplit, half(refractAmt * 0.65)),
        center.a
    );

    float l0 = lumOf(center.rgb);

    // Three-ring anisotropic sampling for ColorDodge graphite tone & multi-weight contours
    float r1 = 1.4;
    float r2 = 3.8;
    float r3 = 7.5;
    float d2 = 2.7;
    float d3 = 5.3;

    half3 cN1  = uArt.eval(sampleCoord + float2( 0.0, -r1)).rgb;
    half3 cS1  = uArt.eval(sampleCoord + float2( 0.0,  r1)).rgb;
    half3 cW1  = uArt.eval(sampleCoord + float2(-r1,  0.0)).rgb;
    half3 cE1  = uArt.eval(sampleCoord + float2( r1,  0.0)).rgb;

    half3 cNW2 = uArt.eval(sampleCoord + float2(-d2, -d2)).rgb;
    half3 cNE2 = uArt.eval(sampleCoord + float2( d2, -d2)).rgb;
    half3 cSW2 = uArt.eval(sampleCoord + float2(-d2,  d2)).rgb;
    half3 cSE2 = uArt.eval(sampleCoord + float2( d2,  d2)).rgb;

    half3 cN3  = uArt.eval(sampleCoord + float2( 0.0, -r3)).rgb;
    half3 cS3  = uArt.eval(sampleCoord + float2( 0.0,  r3)).rgb;
    half3 cW3  = uArt.eval(sampleCoord + float2(-r3,  0.0)).rgb;
    half3 cE3  = uArt.eval(sampleCoord + float2( r3,  0.0)).rgb;
    half3 cNW3 = uArt.eval(sampleCoord + float2(-d3, -d3)).rgb;
    half3 cNE3 = uArt.eval(sampleCoord + float2( d3, -d3)).rgb;
    half3 cSW3 = uArt.eval(sampleCoord + float2(-d3,  d3)).rgb;
    half3 cSE3 = uArt.eval(sampleCoord + float2( d3,  d3)).rgb;

    float blurWide = (
        l0 + lumOf(cN1) + lumOf(cS1) + lumOf(cW1) + lumOf(cE1) +
        lumOf(cNW2) + lumOf(cNE2) + lumOf(cSW2) + lumOf(cSE2) +
        lumOf(cN3) + lumOf(cS3) + lumOf(cW3) + lumOf(cE3) +
        lumOf(cNW3) + lumOf(cNE3) + lumOf(cSW3) + lumOf(cSE3)
    ) / 17.0;

    float dRaw = clamp(l0 / max(blurWide + 0.03, 0.03), 0.0, 1.25) * 0.96;
    float dodgeTone = clamp(dRaw * dRaw * (1.28 - 0.28 * dRaw), 0.0, 1.0);

    half3 gxFine = cE1 - cW1;
    half3 gyFine = cS1 - cN1;
    float edgeFine = max(
        length(float2(gxFine.r, gyFine.r)),
        max(length(float2(gxFine.g, gyFine.g)), length(float2(gxFine.b, gyFine.b)))
    );

    half3 gxBroad = (cNE2 + cSE2 - cNW2 - cSW2) * 0.7 + (cE3 - cW3) * 0.5;
    half3 gyBroad = (cSW2 + cSE2 - cNW2 - cNE2) * 0.7 + (cS3 - cN3) * 0.5;
    float edgeBroad = max(
        length(float2(gxBroad.r, gyBroad.r)),
        max(length(float2(gxBroad.g, gyBroad.g)), length(float2(gxBroad.b, gyBroad.b)))
    );

    float strokeWeight = clamp((edgeFine - 0.035) * 1.65 + (edgeBroad - 0.09) * 0.95, 0.0, 0.94);

    float shadowAmt = 1.0 - smoothstep(0.06, 0.54, l0);
    float deepShadow = 1.0 - smoothstep(0.02, 0.28, l0);
    float hatch1 = 0.5 + 0.5 * sin((fragCoord.x + fragCoord.y) * 0.88 + sin(fragCoord.x * 0.055) * 1.15);
    float hatch2 = 0.5 + 0.5 * sin((fragCoord.x - fragCoord.y) * 0.96 + cos(fragCoord.y * 0.055) * 1.15);

    float hatchStroke = shadowAmt * (1.0 - smoothstep(0.18, 0.68, hatch1)) * 0.28
                      + deepShadow * (1.0 - smoothstep(0.22, 0.72, hatch2)) * 0.25;

    float graphite = clamp(1.0 - dodgeTone * (1.0 - strokeWeight) + hatchStroke, 0.0, 0.95);
    float val = clamp(1.0 - graphite, 0.04, 0.98);
    float paperGrain = (sin(fragCoord.x * 1.37 + fragCoord.y * 0.91) * cos(fragCoord.x * 0.53 - fragCoord.y * 1.61)) * 0.020;
    half3 paperRgb = clamp(half3(0.958, 0.953, 0.934) + half3(half(paperGrain)), half3(0.0), half3(1.0));
    half3 leadRgb = half3(0.092, 0.102, 0.132);
    half4 pencilPx = half4(mix(leadRgb, paperRgb, half(val)) * center.a, center.a);

    // Stage 4: Directional-Radial Watercolor & Light Bloom -> Exact Vivid Music Image
    if (uMode > 2.5) {
        float p = clamp(uProgress, 0.0, 1.0);
        float originX = (uDir > 0.0) ? 0.20 : 0.80;
        float radDist = length(float2(u - originX, (v - 0.46) * 0.86));
        float skLum = clamp(dot(pencilPx.rgb, half3(0.299, 0.587, 0.114)), 0.0, 1.0);
        float micro = sin(u * 19.0 + cos(v * 17.0) * 1.5) * 0.026;

        // Pigment watercolor washes outward across midtones/shadows -> highlights
        float threshold = clamp(radDist * 0.55 + skLum * 0.24 + micro, 0.0, 0.86);
        float startP = threshold * (1.0 - p);
        float f = clamp(smoothstep(startP, startP + 0.28, p) * 0.74 + smoothstep(0.0, 1.0, p) * 0.26, 0.0, 1.0);

        float rim = sin(clamp(f, 0.0, 1.0) * 3.14159265);
        float bloomSheen = (rim * rim * rim) * 0.20 * (1.0 - smoothstep(0.84, 1.0, p));

        half4 mixed = mix(pencilPx, rawCenter, half(f));
        mixed.rgb = clamp(mixed.rgb + half3(1.0, 0.96, 0.90) * half(bloomSheen * rawCenter.a), half3(0.0), half3(rawCenter.a));
        return mixed;
    }

    half4 fromPx;
    half4 toPx;
    if (uMode < 0.5) {
        fromPx = lensCenter;
        toPx = pencilPx;
    } else if (uMode < 1.5) {
        fromPx = pencilPx;
        toPx = half4(0.0);
    } else {
        fromPx = half4(0.0);
        toPx = pencilPx;
    }

    half4 outPx = mix(fromPx, toPx, half(mWave));
    float alphaOut = outPx.a;

    // Dual-tint optical prism glow along the sculpted curved wave frontier
    float gCore = (zWave * zWave * zWave) * uGlow * smoothstep(0.03, 0.38, alphaOut);
    float gTrail = (zWave * zWave) * uGlow * 0.50 * smoothstep(0.03, 0.38, alphaOut);
    half3 prismGlow = half3(1.0, 0.98, 0.94) * half(gCore * alphaOut)
                    + half3(0.72, 0.90, 1.0) * half(gTrail * alphaOut * 0.45);
    outPx.rgb = clamp(outPx.rgb + prismGlow, half3(0.0), half3(alphaOut));
    return outPx;
}
"""

internal class TransitionSlotSnapshot(
    val trackKey: String,
    val artworkUri: String?,
    val title: String
)

/**
 * Single authoritative artwork-transition session shared across Circle dock, Pill dock,
 * and Full-Screen PlayerScreen so opening or closing the player mid-transition hands off at
 * the exact fractional frame (`0f..1f`) without restarting or double-animating.
 */
@Stable
class SketchTransitionSession {
    internal var hasInitialized by mutableStateOf(false)
    internal var incomingSlot by mutableStateOf(TransitionSlotSnapshot("", null, ""))
    internal var outgoingSlot by mutableStateOf<TransitionSlotSnapshot?>(null)
    internal var activeDirection by mutableIntStateOf(1)
    internal var lastHandledNonce by mutableLongStateOf(0L)
    internal var wasDrivingExternalMix by mutableStateOf(false)
    internal val wallProgressState = mutableFloatStateOf(1f)

    // Cross-surface live staging state (shared cleanly across Circle, Pill, and Fullscreen):
    var stagedTrackKey by mutableStateOf("")
        internal set
    var stagedArtworkUri by mutableStateOf<String?>(null)
        internal set
    var stagedTitle by mutableStateOf("")
        internal set
    internal var stagedDirection by mutableIntStateOf(1)
    internal var stagedNonce by mutableLongStateOf(0L)
    var stagedExternalMixActive by mutableStateOf(false)
        internal set
    internal var stagedExternalOutgoingKey by mutableStateOf<String?>(null)
    internal var stagedExternalOutgoingArt by mutableStateOf<String?>(null)
    internal var stagedExternalOutgoingTitle by mutableStateOf<String?>(null)
    internal var lastObservedTrackKey by mutableStateOf("")
    internal var lastObservedExternalNonce by mutableLongStateOf(0L)
    internal var crossfadeDispatchedKey by mutableStateOf<String?>(null)
    internal var mixBeatPulse by mutableFloatStateOf(0f)

    // Unified AutoMix / Crossfade settle latch across Binder IPC handoff:
    internal var isMixLatched by mutableStateOf(false)
    internal var latchedIncomingId by mutableStateOf<String?>(null)
    internal var latchedIncomingArt by mutableStateOf<String?>(null)
    internal var latchedIncomingTitle by mutableStateOf<String?>(null)
    internal var latchedOutgoingId by mutableStateOf<String?>(null)
    internal var latchedOutgoingArt by mutableStateOf<String?>(null)
    internal var latchedOutgoingTitle by mutableStateOf<String?>(null)
    internal var latchedIsAutomix by mutableStateOf(false)
    internal var lastSettledTrackKey by mutableStateOf("")
    internal var lastSettledBitmap by mutableStateOf<Bitmap?>(null)
    internal var shatterWaveNonce by mutableLongStateOf(1L)

    val isTransitionActive: Boolean
        get() = outgoingSlot != null

    val wallProgress: Float
        get() = wallProgressState.floatValue.coerceIn(0f, 1f)

    fun reset() {
        hasInitialized = false
        outgoingSlot = null
        incomingSlot = TransitionSlotSnapshot("", null, "")
        wallProgressState.floatValue = 1f
        stagedTrackKey = ""
        stagedArtworkUri = null
        stagedTitle = ""
        stagedExternalMixActive = false
        stagedExternalOutgoingKey = null
        lastObservedTrackKey = ""
        crossfadeDispatchedKey = null
        mixBeatPulse = 0f
        isMixLatched = false
        latchedIncomingId = null
        latchedOutgoingId = null
        lastSettledTrackKey = ""
        lastSettledBitmap = null
        shatterWaveNonce = 1L
    }
}

/**
 * Drives a shared [SketchTransitionSession] once at root level from authoritative [playbackState]
 * and [crossfadeLiveState], keeping Circle, Pill, and Fullscreen artwork locked 1:1.
 */
@Composable
fun DriveSketchTransitionSession(
    session: SketchTransitionSession,
    playbackState: PlaybackState,
    crossfadeLiveState: CrossfadeCoordinator.CrossfadeState,
    isSketchEnabled: Boolean = true,
    transitionStyle: TrackTransitionStyle = if (isSketchEnabled) TrackTransitionStyle.SKETCH else TrackTransitionStyle.CLASSIC,
) {
    val artworkVm: ArtworkViewModel = hiltViewModel()
    val currentMediaId = playbackState.nowPlaying.mediaId
    val baseTrackKey = currentMediaId ?: playbackState.nowPlaying.artworkUri ?: playbackState.nowPlaying.title ?: ""
    val baseArtworkUri = playbackState.nowPlaying.artworkUri
    val baseTitle = playbackState.nowPlaying.title ?: "Now Playing"

    // Latch AutoMix / Crossfade transitions across IPC handoff until MediaController catches up or resets
    LaunchedEffect(crossfadeLiveState.isCrossfading, crossfadeLiveState.incomingTrackId, crossfadeLiveState.outgoingTrackId, currentMediaId) {
        if (crossfadeLiveState.isCrossfading) {
            val outId = crossfadeLiveState.outgoingTrackId ?: currentMediaId
            val inId = crossfadeLiveState.incomingTrackId
            if (session.latchedOutgoingId != null && outId != null && outId != session.latchedOutgoingId) {
                session.isMixLatched = false
            }
            session.isMixLatched = true
            session.latchedIsAutomix = crossfadeLiveState.isAutomix
            if (!outId.isNullOrBlank()) {
                session.latchedOutgoingId = outId
                session.latchedOutgoingArt = crossfadeLiveState.outgoingArtworkUri ?: baseArtworkUri
                session.latchedOutgoingTitle = crossfadeLiveState.outgoingTitle ?: baseTitle
            }
            if (!inId.isNullOrBlank()) {
                session.latchedIncomingId = inId
                session.latchedIncomingArt = crossfadeLiveState.incomingArtworkUri
                session.latchedIncomingTitle = crossfadeLiveState.incomingTitle
            } else {
                if (crossfadeLiveState.incomingArtworkUri != null) session.latchedIncomingArt = crossfadeLiveState.incomingArtworkUri
                if (crossfadeLiveState.incomingTitle != null) session.latchedIncomingTitle = crossfadeLiveState.incomingTitle
            }
        } else if (session.isMixLatched) {
            val aborted = (crossfadeLiveState.incomingTrackId == null && !crossfadeLiveState.isCrossfading) ||
                (currentMediaId != null && currentMediaId != session.latchedIncomingId && currentMediaId != session.latchedOutgoingId)
            if (aborted) {
                session.isMixLatched = false
                session.latchedIncomingId = null
                session.latchedOutgoingId = null
            } else {
                var waitedMs = 0
                while (currentMediaId != session.latchedIncomingId && waitedMs < 1_200) {
                    if (currentMediaId != null && currentMediaId != session.latchedOutgoingId && currentMediaId != session.latchedIncomingId) {
                        break
                    }
                    delay(40L)
                    waitedMs += 40
                }
                session.isMixLatched = false
                session.latchedIncomingId = null
                session.latchedOutgoingId = null
            }
        }
    }

    val effMixActive = session.isMixLatched
    val effTrackKey = if (effMixActive) (session.latchedIncomingId ?: baseTrackKey) else baseTrackKey
    val effArt = if (effMixActive) (session.latchedIncomingArt ?: baseArtworkUri) else baseArtworkUri
    val effTitle = if (effMixActive) (session.latchedIncomingTitle ?: baseTitle) else baseTitle
    val effDir = if (effMixActive) 1 else playbackState.transitionDirection
    val effOutKey = if (effMixActive) session.latchedOutgoingId else null
    val effOutArt = if (effMixActive) session.latchedOutgoingArt else null
    val effOutTitle = if (effMixActive) session.latchedOutgoingTitle else null
    val effMixProgress = if (crossfadeLiveState.isCrossfading) {
        crossfadeLiveState.progress
    } else if (effMixActive) {
        1f
    } else {
        0f
    }

    LaunchedEffect(session.stagedExternalMixActive, session.latchedIsAutomix, playbackState.isPlaying, session.isTransitionActive) {
        if (!session.stagedExternalMixActive || !session.latchedIsAutomix || !playbackState.isPlaying || !session.isTransitionActive) {
            session.mixBeatPulse = 0f
            return@LaunchedEffect
        }
        val startNs = System.nanoTime()
        while (true) {
            withFrameNanos {
                val sec = (System.nanoTime() - startNs) / 1_000_000_000f
                session.mixBeatPulse = (0.5f + 0.5f * sin(sec * 2f * PI.toFloat() * 1.9f)).coerceIn(0f, 1f)
            }
        }
    }

    // Stage transitions with the same deduplication & settle protection used by Fullscreen Player
    LaunchedEffect(effTrackKey, playbackState.transitionNonce, effMixActive, effOutKey) {
        if (session.lastObservedTrackKey.isBlank() && !session.hasInitialized) {
            session.stagedTrackKey = effTrackKey
            session.stagedArtworkUri = effArt
            session.stagedTitle = effTitle
            session.stagedDirection = effDir
            session.lastObservedTrackKey = effTrackKey
            session.lastObservedExternalNonce = playbackState.transitionNonce
        }

        if (effMixActive) {
            val isAlreadySettledOnTarget = !session.stagedExternalMixActive &&
                session.stagedTrackKey == effTrackKey &&
                !session.isTransitionActive &&
                session.crossfadeDispatchedKey == null &&
                session.lastObservedTrackKey == effTrackKey &&
                effOutKey != null &&
                effOutKey != effTrackKey
            val isNewMixSession = !isAlreadySettledOnTarget && (
                !session.stagedExternalMixActive ||
                    session.stagedTrackKey != effTrackKey ||
                    session.stagedExternalOutgoingKey != effOutKey
                )
            if (isNewMixSession) {
                session.stagedExternalOutgoingKey = effOutKey
                session.stagedExternalOutgoingArt = effOutArt
                session.stagedExternalOutgoingTitle = effOutTitle
                session.stagedTrackKey = effTrackKey
                session.stagedArtworkUri = effArt
                session.stagedTitle = effTitle
                session.stagedDirection = effDir
                session.stagedExternalMixActive = true
                session.crossfadeDispatchedKey = effTrackKey
            } else {
                session.stagedArtworkUri = effArt
                session.stagedTitle = effTitle
                if (isAlreadySettledOnTarget) {
                    session.crossfadeDispatchedKey = effTrackKey
                }
            }
            session.lastObservedTrackKey = effTrackKey
            session.lastObservedExternalNonce = playbackState.transitionNonce
            return@LaunchedEffect
        }

        session.stagedExternalMixActive = false
        val externalNonceChanged = playbackState.transitionNonce != session.lastObservedExternalNonce
        val keyChanged = effTrackKey != session.lastObservedTrackKey
        if (!keyChanged && !externalNonceChanged) {
            session.stagedArtworkUri = effArt
            session.stagedTitle = effTitle
            return@LaunchedEffect
        }

        session.lastObservedTrackKey = effTrackKey
        session.lastObservedExternalNonce = playbackState.transitionNonce

        val isDuplicateCrossfadeSettle = !keyChanged && session.crossfadeDispatchedKey == effTrackKey
        if (isDuplicateCrossfadeSettle) {
            session.crossfadeDispatchedKey = null
            session.stagedArtworkUri = effArt
            session.stagedTitle = effTitle
            return@LaunchedEffect
        }

        session.crossfadeDispatchedKey = null
        session.stagedTrackKey = effTrackKey
        session.stagedArtworkUri = effArt
        session.stagedTitle = effTitle
        session.stagedDirection = effDir
        session.stagedNonce += 1L
    }

    LaunchedEffect(effArt) {
        if (effTrackKey == session.stagedTrackKey && session.stagedArtworkUri != effArt) {
            session.stagedArtworkUri = effArt
            session.stagedTitle = effTitle
        }
    }

    val drivenUri = session.stagedArtworkUri
    val drivenInBitmap = observeRepositoryBitmap(artworkVm, drivenUri, 1024)
    val latestInBitmapState = rememberUpdatedState(drivenInBitmap)

    DriveSketchSessionEffects(
        session = session,
        trackKey = session.stagedTrackKey.ifBlank { effTrackKey },
        artworkUri = drivenUri,
        contentDescription = session.stagedTitle.ifBlank { effTitle },
        transitionDirection = session.stagedDirection,
        transitionNonce = session.stagedNonce,
        transitionStyle = transitionStyle,
        externalMixActive = session.stagedExternalMixActive,
        externalMixProgress = effMixProgress,
        externalOutgoingTrackKey = session.stagedExternalOutgoingKey,
        externalOutgoingArtworkUri = session.stagedExternalOutgoingArt,
        externalOutgoingTitle = session.stagedExternalOutgoingTitle,
        latestInBitmapState = latestInBitmapState,
        hasCachedBitmap = { uri ->
            val k = ArtworkKey.parse(uri)
            k != null && artworkVm.repository.currentBitmap(k) != null
        },
    )
}

@Composable
private fun DriveSketchSessionEffects(
    session: SketchTransitionSession,
    trackKey: String,
    artworkUri: String?,
    contentDescription: String,
    transitionDirection: Int,
    transitionNonce: Long,
    transitionStyle: TrackTransitionStyle,
    externalMixActive: Boolean,
    externalMixProgress: Float,
    externalOutgoingTrackKey: String?,
    externalOutgoingArtworkUri: String?,
    externalOutgoingTitle: String?,
    latestInBitmapState: androidx.compose.runtime.State<Bitmap?>,
    hasCachedBitmap: (String?) -> Boolean = { false },
) {
    val latestExternalMixProgress by rememberUpdatedState(externalMixProgress)
    val isCustomAnimatedStyle = transitionStyle != TrackTransitionStyle.CLASSIC
    var prevObservedStyle by remember { mutableStateOf(transitionStyle) }

    LaunchedEffect(trackKey, transitionNonce, transitionStyle, externalMixActive, externalOutgoingTrackKey) {
        if (coroutineContext[androidx.compose.ui.MotionDurationScale]?.scaleFactor == 0f) {
            session.hasInitialized = true
            session.lastHandledNonce = transitionNonce
            session.wasDrivingExternalMix = false
            session.incomingSlot = TransitionSlotSnapshot(trackKey, artworkUri, contentDescription)
            session.outgoingSlot = null
            session.wallProgressState.floatValue = 1f
            return@LaunchedEffect
        }
        val styleChanged = prevObservedStyle != transitionStyle
        prevObservedStyle = transitionStyle
        if (styleChanged && session.hasInitialized && !externalMixActive) {
            session.outgoingSlot = null
            session.wallProgressState.floatValue = 1f
        }

        if (!session.hasInitialized) {
            session.hasInitialized = true
            session.lastHandledNonce = transitionNonce
            if (externalMixActive && isCustomAnimatedStyle) {
                session.wasDrivingExternalMix = true
                session.outgoingSlot = TransitionSlotSnapshot(
                    externalOutgoingTrackKey ?: trackKey,
                    externalOutgoingArtworkUri ?: artworkUri,
                    externalOutgoingTitle ?: contentDescription
                )
                session.incomingSlot = TransitionSlotSnapshot(trackKey, artworkUri, contentDescription)
                session.activeDirection = transitionDirection
                session.wallProgressState.floatValue = SketchTransitionTimeline.progressFractionFromMix(latestExternalMixProgress, transitionStyle)
                return@LaunchedEffect
            }
            session.incomingSlot = TransitionSlotSnapshot(trackKey, artworkUri, contentDescription)
            session.outgoingSlot = null
            session.wallProgressState.floatValue = 1f
            return@LaunchedEffect
        }

        if (!isCustomAnimatedStyle) {
            session.wasDrivingExternalMix = false
            session.lastHandledNonce = transitionNonce
            session.incomingSlot = TransitionSlotSnapshot(trackKey, artworkUri, contentDescription)
            session.outgoingSlot = null
            session.wallProgressState.floatValue = 1f
            return@LaunchedEffect
        }

        if (externalMixActive) {
            session.wasDrivingExternalMix = true
            session.lastHandledNonce = transitionNonce
            val outKey = externalOutgoingTrackKey ?: session.outgoingSlot?.trackKey ?: session.incomingSlot.trackKey
            val outUri = externalOutgoingArtworkUri ?: session.outgoingSlot?.artworkUri ?: session.incomingSlot.artworkUri
            val outTitle = externalOutgoingTitle ?: session.outgoingSlot?.title ?: session.incomingSlot.title
            val adoptingSamePair = !styleChanged &&
                session.outgoingSlot?.trackKey == outKey &&
                session.incomingSlot.trackKey == trackKey &&
                session.wallProgressState.floatValue in 0.001f..0.989f
            if (!adoptingSamePair) {
                session.outgoingSlot = TransitionSlotSnapshot(outKey, outUri, outTitle)
                session.incomingSlot = TransitionSlotSnapshot(trackKey, artworkUri, contentDescription)
                session.activeDirection = transitionDirection
            } else {
                session.incomingSlot = TransitionSlotSnapshot(trackKey, artworkUri, contentDescription)
            }
            return@LaunchedEffect
        }

        // Settling cleanly out of AutoMix / Crossfade when audio finishes or cancels cleanly:
        if (session.wasDrivingExternalMix) {
            session.wasDrivingExternalMix = false
            val jumpedToNewTrack = session.incomingSlot.trackKey != trackKey ||
                (transitionNonce != session.lastHandledNonce && transitionNonce > 0L)
            if (!jumpedToNewTrack) {
                session.lastHandledNonce = transitionNonce
                session.incomingSlot = TransitionSlotSnapshot(trackKey, artworkUri, contentDescription)
                val resumeFraction = session.wallProgressState.floatValue.coerceIn(0f, 1f)
                if (session.outgoingSlot != null && resumeFraction < 0.995f) {
                    val finishBaseMs = if (transitionStyle == TrackTransitionStyle.SHATTER) 950f else 1400f
                    val finishMs = ((1f - resumeFraction) * finishBaseMs).toInt().coerceIn(140, 900)
                    wallClockTween(session.wallProgressState, from = resumeFraction, to = 1f, durationMs = finishMs)
                }
                session.wallProgressState.floatValue = 1f
                session.outgoingSlot = null
                return@LaunchedEffect
            }
        }

        val prevIn = session.incomingSlot
        val trackChanged = prevIn.trackKey != trackKey ||
            (transitionNonce != session.lastHandledNonce && transitionNonce > 0L)
        session.lastHandledNonce = transitionNonce

        if (!trackChanged) {
            session.incomingSlot = TransitionSlotSnapshot(trackKey, artworkUri, contentDescription)
            // A repeated selection can cancel the coroutine that was driving this same cover.
            session.wallProgressState.floatValue = 1f
            session.outgoingSlot = null
            return@LaunchedEffect
        }

        if (transitionStyle == TrackTransitionStyle.SHATTER) {
            val curP = session.wallProgressState.floatValue.coerceIn(0f, 1f)
            val curOut = session.outgoingSlot
            val targetDir = if (transitionDirection < 0) -1 else 1
            val newIncoming = TransitionSlotSnapshot(trackKey, artworkUri, contentDescription)
            val isMidFlight = curOut != null && curP < ShatterWaveMath.SETTLE_PHASE_FRACTION
            fun recordSettledTrack(settledKey: String) {
                val settledBmp = latestInBitmapState.value?.takeUnless { it.isRecycled }
                if (settledBmp != null) {
                    session.lastSettledTrackKey = settledKey
                    session.lastSettledBitmap = settledBmp
                } else {
                    session.lastSettledTrackKey = ""
                    session.lastSettledBitmap = null
                }
            }

            if (isMidFlight) {
                if (curOut != null && trackKey == curOut.trackKey) {
                    // User skipped right back to the departing song: reverse smoothly without resetting mesh.
                    val reverseMs = (curP * 760f).toInt().coerceIn(160, 720)
                    wallClockTween(session.wallProgressState, from = curP, to = 0f, durationMs = reverseMs)
                    session.incomingSlot = TransitionSlotSnapshot(
                        curOut.trackKey,
                        artworkUri ?: curOut.artworkUri,
                        contentDescription.ifBlank { curOut.title }
                    )
                    recordSettledTrack(curOut.trackKey)
                    session.wallProgressState.floatValue = 1f
                    session.outgoingSlot = null
                    return@LaunchedEffect
                }

                // Early same-direction tap: keep outgoing shards shattering smoothly while updating incoming cover cleanly.
                if (curP < 0.30f && targetDir == session.activeDirection) {
                    if (latestInBitmapState.value == null && !artworkUri.isNullOrBlank()) {
                        withTimeoutOrNull(120L) { snapshotFlow { latestInBitmapState.value }.first { it != null } }
                    }
                    session.incomingSlot = newIncoming
                    val remainingMs = ((1f - curP) * ShatterWaveMath.RAPID_DURATION_MS)
                        .toInt()
                        .coerceIn(360, ShatterWaveMath.RAPID_DURATION_MS)
                    wallClockTween(session.wallProgressState, from = curP, to = 1f, durationMs = remainingMs)
                    recordSettledTrack(trackKey)
                    session.wallProgressState.floatValue = 1f
                    session.outgoingSlot = null
                    return@LaunchedEffect
                }

                // Mid/late or reversed-direction skip: finish landing current cover quickly, then launch a clean rapid shatter.
                val settleMs = ((1f - curP) * 320f).toInt().coerceIn(90, 200)
                wallClockTween(session.wallProgressState, from = curP, to = 1f, durationMs = settleMs)
                if (latestInBitmapState.value == null && !artworkUri.isNullOrBlank()) {
                    withTimeoutOrNull(120L) { snapshotFlow { latestInBitmapState.value }.first { it != null } }
                }
                val settledPrev = prevIn
                val prevReady = settledPrev.trackKey == session.lastSettledTrackKey || hasCachedBitmap(settledPrev.artworkUri)
                val rapidOut = when {
                    prevReady -> settledPrev
                    session.lastSettledTrackKey.isNotBlank() && session.lastSettledBitmap != null ->
                        TransitionSlotSnapshot(session.lastSettledTrackKey, null, "")
                    else -> curOut ?: settledPrev
                }
                session.shatterWaveNonce += 1L
                session.outgoingSlot = rapidOut
                session.incomingSlot = newIncoming
                session.activeDirection = targetDir
                session.wallProgressState.floatValue = 0f
                wallClockTween(session.wallProgressState, from = 0f, to = 1f, durationMs = ShatterWaveMath.RAPID_DURATION_MS)
                recordSettledTrack(trackKey)
                session.wallProgressState.floatValue = 1f
                session.outgoingSlot = null
                return@LaunchedEffect
            }

            if (latestInBitmapState.value == null && !artworkUri.isNullOrBlank()) {
                withTimeoutOrNull(140L) { snapshotFlow { latestInBitmapState.value }.first { it != null } }
            }

            session.shatterWaveNonce += 1L
            session.outgoingSlot = prevIn
            session.incomingSlot = newIncoming
            session.activeDirection = targetDir
            session.wallProgressState.floatValue = 0f
            wallClockTween(session.wallProgressState, from = 0f, to = 1f, durationMs = ShatterWaveMath.STANDALONE_DURATION_MS)
            recordSettledTrack(trackKey)
            session.wallProgressState.floatValue = 1f
            session.outgoingSlot = null
            return@LaunchedEffect
        }

        val currentP = session.wallProgressState.floatValue
        val curOut = session.outgoingSlot
        val targetDir = if (transitionDirection < 0) -1 else 1

        val isDoubleTapMidFlight = curOut != null && currentP < 0.99f
        val stage1Fraction = SketchTransitionTimeline.STAGE1_FRACTION
        val stage2Fraction = SketchTransitionTimeline.STAGE2_FRACTION

        if (isDoubleTapMidFlight) {
            val newIncoming = TransitionSlotSnapshot(trackKey, artworkUri, contentDescription)
            val canContinueStage1 = currentP < stage2Fraction &&
                curOut?.trackKey != trackKey &&
                session.activeDirection == targetDir
            session.activeDirection = targetDir
            if (canContinueStage1) {
                session.incomingSlot = newIncoming
                if (currentP < stage1Fraction) {
                    val stage1RemMs = (((stage1Fraction - currentP) / stage1Fraction) * 320f).toInt().coerceIn(110, 320)
                    wallClockTween(session.wallProgressState, from = currentP, to = stage1Fraction, durationMs = stage1RemMs)
                }
                val remStage2Ms = (((stage2Fraction - session.wallProgressState.floatValue) / (stage2Fraction - stage1Fraction)) * 280f)
                    .toInt().coerceIn(110, 280)
                wallClockTween(session.wallProgressState, from = session.wallProgressState.floatValue, to = stage2Fraction, durationMs = remStage2Ms)
            } else {
                session.wallProgressState.floatValue = 0f
                session.outgoingSlot = prevIn
                session.incomingSlot = newIncoming
                wallClockTween(session.wallProgressState, from = 0f, to = stage1Fraction, durationMs = 280)
                wallClockTween(session.wallProgressState, from = stage1Fraction, to = stage2Fraction, durationMs = 240)
            }
            if (latestInBitmapState.value == null && !artworkUri.isNullOrBlank()) {
                withTimeoutOrNull(800L) { snapshotFlow { latestInBitmapState.value }.first { it != null } }
            }
            val remMs = ((1f - stage2Fraction) * MASTER_DURATION_MS * 0.72f).toInt().coerceAtLeast(1050)
            wallClockTween(session.wallProgressState, from = stage2Fraction, to = 1f, durationMs = remMs)
        } else {
            session.wallProgressState.floatValue = 0f
            session.outgoingSlot = prevIn
            session.incomingSlot = TransitionSlotSnapshot(trackKey, artworkUri, contentDescription)
            session.activeDirection = targetDir

            wallClockTween(session.wallProgressState, from = 0f, to = stage2Fraction, durationMs = STAGE2_END_MS.toInt())

            if (latestInBitmapState.value == null && !artworkUri.isNullOrBlank()) {
                withTimeoutOrNull(800L) { snapshotFlow { latestInBitmapState.value }.first { it != null } }
            }

            val partBMs = (MASTER_DURATION_MS - STAGE2_END_MS).toInt()
            wallClockTween(session.wallProgressState, from = stage2Fraction, to = 1f, durationMs = partBMs)
        }

        session.wallProgressState.floatValue = 1f
        session.outgoingSlot = null
    }

    LaunchedEffect(externalMixActive, transitionStyle) {
        if (!externalMixActive || !isCustomAnimatedStyle ||
            coroutineContext[androidx.compose.ui.MotionDurationScale]?.scaleFactor == 0f
        ) return@LaunchedEffect
        val isSamePairInFlight = session.outgoingSlot != null &&
            session.incomingSlot.trackKey == trackKey &&
            session.wallProgressState.floatValue in 0.001f..0.989f
        session.wallProgressState.floatValue = SketchTransitionTimeline.resolveAdoptedMixFraction(
            currentWallFraction = session.wallProgressState.floatValue,
            incomingMixFraction = latestExternalMixProgress,
            isSameTrackTransitionInFlight = isSamePairInFlight,
            transitionStyle = transitionStyle,
        )
        var prevNs = System.nanoTime()
        while (true) {
            withFrameNanos {
                val nowNs = System.nanoTime()
                val dtSec = ((nowNs - prevNs).coerceIn(0L, 100_000_000L)) / 1_000_000_000f
                prevNs = nowNs
                val cur = session.wallProgressState.floatValue
                val target = SketchTransitionTimeline.resolveAdoptedMixFraction(
                    currentWallFraction = cur,
                    incomingMixFraction = latestExternalMixProgress,
                    isSameTrackTransitionInFlight = isSamePairInFlight,
                    transitionStyle = transitionStyle,
                )
                val diff = target - cur
                session.wallProgressState.floatValue = if (kotlin.math.abs(diff) < 0.0008f) {
                    target
                } else {
                    val step = diff * (1f - kotlin.math.exp(-18f * dtSec)).coerceIn(0f, 1f)
                    val maxStep = dtSec * (1f / 0.85f)
                    cur + step.coerceIn(-maxStep, maxStep)
                }
            }
        }
    }

    LaunchedEffect(artworkUri) {
        if (session.incomingSlot.trackKey == trackKey && session.incomingSlot.artworkUri != artworkUri) {
            session.incomingSlot = TransitionSlotSnapshot(trackKey, artworkUri, contentDescription)
        }
    }
}

/**
 * Bidirectional 4-Stage Curved Lens-Wave Graphite Pencil Transition (2900ms) with zero settle flicker:
 * 1. Stage 1 (0-680ms): Curved refracting brush wave converts Outgoing Color -> Graphite Pencil
 *    (Left->Right on Next, Right->Left on Previous) with subtle parallax depth recess.
 * 2. Stage 2 (680-1220ms): Wave reverses off (-dir) onto PlayerScreen's live gradient background.
 * 3. Stage 3 (1220-1980ms): Wave draws New Track's full-res Graphite Pencil Sketch onto live
 *    gradient background (+dir), resting briefly (1980-2160ms).
 * 4. Stage 4 (2160-2900ms): Directional-radial watercolor bloom infuses vivid color seamlessly
 *    from the pencil sketch into the settled image.
 */
@Composable
fun SketchArtworkTransition(
    trackKey: String,
    artworkUri: String?,
    contentDescription: String,
    transitionDirection: Int,
    transitionNonce: Long,
    shape: Shape,
    modifier: Modifier = Modifier,
    isSketchEnabled: Boolean = true,
    transitionStyle: TrackTransitionStyle = if (isSketchEnabled) TrackTransitionStyle.SKETCH else TrackTransitionStyle.CLASSIC,
    clipOverflowDuringTransition: Boolean = true,
    cornerRadiusDp: Dp = 0.dp,
    shatterBottomFadeAlpha: Float = 0f,
    shatterBottomFadeAlphaProvider: () -> Float = { shatterBottomFadeAlpha },
    fullResolution: Boolean = false,
    targetPx: Int = 1024,
    externalMixActive: Boolean = false,
    externalMixProgress: Float = 0f,
    externalOutgoingTrackKey: String? = null,
    externalOutgoingArtworkUri: String? = null,
    externalOutgoingTitle: String? = null,
    outgoingOverrideBitmap: Bitmap? = null,
    mixBeatPulse: Float = 0f,
    externalSession: SketchTransitionSession? = null,
    onTransitionActiveChanged: (Boolean) -> Unit = {},
    fallbackContent: @Composable BoxScope.() -> Unit,
    overlayContent: @Composable BoxScope.() -> Unit = {}
) {
    val isCustomAnimatedStyle = transitionStyle != TrackTransitionStyle.CLASSIC
    val isSketchOnly = transitionStyle == TrackTransitionStyle.SKETCH
    val artworkVm: ArtworkViewModel = hiltViewModel()
    val session = externalSession ?: remember { SketchTransitionSession() }

    val latestExternalMixActive by rememberUpdatedState(
        if (externalSession != null) session.stagedExternalMixActive else externalMixActive
    )
    val latestMixBeatPulse by rememberUpdatedState(
        if (externalSession != null) session.mixBeatPulse else mixBeatPulse
    )
    val latestOutgoingOverride by rememberUpdatedState(outgoingOverrideBitmap)

    val fallbackSolidBmp = remember {
        Bitmap.createBitmap(intArrayOf(0xFF1E2028.toInt()), 1, 1, Bitmap.Config.ARGB_8888)
    }

    val agslUnifiedShader = remember<Shader?>(isSketchOnly) {
        if (isSketchOnly && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            SketchTransitionApi33.createShader(CINEMATIC_PENCIL_WAVE_AGSL)
        } else null
    }
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val shatterBuffers = remember(transitionStyle == TrackTransitionStyle.SHATTER) {
        if (transitionStyle == TrackTransitionStyle.SHATTER) {
            ShatterMeshBuffers(appContext.getSystemService(android.app.ActivityManager::class.java)?.isLowRamDevice == true)
        } else null
    }
    val shaderPaint = remember {
        AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG or AndroidPaint.FILTER_BITMAP_FLAG)
    }
    val fallbackMaskPaint = remember {
        AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        }
    }
    val matrixA = remember { Matrix() }
    val matrixB = remember { Matrix() }

    val inBitmap = observeRepositoryBitmap(artworkVm, session.incomingSlot.artworkUri, targetPx)
    val repoOutBitmap = observeRepositoryBitmap(artworkVm, session.outgoingSlot?.artworkUri, targetPx)
    val cachedOutFallback = if (session.lastSettledTrackKey == session.outgoingSlot?.trackKey) {
        session.lastSettledBitmap?.takeUnless { it.isRecycled }
    } else null
    val outBitmap = latestOutgoingOverride?.takeUnless { it.isRecycled } ?: repoOutBitmap ?: cachedOutFallback
    val latestInBitmapState = rememberUpdatedState(inBitmap)

    var lastShatterInTrackKey by remember { mutableStateOf("") }
    var lastShatterInUri by remember { mutableStateOf<String?>(null) }
    var lastShatterInBitmap by remember { mutableStateOf<Bitmap?>(null) }
    val effectiveInBitmap = if (transitionStyle == TrackTransitionStyle.SHATTER) {
        val sameTrackCached = if (lastShatterInTrackKey == session.incomingSlot.trackKey &&
            lastShatterInUri == session.incomingSlot.artworkUri
        ) {
            lastShatterInBitmap?.takeUnless { it.isRecycled }
        } else null
        inBitmap?.takeUnless { it.isRecycled } ?: sameTrackCached
    } else {
        inBitmap
    }

    LaunchedEffect(inBitmap, session.incomingSlot.trackKey, session.incomingSlot.artworkUri, session.isTransitionActive) {
        val valid = inBitmap?.takeUnless { it.isRecycled }
        if (transitionStyle == TrackTransitionStyle.SHATTER &&
            (lastShatterInTrackKey != session.incomingSlot.trackKey || lastShatterInUri != session.incomingSlot.artworkUri)
        ) {
            lastShatterInTrackKey = session.incomingSlot.trackKey
            lastShatterInUri = session.incomingSlot.artworkUri
            lastShatterInBitmap = valid
        } else if (valid != null && transitionStyle == TrackTransitionStyle.SHATTER) {
            lastShatterInBitmap = valid
        }
        if (valid != null && !session.isTransitionActive) {
            session.lastSettledTrackKey = session.incomingSlot.trackKey
            session.lastSettledBitmap = valid
        }
    }

    val needsCpuSketch = isSketchOnly && agslUnifiedShader == null
    var incomingSketchBmp by remember(session.incomingSlot.artworkUri, needsCpuSketch) {
        mutableStateOf(
            if (needsCpuSketch) session.incomingSlot.artworkUri?.let { ArtworkContourExtractor.getCachedInkSketch(it) } else null
        )
    }
    var outgoingSketchBmp by remember(session.outgoingSlot?.artworkUri, outBitmap, needsCpuSketch) {
        mutableStateOf(
            if (needsCpuSketch) {
                (session.outgoingSlot?.artworkUri ?: session.outgoingSlot?.trackKey)?.let { ArtworkContourExtractor.getCachedInkSketch(it) }
            } else null
        )
    }

    LaunchedEffect(session.incomingSlot.artworkUri, inBitmap, needsCpuSketch) {
        val uri = session.incomingSlot.artworkUri
        if (needsCpuSketch && !uri.isNullOrBlank() && inBitmap != null) {
            launch { incomingSketchBmp = ArtworkContourExtractor.extractInkSketchOrCached(uri, inBitmap) }
        } else {
            incomingSketchBmp = null
        }
    }

    LaunchedEffect(session.outgoingSlot?.artworkUri, session.outgoingSlot?.trackKey, outBitmap, needsCpuSketch) {
        val cacheKey = session.outgoingSlot?.artworkUri?.takeIf { it.isNotBlank() } ?: session.outgoingSlot?.trackKey
        if (needsCpuSketch && !cacheKey.isNullOrBlank() && outBitmap != null) {
            outgoingSketchBmp = ArtworkContourExtractor.extractInkSketchOrCached(cacheKey, outBitmap)
        } else {
            outgoingSketchBmp = null
        }
    }

    val isCurrentlyAnimating = isCustomAnimatedStyle && session.isTransitionActive
    LaunchedEffect(isCurrentlyAnimating) {
        onTransitionActiveChanged(isCurrentlyAnimating)
    }

    // When standalone (externalSession == null), drive the state machine locally
    if (externalSession == null) {
        DriveSketchSessionEffects(
            session = session,
            trackKey = trackKey,
            artworkUri = artworkUri,
            contentDescription = contentDescription,
            transitionDirection = transitionDirection,
            transitionNonce = transitionNonce,
            transitionStyle = transitionStyle,
            externalMixActive = externalMixActive,
            externalMixProgress = externalMixProgress,
            externalOutgoingTrackKey = externalOutgoingTrackKey,
            externalOutgoingArtworkUri = externalOutgoingArtworkUri,
            externalOutgoingTitle = externalOutgoingTitle,
            latestInBitmapState = latestInBitmapState,
            hasCachedBitmap = { uri ->
                val k = ArtworkKey.parse(uri)
                k != null && artworkVm.repository.currentBitmap(k) != null
            },
        )
    }

    val outColorShader = remember(outBitmap) {
        BitmapShader(outBitmap ?: fallbackSolidBmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    }
    val inColorShader = remember(effectiveInBitmap) {
        BitmapShader(effectiveInBitmap ?: fallbackSolidBmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    }
    val outSketchShader = remember(outgoingSketchBmp, outBitmap) {
        val b = outgoingSketchBmp ?: outBitmap ?: fallbackSolidBmp
        BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    }
    val inSketchShader = remember(incomingSketchBmp, inBitmap) {
        val b = incomingSketchBmp ?: inBitmap ?: fallbackSolidBmp
        BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    }

    // Track if settled OR suppressed locally (e.g. Spotify Canvas card) so shared session state stays untouched
    val isTransitionActive = isCustomAnimatedStyle && session.isTransitionActive
    val displayedUri = if (isCustomAnimatedStyle && externalSession != null) {
        session.incomingSlot.artworkUri ?: artworkUri
    } else if (!isCustomAnimatedStyle) {
        artworkUri ?: session.incomingSlot.artworkUri
    } else {
        session.incomingSlot.artworkUri
    }
    val displayedTitle = if (isCustomAnimatedStyle) session.incomingSlot.title.ifBlank { contentDescription } else contentDescription

    val isShatterOverflowCapable = transitionStyle == TrackTransitionStyle.SHATTER && isTransitionActive && !clipOverflowDuringTransition
    val cornerRadiusPx = with(LocalDensity.current) { cornerRadiusDp.toPx() }
    val containerShape = shape

    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {
                val curP = session.wallProgressState.floatValue.coerceIn(0f, 1f)
                val overflowNow = isShatterOverflowCapable && curP < ShatterWaveMath.SETTLE_PHASE_FRACTION
                clip = !overflowNow
                this.shape = containerShape
            },
        contentAlignment = Alignment.Center
    ) {
        if (!isCustomAnimatedStyle) {
            val classicDir = if (transitionDirection < 0) -1 else 1
            AnimatedContent(
                targetState = Triple(trackKey, transitionNonce, classicDir),
                transitionSpec = {
                    val dir = targetState.third
                    val slideOffset: (Int) -> Int = { fullWidth -> (fullWidth * 0.26f).toInt() * dir }
                    (slideInHorizontally(tween(280, easing = FastOutSlowInEasing), initialOffsetX = slideOffset) +
                        fadeIn(tween(260, easing = FastOutSlowInEasing)) +
                        scaleIn(tween(280, easing = FastOutSlowInEasing), initialScale = 0.95f))
                        .togetherWith(
                            slideOutHorizontally(tween(260, easing = FastOutSlowInEasing), targetOffsetX = { w -> -slideOffset(w) }) +
                                fadeOut(tween(220, easing = FastOutSlowInEasing)) +
                                scaleOut(tween(260, easing = FastOutSlowInEasing), targetScale = 0.95f)
                        )
                },
                contentKey = { Pair(it.first, it.second) },
                modifier = Modifier.fillMaxSize(),
                label = "classicArtworkTransition"
            ) { (slotKey, slotNonce, _) ->
                var slotUri by remember(slotKey, slotNonce) { mutableStateOf(displayedUri) }
                var slotTitle by remember(slotKey, slotNonce) { mutableStateOf(displayedTitle) }
                if (slotKey == trackKey && slotNonce == transitionNonce) {
                    slotUri = displayedUri
                    slotTitle = displayedTitle
                }
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (!slotUri.isNullOrEmpty()) {
                        ProgressiveArtworkCard(
                            artworkUri = slotUri,
                            contentDescription = slotTitle,
                            contentScale = ContentScale.Crop,
                            shape = shape,
                            targetPx = targetPx,
                            fullResolution = fullResolution && slotKey == trackKey && slotNonce == transitionNonce,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        fallbackContent()
                    }
                }
            }
            overlayContent()
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(shape)
                    .graphicsLayer {
                        val effectiveP = session.wallProgressState.floatValue.coerceIn(0f, 1f)
                        val revealThreshold = if (transitionStyle == TrackTransitionStyle.SHATTER) {
                            ShatterWaveMath.SETTLE_PHASE_FRACTION
                        } else 0.97f
                        alpha = if (!isTransitionActive || effectiveP >= revealThreshold) 1f else 0f
                    },
                contentAlignment = Alignment.Center
            ) {
                if (!displayedUri.isNullOrEmpty()) {
                    ProgressiveArtworkCard(
                        artworkUri = displayedUri,
                        contentDescription = displayedTitle,
                        contentScale = ContentScale.Crop,
                        shape = shape,
                        targetPx = targetPx,
                        fullResolution = fullResolution,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    fallbackContent()
                }
                overlayContent()
            }
        }

        if (isTransitionActive) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        if (transitionStyle == TrackTransitionStyle.SHATTER) {
                            val curP = session.wallProgressState.floatValue.coerceIn(0f, 1f)
                            alpha = if (curP >= ShatterWaveMath.SETTLE_PHASE_FRACTION) {
                                (1f - (curP - ShatterWaveMath.SETTLE_PHASE_FRACTION) / (1f - ShatterWaveMath.SETTLE_PHASE_FRACTION)).coerceIn(0f, 1f)
                            } else 1f
                        }
                    }
            ) {
                val w = size.width
                val h = size.height
                if (w <= 1f || h <= 1f) return@Canvas

                val curP = session.wallProgressState.floatValue.coerceIn(0f, 1f)
                val ms = curP * MASTER_DURATION_MS
                val glowBoost = if (latestExternalMixActive) {
                    (latestMixBeatPulse.coerceIn(0f, 1f) * 0.09f)
                } else 0f

                val dirSign = if (session.activeDirection < 0) -1f else 1f
                val outColB = outBitmap ?: fallbackSolidBmp
                val inColB = effectiveInBitmap ?: fallbackSolidBmp

                if (transitionStyle == TrackTransitionStyle.SHATTER && shatterBuffers != null) {
                    drawShatterWaveTransition(
                        w = w,
                        h = h,
                        progress = curP,
                        direction = session.activeDirection,
                        outColB = outColB,
                        inColB = inColB,
                        outColorShader = outColorShader,
                        inColorShader = inColorShader,
                        matrixA = matrixA,
                        matrixB = matrixB,
                        paint = shaderPaint,
                        buffers = shatterBuffers,
                        cornerRadiusPx = cornerRadiusPx,
                        overflowPadPx = if (clipOverflowDuringTransition) 0f else max(w, h) * 0.45f,
                        bottomFadeAlpha = if (clipOverflowDuringTransition || curP >= ShatterWaveMath.SETTLE_PHASE_FRACTION) 0f else shatterBottomFadeAlphaProvider(),
                        waveNonce = session.shatterWaveNonce,
                    )
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && agslUnifiedShader != null) {
                    SketchTransitionApi33.drawAgslCinematicWave(
                        native = drawContext.canvas.nativeCanvas,
                        w = w,
                        h = h,
                        ms = ms,
                        dirSign = dirSign,
                        glowBoost = glowBoost,
                        outColB = outColB,
                        inColB = inColB,
                        outColorShader = outColorShader,
                        inColorShader = inColorShader,
                        matrixA = matrixA,
                        shader = agslUnifiedShader,
                        paint = shaderPaint
                    )
                } else {
                    val outSkB = outgoingSketchBmp ?: outColB
                    val inSkB = incomingSketchBmp ?: inColB
                    drawCompat4Stage(
                        w = w,
                        h = h,
                        ms = ms,
                        dirSign = dirSign,
                        outColB = outColB,
                        outSkB = outSkB,
                        inColB = inColB,
                        inSkB = inSkB,
                        outColorShader = outColorShader,
                        outSketchShader = outSketchShader,
                        inColorShader = inColorShader,
                        inSketchShader = inSketchShader,
                        matrixA = matrixA,
                        matrixB = matrixB,
                        paint = shaderPaint,
                        maskPaint = fallbackMaskPaint
                    )
                }
            }
        }
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private object SketchTransitionApi33 {
    @Volatile
    private var cachedShader: Shader? = null

    fun createShader(agsl: String): Shader? =
        cachedShader ?: runCatching<Shader> { android.graphics.RuntimeShader(agsl) }
            .getOrNull()
            ?.also { cachedShader = it }

    fun drawAgslCinematicWave(
        native: android.graphics.Canvas,
        w: Float,
        h: Float,
        ms: Float,
        dirSign: Float,
        glowBoost: Float = 0f,
        outColB: Bitmap,
        inColB: Bitmap,
        outColorShader: BitmapShader,
        inColorShader: BitmapShader,
        matrixA: Matrix,
        shader: Shader,
        paint: AndroidPaint
    ) {
        val rt = shader as? android.graphics.RuntimeShader ?: return
        when {
            // Stage 1: Gentle breathing zoom (>=1.0 avoids border clamp smear) + sculpted wave -> Pencil
            ms < STAGE1_END_MS -> {
                val p = SweepEase.transform(phase(ms, 0f, STAGE1_END_MS))
                val outScale = 1.0f + 0.032f * p
                updateCropShaderMatrix(matrixA, outColB.width, outColB.height, w, h, outScale, -dirSign * w * 0.012f * p)
                outColorShader.setLocalMatrix(matrixA)
                rt.setInputShader("uArt", outColorShader)
                rt.setFloatUniform("uSize", w, h)
                rt.setFloatUniform("uProgress", p)
                rt.setFloatUniform("uMode", 0f)
                rt.setFloatUniform("uDir", dirSign)
                rt.setFloatUniform("uBand", 0.22f)
                rt.setFloatUniform("uGlow", 0.26f + glowBoost)
            }

            // Stage 2: Sculpted reverse wave dissolves Outgoing Pencil Sketch cleanly off onto Live Gradient
            ms < STAGE2_END_MS -> {
                val p = SweepEase.transform(phase(ms, STAGE1_END_MS, STAGE2_END_MS))
                updateCropShaderMatrix(matrixA, outColB.width, outColB.height, w, h, 1.032f, -dirSign * w * 0.012f)
                outColorShader.setLocalMatrix(matrixA)
                rt.setInputShader("uArt", outColorShader)
                rt.setFloatUniform("uSize", w, h)
                rt.setFloatUniform("uProgress", p)
                rt.setFloatUniform("uMode", 1f)
                rt.setFloatUniform("uDir", -dirSign)
                rt.setFloatUniform("uBand", 0.22f)
                rt.setFloatUniform("uGlow", 0.22f + glowBoost)
            }

            // Stage 3: Sculpted incoming wave sketches New Track -> Graphite Pencil (+ brief sketch hold)
            ms < STAGE4_HOLD_END_MS -> {
                val p = SweepEase.transform(phase(ms, STAGE2_END_MS, STAGE3_END_MS))
                val inScale = 1.030f - 0.020f * p
                updateCropShaderMatrix(matrixA, inColB.width, inColB.height, w, h, inScale, dirSign * w * 0.010f * (1f - p))
                inColorShader.setLocalMatrix(matrixA)
                rt.setInputShader("uArt", inColorShader)
                rt.setFloatUniform("uSize", w, h)
                rt.setFloatUniform("uProgress", p)
                rt.setFloatUniform("uMode", 2f)
                rt.setFloatUniform("uDir", dirSign)
                rt.setFloatUniform("uBand", 0.22f)
                rt.setFloatUniform("uGlow", 0.28f + glowBoost)
            }

            // Stage 4: Directional-radial watercolor color bloom + gentle settle to exact scale 1.00 before handoff
            else -> {
                val p = FastOutSlowInEasing.transform(phase(ms, STAGE4_HOLD_END_MS, MASTER_DURATION_MS.toFloat()))
                val settleP = phase(ms, STAGE4_HOLD_END_MS, MASTER_DURATION_MS - 90f)
                val inScale = 1.010f - 0.010f * FastOutSlowInEasing.transform(settleP)
                updateCropShaderMatrix(matrixA, inColB.width, inColB.height, w, h, inScale, 0f)
                inColorShader.setLocalMatrix(matrixA)
                rt.setInputShader("uArt", inColorShader)
                rt.setFloatUniform("uSize", w, h)
                rt.setFloatUniform("uProgress", p)
                rt.setFloatUniform("uMode", 3f)
                rt.setFloatUniform("uDir", dirSign)
                rt.setFloatUniform("uBand", 0.20f)
                rt.setFloatUniform("uGlow", 0f)
            }
        }

        paint.shader = shader
        native.drawRect(0f, 0f, w, h, paint)
        paint.shader = null
    }
}

private fun DrawScope.drawCompat4Stage(
    w: Float,
    h: Float,
    ms: Float,
    dirSign: Float,
    outColB: Bitmap,
    outSkB: Bitmap,
    inColB: Bitmap,
    inSkB: Bitmap,
    outColorShader: BitmapShader,
    outSketchShader: BitmapShader,
    inColorShader: BitmapShader,
    inSketchShader: BitmapShader,
    matrixA: Matrix,
    matrixB: Matrix,
    paint: AndroidPaint,
    maskPaint: AndroidPaint
) {
    val native = drawContext.canvas.nativeCanvas
    when {
        ms < STAGE1_END_MS -> {
            val p = SweepEase.transform(phase(ms, 0f, STAGE1_END_MS))
            updateCropShaderMatrix(matrixA, outColB.width, outColB.height, w, h, 1f, 0f)
            outColorShader.setLocalMatrix(matrixA)
            paint.shader = outColorShader
            native.drawRect(0f, 0f, w, h, paint)

            drawMaskedWipeBitmap(w, h, p, dirSign, outSkB, outSketchShader, matrixB, paint, maskPaint)
        }
        ms < STAGE2_END_MS -> {
            val p = SweepEase.transform(phase(ms, STAGE1_END_MS, STAGE2_END_MS))
            drawMaskedWipeBitmap(w, h, 1f - p, dirSign, outSkB, outSketchShader, matrixA, paint, maskPaint)
        }
        ms < STAGE4_HOLD_END_MS -> {
            val p = SweepEase.transform(phase(ms, STAGE2_END_MS, STAGE3_END_MS))
            drawMaskedWipeBitmap(w, h, p, dirSign, inSkB, inSketchShader, matrixA, paint, maskPaint)
        }
        else -> {
            val p = FastOutSlowInEasing.transform(phase(ms, STAGE4_HOLD_END_MS, MASTER_DURATION_MS.toFloat()))
            updateCropShaderMatrix(matrixA, inSkB.width, inSkB.height, w, h, 1f, 0f)
            inSketchShader.setLocalMatrix(matrixA)
            paint.shader = inSketchShader
            paint.alpha = 255
            native.drawRect(0f, 0f, w, h, paint)

            updateCropShaderMatrix(matrixB, inColB.width, inColB.height, w, h, 1f, 0f)
            inColorShader.setLocalMatrix(matrixB)
            paint.shader = inColorShader
            paint.alpha = (p * 255f).toInt().coerceIn(0, 255)
            native.drawRect(0f, 0f, w, h, paint)
            paint.alpha = 255
        }
    }
    paint.shader = null
}

private fun DrawScope.drawMaskedWipeBitmap(
    w: Float,
    h: Float,
    visibleFraction: Float,
    dirSign: Float,
    bmp: Bitmap,
    shader: BitmapShader,
    matrix: Matrix,
    paint: AndroidPaint,
    maskPaint: AndroidPaint
) {
    if (visibleFraction <= 0.005f) return
    val native = drawContext.canvas.nativeCanvas
    val save = native.saveLayer(0f, 0f, w, h, null)
    updateCropShaderMatrix(matrix, bmp.width, bmp.height, w, h, 1f, 0f)
    shader.setLocalMatrix(matrix)
    paint.shader = shader
    paint.alpha = 255
    native.drawRect(0f, 0f, w, h, paint)

    val feather = w * 0.14f
    val xStart = if (dirSign > 0f) (-feather + (w + feather) * visibleFraction) else (w + feather - (w + feather) * visibleFraction)
    val xEnd = if (dirSign > 0f) (xStart + feather) else (xStart - feather)
    maskPaint.shader = LinearGradient(
        xStart, 0f, xEnd, 0f,
        intArrayOf(0xFFFFFFFF.toInt(), 0x00FFFFFF),
        floatArrayOf(0f, 1f),
        Shader.TileMode.CLAMP
    )
    native.drawRect(0f, 0f, w, h, maskPaint)
    native.restoreToCount(save)
    maskPaint.shader = null
}

private fun updateCropShaderMatrix(
    matrix: Matrix,
    bmpW: Int,
    bmpH: Int,
    viewW: Float,
    viewH: Float,
    extraScale: Float,
    translateX: Float
) {
    val safeW = bmpW.coerceAtLeast(1).toFloat()
    val safeH = bmpH.coerceAtLeast(1).toFloat()
    val scale = max(viewW / safeW, viewH / safeH) * extraScale
    val drawW = safeW * scale
    val drawH = safeH * scale
    matrix.reset()
    matrix.setScale(scale, scale)
    matrix.postTranslate((viewW - drawW) * 0.5f + translateX, (viewH - drawH) * 0.5f)
}

@Composable
private fun observeRepositoryBitmap(
    artworkVm: ArtworkViewModel,
    artworkUri: String?,
    targetPx: Int
): Bitmap? {
    if (artworkUri.isNullOrBlank()) return null
    val key = remember(artworkUri) { ArtworkKey.parse(artworkUri) } ?: return null
    // Key collection by ArtworkKey so track switches never leak the previous song's State value on frame 1.
    return androidx.compose.runtime.key(key) {
        val syncCached = remember(key) { artworkVm.repository.currentBitmap(key) }
        val state by artworkVm.repository.stateOf(key).collectAsStateWithLifecycle()
        LaunchedEffect(key, targetPx) {
            artworkVm.repository.request(key, targetPx = targetPx)
        }
        (when (val s = state) {
            is ArtworkState.Available -> s.bitmap
            is ArtworkState.Enhancing -> s.base
            is ArtworkState.HighResolutionReady -> s.bitmap
            is ArtworkState.Failed -> s.retained
            ArtworkState.Unavailable -> syncCached
        })?.takeUnless { it.isRecycled }
    }
}

private fun phase(ms: Float, startMs: Float, endMs: Float): Float {
    val span = (endMs - startMs).coerceAtLeast(1f)
    return ((ms - startMs) / span).coerceIn(0f, 1f)
}

/**
 * Advances transition progress strictly via monotonic wall-clock vsync ticks (`withFrameNanos`)
 * so Android system `ANIMATOR_DURATION_SCALE` (0.5x / 0x) never shortens or skips any stage.
 */
private suspend fun wallClockTween(
    progressState: androidx.compose.runtime.MutableFloatState,
    from: Float,
    to: Float,
    durationMs: Int
) {
    if (durationMs <= 16) {
        progressState.floatValue = to
        return
    }
    val startNs = System.nanoTime()
    val spanNs = durationMs.toLong() * 1_000_000L
    while (true) {
        val finished = withFrameNanos {
            val elapsedNs = (System.nanoTime() - startNs).coerceAtLeast(0L)
            val fraction = (elapsedNs.toDouble() / spanNs.toDouble()).toFloat().coerceIn(0f, 1f)
            progressState.floatValue = from + (to - from) * fraction
            fraction >= 1f
        }
        if (finished) break
    }
    progressState.floatValue = to
}
