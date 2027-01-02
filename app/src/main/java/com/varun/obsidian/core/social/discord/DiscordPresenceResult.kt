package com.varun.obsidian.core.social.discord

/** SDK receipts are distinct from proof that Discord publicly renders this activity. */
internal enum class DiscordPresenceResult {
    LOCAL_ACCEPTED,
    LINKED_ECHOED,
    LINKED_ACCEPTED_NO_ECHO,
    SDK_UNAVAILABLE,
    IDENTITY_MISMATCH,
    UPDATE_REJECTED,
    UPDATE_TIMEOUT,
}
