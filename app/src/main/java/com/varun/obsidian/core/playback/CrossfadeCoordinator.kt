package com.varun.obsidian.core.playback

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CrossfadeCoordinator @Inject constructor() {

    data class CrossfadeState(
        val isCrossfading: Boolean = false,
        val isAutomix: Boolean = false,
        val transitionWindow: ClosedFloatingPointRange<Float>? = null,
        val progress: Float = 0f,
        val outgoingTrackId: String? = null,
        val incomingTrackId: String? = null,
        val outgoingTitle: String? = null,
        val incomingTitle: String? = null,
        val outgoingArtist: String? = null,
        val incomingArtist: String? = null,
        val outgoingArtworkUri: String? = null,
        val incomingArtworkUri: String? = null,
        val outgoingPositionMs: Long = 0L,
        val incomingPositionMs: Long = 0L
    )

    private val _crossfadeState = MutableStateFlow(CrossfadeState())
    val crossfadeState: StateFlow<CrossfadeState> = _crossfadeState.asStateFlow()

    private val _mixBlend = MutableStateFlow<MixBlend?>(null)
    val mixBlend: StateFlow<MixBlend?> = _mixBlend.asStateFlow()

    fun setMixBlend(blend: MixBlend?) {
        _mixBlend.value = blend
    }

    private val coordinatorScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var skipTransitionJob: Job? = null

    fun setTransitionWindow(window: ClosedFloatingPointRange<Float>?) {
        val current = _crossfadeState.value
        if (current.transitionWindow != window) {
            _crossfadeState.value = current.copy(transitionWindow = window)
        }
    }

    fun updateProgress(
        isCrossfading: Boolean,
        progress: Float,
        outgoingTrackId: String? = null,
        incomingTrackId: String? = null,
        outgoingTitle: String? = null,
        incomingTitle: String? = null,
        outgoingArtist: String? = null,
        incomingArtist: String? = null,
        outgoingArtworkUri: String? = null,
        incomingArtworkUri: String? = null,
        outgoingPositionMs: Long = 0L,
        incomingPositionMs: Long = 0L,
        isAutomix: Boolean = false,
        transitionWindow: ClosedFloatingPointRange<Float>? = _crossfadeState.value.transitionWindow
    ) {
        _crossfadeState.value = CrossfadeState(
            isCrossfading = isCrossfading,
            isAutomix = isAutomix,
            transitionWindow = transitionWindow,
            progress = progress.coerceIn(0f, 1f),
            outgoingTrackId = outgoingTrackId,
            incomingTrackId = incomingTrackId,
            outgoingTitle = outgoingTitle,
            incomingTitle = incomingTitle,
            outgoingArtist = outgoingArtist,
            incomingArtist = incomingArtist,
            outgoingArtworkUri = outgoingArtworkUri,
            incomingArtworkUri = incomingArtworkUri,
            outgoingPositionMs = outgoingPositionMs,
            incomingPositionMs = incomingPositionMs
        )
    }

    fun triggerSkipTransition(
        outgoingTrackId: String?,
        incomingTrackId: String?,
        outgoingTitle: String?,
        incomingTitle: String?,
        outgoingArtist: String?,
        incomingArtist: String?,
        outgoingArtworkUri: String?,
        incomingArtworkUri: String?,
        durationMs: Long = 380L,
        onComplete: (() -> Unit)? = null
    ) {
        skipTransitionJob?.cancel()
        skipTransitionJob = coordinatorScope.launch {
            val startTime = System.currentTimeMillis()
            while (isActive) {
                val elapsed = System.currentTimeMillis() - startTime
                val p = (elapsed.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                updateProgress(
                    isCrossfading = true,
                    progress = p,
                    outgoingTrackId = outgoingTrackId,
                    incomingTrackId = incomingTrackId,
                    outgoingTitle = outgoingTitle,
                    incomingTitle = incomingTitle,
                    outgoingArtist = outgoingArtist,
                    incomingArtist = incomingArtist,
                    outgoingArtworkUri = outgoingArtworkUri,
                    incomingArtworkUri = incomingArtworkUri
                )
                if (p >= 1f) break
                delay(16)
            }
            endCrossfade()
            onComplete?.invoke()
        }
    }

    fun endCrossfade() {
        // Keep the last track metadata so UI doesn't drop to null before MediaController completes role-swap handoff!
        val last = _crossfadeState.value
        _crossfadeState.value = CrossfadeState(
            isCrossfading = false,
            isAutomix = false,
            transitionWindow = null,
            progress = 1f, // Completed 100%
            outgoingTrackId = last.outgoingTrackId,
            incomingTrackId = last.incomingTrackId,
            outgoingTitle = last.outgoingTitle,
            incomingTitle = last.incomingTitle,
            outgoingArtist = last.outgoingArtist,
            incomingArtist = last.incomingArtist,
            outgoingArtworkUri = last.outgoingArtworkUri,
            incomingArtworkUri = last.incomingArtworkUri,
            outgoingPositionMs = 0L,
            incomingPositionMs = 0L
        )
        _mixBlend.value = null
    }

    fun reset() {
        skipTransitionJob?.cancel()
        _mixBlend.value = null
        _crossfadeState.value = CrossfadeState()
    }
}
