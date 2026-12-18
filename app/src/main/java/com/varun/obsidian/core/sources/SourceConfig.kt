package com.varun.obsidian.core.sources

import android.net.Uri
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URI
import java.util.Locale
import java.util.UUID

data class SourceCapabilities(
    val lossless: Boolean = false,
    val hiRes: Boolean = false,
    val dolbyAtmos: Boolean = false,
    val downloads: Boolean = true,
    val verified: Boolean = false,
)

data class SourceConfig(
    val id: String = UUID.randomUUID().toString(),
    val kind: SourceKind,
    val label: String = "",
    val baseUrl: String = "",
    val enabled: Boolean = kind != SourceKind.JIOSAAVN,
    val allowDownloads: Boolean = true,
    val checkValidLossless: Boolean = false,
    val supportsLossless: Boolean = false,
    val supportsHiRes: Boolean = false,
    val supportsDolbyAtmos: Boolean = false,
    val customHeaders: Map<String, String> = emptyMap(),
) {
    val displayName: String
        get() = when {
            label.isNotBlank() && !label.startsWith("http://") && !label.startsWith("https://") -> label
            else -> {
                val host = baseUrl.takeIf { it.isNotBlank() }?.let {
                    it.toHttpUrlOrNull()?.host
                        ?: runCatching { URI(it).host }.getOrNull()
                        ?: runCatching { Uri.parse(it).host }.getOrNull()
                }
                if (!host.isNullOrBlank() && !host.matches(Regex("^[0-9.:]+$"))) {
                    host.removePrefix("www.").replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
                } else {
                    kind.label
                }
            }
        }

    val isComplete: Boolean
        get() = !kind.needsServer || baseUrl.isNotBlank()
}
