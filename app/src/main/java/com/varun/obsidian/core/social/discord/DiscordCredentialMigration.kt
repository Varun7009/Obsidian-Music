package com.varun.obsidian.core.social.discord

internal class DiscordSecureStorageException : IllegalStateException(
    "Secure storage is unavailable. Unlock your device and try Discord sign-in again."
)

/** Pure preparation for a single atomic preferences migration; no data access. */
internal object DiscordCredentialMigration {
    data class Entry(val encryptedKey: String, val plaintextKey: String, val encrypted: String?, val plaintext: String?)
    data class Plan(val encryptedWrites: Map<String, String>, val plaintextRemovals: Set<String>, val failed: Boolean)

    fun plan(entries: List<Entry>, encrypt: (String) -> String?, verify: (String) -> Boolean): Plan {
        val removals = linkedSetOf<String>()
        val writes = linkedMapOf<String, String>()
        for (entry in entries) {
            val legacy = entry.plaintext?.takeUnless { it.isBlank() } ?: continue
            if (!entry.encrypted.isNullOrBlank()) {
                // Do not replace a stored encrypted value with an older fallback.
                if (!verify(entry.encrypted)) return Plan(emptyMap(), emptySet(), failed = true)
            } else {
                val encrypted = encrypt(legacy)?.takeUnless { it.isBlank() }
                    ?: return Plan(emptyMap(), emptySet(), failed = true)
                if (!verify(encrypted)) return Plan(emptyMap(), emptySet(), failed = true)
                writes[entry.encryptedKey] = encrypted
            }
            removals += entry.plaintextKey
        }
        return Plan(writes, removals, failed = false)
    }
}