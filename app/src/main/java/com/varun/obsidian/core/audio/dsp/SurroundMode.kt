package com.varun.obsidian.core.audio.dsp

enum class SurroundMode {
    Off, Traditional, Front, Wide;

    val displayName: String
        get() = when (this) {
            Off         -> "Off"
            Traditional -> "Traditional"
            Front       -> "Front Stage"
            Wide        -> "Ultra Wide"
        }

    val tagline: String
        get() = when (this) {
            Off         -> "No spatial processing"
            Traditional -> "Natural stereo width"
            Front       -> "Front projection"
            Wide        -> "Immersive 180° sound"
        }

    val description: String
        get() = when (this) {
            Off         -> "Spatial processing disabled. Audio passes through unmodified."
            Traditional -> "Smooth stereo tilt. Subtle high-frequency widening with vocals locked center. Fatigue-free for long listening."
            Front       -> "Stronger stereo expansion. Clearer instrument separation with forward projection. Vocals stay centered."
            Wide        -> "Widest soundstage. Maximum high-frequency spread for movies, gaming, and ambient music."
        }
}
