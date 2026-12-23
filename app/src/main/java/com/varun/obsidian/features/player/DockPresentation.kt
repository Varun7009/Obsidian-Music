package com.varun.obsidian.features.player

internal fun dockEntryMode(classic: Boolean, hasTabRail: Boolean, classicExpanded: Boolean, scrollCompact: Boolean): MiniPlayerEntryMode =
    when {
        !hasTabRail -> MiniPlayerEntryMode.PILL_FULL_WIDTH
        classic && classicExpanded -> MiniPlayerEntryMode.PILL_WITH_TABS
        classic || scrollCompact -> MiniPlayerEntryMode.CIRCLE
        else -> MiniPlayerEntryMode.PILL_FULL_WIDTH
    }

/** Hysteresis uses only consumed scrolling, not inertial fling or horizontal interruptions. */
internal class DockScrollIntent(private val compactAfter: Float, private val restoreAfter: Float) {
    private var travel = 0f
    fun update(consumedX: Float, consumedY: Float, unconsumedY: Float, compact: Boolean): Boolean? {
        if (kotlin.math.abs(consumedX) > kotlin.math.abs(consumedY) || (consumedY == 0f && unconsumedY <= 0f)) return null
        if (compact && unconsumedY > 0f && consumedY >= 0f) {
            travel = 0f
            return false
        }
        if ((compact && consumedY <= 0f) || (!compact && consumedY >= 0f)) {
            travel = 0f
            return null
        }
        travel += kotlin.math.abs(consumedY)
        val threshold = if (compact) restoreAfter else compactAfter
        if (travel < threshold) return null
        travel = 0f
        return !compact
    }
}
