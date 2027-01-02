package com.varun.obsidian.core.social.discord

import org.junit.Assert.*
import org.junit.Test

class DiscordCredentialMigrationTest {
    private val access = DiscordCredentialMigration.Entry("accessEnc", "accessLegacy", null, "synthetic-access")
    private val refresh = DiscordCredentialMigration.Entry("refreshEnc", "refreshLegacy", null, "synthetic-refresh")
    private val pkce = DiscordCredentialMigration.Entry("pkceEnc", "pkceLegacy", null, "synthetic-verifier")
    private val encrypt: (String) -> String? = { "encrypted:$it" }
    private val verify: (String) -> Boolean = { it.startsWith("encrypted:") }

    @Test fun legacyCredentialsAreMigratedTogetherOnlyAfterVerification() {
        val plan = DiscordCredentialMigration.plan(listOf(access, refresh, pkce), encrypt, verify)
        assertFalse(plan.failed)
        assertEquals(setOf("accessLegacy", "refreshLegacy", "pkceLegacy"), plan.plaintextRemovals)
        assertEquals("encrypted:synthetic-access", plan.encryptedWrites["accessEnc"])
        assertEquals("encrypted:synthetic-refresh", plan.encryptedWrites["refreshEnc"])
        assertEquals("encrypted:synthetic-verifier", plan.encryptedWrites["pkceEnc"])
    }

    @Test fun secondEncryptionFailureAbortsAllMigrationChanges() {
        val plan = DiscordCredentialMigration.plan(listOf(access, refresh, pkce),
            { if (it == "synthetic-refresh") null else encrypt(it) }, verify)
        assertTrue(plan.failed)
        assertTrue(plan.encryptedWrites.isEmpty())
        assertTrue(plan.plaintextRemovals.isEmpty())
    }

    @Test fun failedVerificationDoesNotRemoveOldCredentials() {
        val plan = DiscordCredentialMigration.plan(listOf(access, refresh),
            encrypt, { it != "encrypted:synthetic-refresh" })
        assertTrue(plan.failed)
        assertTrue(plan.plaintextRemovals.isEmpty())
        assertTrue(plan.encryptedWrites.isEmpty())
    }

    @Test fun encryptedCredentialWinsOverLegacyWithoutReencrypting() {
        val entry = access.copy(encrypted = "encrypted:current")
        val plan = DiscordCredentialMigration.plan(listOf(entry), { error("Must not encrypt stale fallback") }, verify)
        assertFalse(plan.failed)
        assertEquals(setOf("accessLegacy"), plan.plaintextRemovals)
        assertTrue(plan.encryptedWrites.isEmpty())
    }

    @Test fun existingUnreadableEncryptedCredentialIsNeverReplacedWithFallback() {
        val entry = access.copy(encrypted = "unreadable")
        val plan = DiscordCredentialMigration.plan(listOf(entry), encrypt, verify)
        assertTrue(plan.failed)
        assertTrue(plan.encryptedWrites.isEmpty())
        assertTrue(plan.plaintextRemovals.isEmpty())
    }
}