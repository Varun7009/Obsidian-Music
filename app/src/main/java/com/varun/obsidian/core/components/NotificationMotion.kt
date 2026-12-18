package com.varun.obsidian.core.components

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

// Time in ms paired with displacement.
private val widthIn = floatArrayOf(
    0f, 0f, 25f, 0f, 42f, 0.252f, 58f, 0.403f, 75f, 0.54f, 92f, 0.657f,
    125f, 0.825f, 158f, 0.925f, 192f, 0.975f, 225f, 1f, 275f, 1.029f, 350f, 1.012f,
    500f, 1f
)
private val heightIn = floatArrayOf(
    0f, 0f, 25f, -0.1f, 42f, 0.64f, 58f, 0.83f, 108f, 1.04f, 142f, 1.04f,
    225f, 0.98f, 300f, 0.97f, 500f, 1f
)
private val horizontal = floatArrayOf(
    0f, 0f, 25f, 0.22f, 42f, 0.265f, 58f, 0.205f, 108f, 0.06f, 192f, -0.015f,
    275f, -0.114f, 500f, -0.106f
)
private val vertical = floatArrayOf(
    0f, 0f, 25f, 0.15f, 58f, 0.212f, 125f, 0.31f, 192f, 0.167f, 275f, 0.038f,
    350f, -0.015f, 500f, 0f
)
private val widthOut = floatArrayOf(
    0f, 1f, 25f, 0.97f, 75f, 0.75f, 125f, 0.47f, 175f, 0.25f, 225f, 0.1f,
    275f, 0.01f, 340f, 0f
)
private val heightOut = floatArrayOf(
    0f, 1f, 50f, 0.93f, 125f, 0.68f, 200f, 0.22f, 275f, -0.08f, 340f, 0f
)

private fun curve(keys: FloatArray, ms: Float): Float {
    var i = 2
    while (i < keys.size && ms > keys[i]) i += 2
    if (i == keys.size) return keys.last()
    val span = keys[i] - keys[i - 2]
    val t = (ms - keys[i - 2]) / span
    val a = keys[i - 1]
    val b = keys[i + 1]
    val left = if (i == 2) 0f else (b - keys[i - 3]) / (keys[i] - keys[i - 4])
    val right = if (i + 2 == keys.size) 0f else (keys[i + 3] - a) / (keys[i + 2] - keys[i - 2])
    return a + (b - a) * t * t * (3 - 2 * t) + span * t * (1 - t) * ((1 - t) * left - t * right)
}

internal data class NotificationFrame(
    val width: Float, val height: Float,
    val driftX: Float, val driftY: Float,
    val focus: Float, val bell: Float
)

internal fun notificationDuration(opening: Boolean) = if (opening) 500 else 340

internal data class PopupMorphSample(val frame: NotificationFrame, val triggerAlpha: Float)

private fun easedPhase(ms: Float, start: Float, end: Float): Float {
    val t = ((ms - start) / (end - start)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/** The trigger only becomes visible once the popup has exactly its bounds. */
internal fun popupMorphSample(ms: Float, opening: Boolean, from: PopupMorphSample): PopupMorphSample {
    val current = notificationFrame(ms, opening, from.frame)
    val inheritedAlpha = from.triggerAlpha * (1f - easedPhase(ms, 0f, 45f))
    if (opening) return PopupMorphSample(current, inheritedAlpha)

    // Keep the elastic undershoot, then land at the exact trigger bounds
    // before transferring the same glass silhouette to the real control.
    val settle = easedPhase(ms, 275f, 300f)
    val handoff = easedPhase(ms, 300f, notificationDuration(false).toFloat())
    if (settle == 1f) return PopupMorphSample(closed, maxOf(inheritedAlpha, handoff))
    val shrink = 1f - settle
    return PopupMorphSample(
        frame = NotificationFrame(
            current.width * shrink, current.height * shrink,
            current.driftX * shrink, current.driftY * shrink,
            current.focus * shrink, current.bell * shrink + settle,
        ),
        triggerAlpha = maxOf(inheritedAlpha, handoff),
    )
}

private val closed = NotificationFrame(0f, 0f, 0f, 0f, 0f, 1f)
private val expanded = NotificationFrame(1f, 1f, 0f, 0f, 1f, 0f)

internal fun notificationFrame(
    ms: Float, opening: Boolean, from: NotificationFrame = if (opening) closed else expanded
): NotificationFrame {
    if (ms <= 0f) return from
    if (ms >= notificationDuration(opening)) return if (opening) expanded else closed
    val start = if (opening) closed else expanded
    // Decay only the offset left by an interrupted transition.
    val carry = exp(-ms / if (opening) 18f else 40f)
    val w = curve(if (opening) widthIn else widthOut, ms).coerceAtLeast(0f)
    val h = curve(if (opening) heightIn else heightOut, ms)
    val focus = if (opening) (ms - 65) / 175 else 1 - ms / 130
    val bell = if (opening) 1 - ms / 45 else (ms - 220) / 100
    return NotificationFrame(
        w + (from.width - start.width) * carry,
        h + (from.height - start.height) * carry,
        (if (opening) curve(horizontal, ms) + 0.106f * w else 0f) + from.driftX * carry,
        (if (opening) curve(vertical, ms) else 0.3f * sin(PI * ms / 340).toFloat()) + from.driftY * carry,
        (focus.coerceIn(0f, 1f) + (from.focus - start.focus) * carry).coerceIn(0f, 1f),
        (bell.coerceIn(0f, 1f) + (from.bell - start.bell) * carry).coerceIn(0f, 1f)
    )
}
