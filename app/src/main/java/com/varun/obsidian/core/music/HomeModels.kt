package com.varun.obsidian.core.music

data class Chip(
    val title: String,
    val params: String?
)

data class HomeSection(
    val title: String,
    val items: List<SearchResult>,
    val subtitle: String = ""
)

data class HomePage(
    val chips: List<Chip> = emptyList(),
    val sections: List<HomeSection> = emptyList(),
    val continuationToken: String? = null
)
