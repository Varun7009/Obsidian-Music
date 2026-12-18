package com.varun.obsidian.core.audio.dsp

data class SavedEqPreset(
    val name: String,
    val gains: FloatArray,
    val preGainDb: Float = 0f,
    val postGainDb: Float = 0f,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as SavedEqPreset
        if (name != other.name) return false
        if (preGainDb != other.preGainDb || postGainDb != other.postGainDb) return false
        return gains.contentEquals(other.gains)
    }

    override fun hashCode(): Int {
        var result = name.hashCode()
        result = 31 * result + gains.contentHashCode()
        result = 31 * result + preGainDb.hashCode()
        result = 31 * result + postGainDb.hashCode()
        return result
    }
}
