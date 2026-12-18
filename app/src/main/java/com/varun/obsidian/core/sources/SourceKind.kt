package com.varun.obsidian.core.sources

enum class SourceKind(
    val label: String,
    val detail: String,
    val labels: List<String>,
    val needsServer: Boolean,
    val canServeLossless: Boolean,
    val rank: Int,
) {
    ADDON(
        label = "Addon",
        detail = "An addon server you host or were given a link to. Searched and streamed over plain HTTP.",
        labels = listOf("FLAC", "Lossless", "Hi-Res"),
        needsServer = true,
        canServeLossless = true,
        rank = 0,
    ),
    MONOCHROME(
        label = "Native Lossless",
        detail = "Native Hi-Res & Lossless FLAC streams with automatic best-available fallback.",
        labels = listOf("Hi-Res", "FLAC", "Atmos"),
        needsServer = false,
        canServeLossless = true,
        rank = 1,
    ),
    JIOSAAVN(
        label = "JioSaavn",
        detail = "Optional JioSaavn streams up to 320kbps AAC/MP4. Catalogue matching can select the wrong song.",
        labels = listOf("High Quality", "320kbps"),
        needsServer = false,
        canServeLossless = false,
        rank = 2,
    ),
    YOUTUBE(
        label = "YouTube Music",
        detail = "The full catalogue, at Opus up to about 171 kbps.",
        labels = listOf("Lossy", "Full catalogue"),
        needsServer = false,
        canServeLossless = false,
        rank = 3,
    );

    val isUserAdded: Boolean get() = rank == 0
}
