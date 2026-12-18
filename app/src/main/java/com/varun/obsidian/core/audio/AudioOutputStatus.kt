package com.varun.obsidian.core.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Live audio pipeline status and output exactness telemetry.
 */
object AudioOutputStatus {
    data class Snapshot(
        val outputExact: Boolean = false,
        val outputExactDetail: String? = null,
        val hardwareBitPerfect: Boolean = false,
        val hardwareBitPerfectDetail: String? = null,
        val decoderOutputEncoding: String? = null,
        val dspFormat: String = "Float32",
        val dspAvailable: Boolean = true,
    )

    private val _current = MutableStateFlow(Snapshot())
    val current: StateFlow<Snapshot> = _current.asStateFlow()

    fun publishOutputExactness(exact: Boolean, detail: String?) {
        _current.value = _current.value.copy(
            outputExact = exact,
            outputExactDetail = detail,
        )
    }

    fun publishHardwareBitPerfect(active: Boolean, detail: String?) {
        _current.value = _current.value.copy(
            hardwareBitPerfect = active,
            hardwareBitPerfectDetail = detail,
        )
    }

    fun publishDsp(
        decoderOutputEncoding: String?,
        dspFormat: String = "Float32",
        dspAvailable: Boolean = true,
    ) {
        _current.value = _current.value.copy(
            decoderOutputEncoding = decoderOutputEncoding,
            dspFormat = dspFormat,
            dspAvailable = dspAvailable,
        )
    }
}
