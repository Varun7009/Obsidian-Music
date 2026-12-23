package com.varun.obsidian.core.updater

/** Trust rules for self-updates. Kept free of Android types so they can be unit tested on the JVM. */
internal object UpdateVerification {
    // Segments must start with an alphanumeric and cannot contain '/' or '%', which rules out
    // "../" traversal, encoded traversal, user-info, ports, queries and fragments.
    private val RELEASE_APK_URL = Regex(
        "https://github\\.com/Varun7009/Obsidian-Music/releases/download/" +
            "[A-Za-z0-9][A-Za-z0-9._+-]*/[A-Za-z0-9][A-Za-z0-9._+-]*\\.apk"
    )
    private val SHA256_HEX = Regex("[0-9a-f]{64}")

    fun isTrustedDownloadUrl(url: String): Boolean = RELEASE_APK_URL.matches(url)

    /** Returns the lowercase checksum, or null when it is missing or malformed. */
    fun normalizeSha256(raw: String?): String? =
        raw?.trim()?.lowercase(java.util.Locale.ROOT)?.takeIf { SHA256_HEX.matches(it) }

    /** Fails closed when either side has no readable signer. */
    fun signersMatch(installed: Set<String>, candidate: Set<String>): Boolean =
        installed.isNotEmpty() && installed == candidate
}
