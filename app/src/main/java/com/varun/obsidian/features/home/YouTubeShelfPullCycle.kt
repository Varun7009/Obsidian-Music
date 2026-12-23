package com.varun.obsidian.features.home

import kotlin.math.abs

/** One decision per physical pointer sequence; only unconsumed top-of-list pull can open. */
internal class YouTubeShelfPullCycle(
    private val directionSlop: Float,
    private val openDistance: Float,
    private val closeDistance: Float,
) {
    private enum class Direction { NONE, UP, DOWN, HORIZONTAL }

    data class TopPull(val consume: Boolean, val open: Boolean)

    private var active = false
    private var direction = Direction.NONE
    private var topTravel = 0f
    private var waitingForSettle = false
    private var settlesThisGesture = false
    private var settleDistanceReached = false
    private var openedThisGesture = false
    private var closedThisGesture = false

    fun begin() {
        active = true
        direction = Direction.NONE
        topTravel = 0f
        settlesThisGesture = waitingForSettle
        settleDistanceReached = false
        openedThisGesture = false
        closedThisGesture = false
    }

    /** Returns true exactly when a deliberate upward gesture should close the shelf. */
    fun move(dx: Float, dy: Float, expanded: Boolean): Boolean {
        if (!active) return false
        if (direction == Direction.NONE && maxOf(abs(dx), abs(dy)) >= directionSlop) {
            direction = if (abs(dx) >= abs(dy)) Direction.HORIZONTAL
                else if (dy < 0f) Direction.UP else Direction.DOWN
        }
        if (direction == Direction.DOWN && settlesThisGesture && dy >= openDistance) {
            settleDistanceReached = true
        }
        if (direction == Direction.UP && expanded && !closedThisGesture && dy <= -closeDistance) {
            closedThisGesture = true
            waitingForSettle = true
            return true
        }
        return false
    }

    fun topDown(availableY: Float, expanded: Boolean): TopPull {
        if (!active || direction != Direction.DOWN || availableY <= 0f) return TopPull(false, false)
        if (settlesThisGesture || openedThisGesture) return TopPull(true, false)
        if (expanded) return TopPull(false, false) // hand off to ordinary refresh
        topTravel += availableY
        if (topTravel < openDistance) return TopPull(true, false)
        openedThisGesture = true
        return TopPull(true, true)
    }

    fun end(completed: Boolean = false) {
        if (completed && settlesThisGesture && settleDistanceReached) waitingForSettle = false
        active = false
        topTravel = 0f
    }

    /** An explicit tap remains independent from pull navigation. */
    fun reset() {
        end()
        waitingForSettle = false
        settlesThisGesture = false
    }
}
