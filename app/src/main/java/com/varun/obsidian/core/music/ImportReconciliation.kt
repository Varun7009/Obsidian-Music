package com.varun.obsidian.core.music

/**
 * Terminal-state reconciliation for a playlist import/sync (the spec's contract):
 * every source position MUST end in exactly one explicit state —
 *
 *   IMPORTED            → a new row was inserted
 *   ALREADY_EXISTS      → the song was already in the playlist (idempotent re-run / duplicate row)
 *   UNAVAILABLE         → source row exists but is non-music/unavailable
 *   UNRESOLVED          → row could not be resolved to a track (malformed/unmatched)
 *   FAILED_*            → terminal failure after retries
 *
 * [unaccounted] is the invariant: a healthy sync reports 0. Any entry without a
 * terminal state shows up here — the exact "songs silently disappear" bug this
 * model exists to detect. Pure data: unit-testable without Android.
 */
data class ImportReconciliation(
    val source: Int,
    val processed: Int,
    val imported: Int,
    val alreadyExisting: Int = 0,
    val unavailable: Int = 0,
    val unresolved: Int = 0,
    val failed: Int = 0,
    val truncated: Boolean = false,
    val finalPlaylistCount: Int? = null,
    val nonMusic: Int = 0
) {
    /** Entries with NO terminal state — must always be 0. */
    val unaccounted: Int
        get() = processed - (imported + alreadyExisting + unavailable + unresolved + nonMusic + failed)

    /** True when every source position is processed and explicitly accounted for. */
    val fullyAccounted: Boolean
        get() = processed == source && unaccounted == 0

    /** One-line summary for logcat, e.g. `IMPORT_SUMMARY source=495 processed=495 … unaccounted=0`. */
    fun summaryLine(prefix: String): String = buildString {
        append(prefix)
        append(" source=").append(source)
        append(" processed=").append(processed)
        append(" imported=").append(imported)
        append(" existing=").append(alreadyExisting)
        append(" unavailable=").append(unavailable)
        if (nonMusic > 0) append(" nonMusic=").append(nonMusic)
        append(" unresolved=").append(unresolved)
        append(" failed=").append(failed)
        if (truncated) append(" truncated=true")
        append(" unaccounted=").append(unaccounted)
        finalPlaylistCount?.let { append(" final=").append(it) }
    }
}
