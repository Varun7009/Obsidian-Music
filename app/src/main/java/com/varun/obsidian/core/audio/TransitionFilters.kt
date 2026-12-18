package com.varun.obsidian.core.audio

/**
 * The two filters a transition rides: one over the track arriving, one over the
 * track leaving.
 */
interface TransitionFilters {
    /** The track fading up. */
    fun incoming(lowPassHz: Float, highPassHz: Float)

    /** The track fading out. */
    fun outgoing(lowPassHz: Float, highPassHz: Float)

    /** How far ahead of the speaker each filter is running, in media ms. */
    fun incomingLeadMs(): Long = 0L
    fun outgoingLeadMs(): Long = 0L

    /** Echo out on each side's sink. */
    fun incomingEcho(delaySeconds: Float, send: Float, dry: Float) = Unit
    fun outgoingEcho(delaySeconds: Float, send: Float, dry: Float) = Unit

    /** Sets whether Player A is outgoing (true) or Player B is outgoing (false). */
    fun setOutgoingIsA(isA: Boolean) = Unit

    /** Drops any echo on either sink. */
    fun parkEchoes() = Unit

    /** Parks both filters. */
    fun open() {
        incoming(TransitionFilterProcessor.OPEN_HZ, TransitionFilterProcessor.OFF_HZ)
        outgoing(TransitionFilterProcessor.OPEN_HZ, TransitionFilterProcessor.OFF_HZ)
    }

    /** Headroom trim across both players to prevent clipping. */
    fun setHeadroomTrim(trim: Float) = Unit

    /** Default no-op implementation. */
    object None : TransitionFilters {
        override fun incoming(lowPassHz: Float, highPassHz: Float) = Unit
        override fun outgoing(lowPassHz: Float, highPassHz: Float) = Unit
    }
}
