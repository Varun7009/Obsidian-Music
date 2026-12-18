package com.varun.obsidian.core.audio

/**
 * CPU budget for AutoMix's background analysis and transition processing.
 */
enum class AutomixPerformanceMode(
    val inferenceThreads: Int,
    val label: String,
    val subtitle: String
) {
    EFFICIENT(
        inferenceThreads = 1,
        label = "Efficient",
        subtitle = "1 thread • lowest heat and battery use"
    ),
    BALANCED(
        inferenceThreads = 2,
        label = "Balanced",
        subtitle = "2 threads • recommended balance of speed, heat and battery"
    ),
    PERFORMANCE(
        inferenceThreads = 4,
        label = "Performance",
        subtitle = "4 threads • fastest analysis • higher heat and battery use"
    );

    /** Whether analysis should yield to playback rather than compete with it. */
    val yieldsToPlayback: Boolean get() = this == EFFICIENT

    companion object {
        fun fromName(name: String?): AutomixPerformanceMode {
            return entries.find { it.name.equals(name, ignoreCase = true) } ?: BALANCED
        }
    }
}
