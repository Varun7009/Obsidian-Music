package com.varun.obsidian.core.social.discord

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DiscordRpcManagerTest {
    private class FakeStore : DiscordSessionStore {
        override val account = MutableStateFlow<DiscordAccount?>(DiscordAccount("1557456005737226271", "name", "", ""))
        override val config = MutableStateFlow(DiscordRpcConfig())
        override fun savePendingPkce(pair: DiscordPkcePair) = Unit
        override fun consumePendingPkce(state: String?) = null
        override fun saveOAuthSession(tokens: DiscordOAuthTokens, account: DiscordAccount) {
            this.sessionTokens = tokens
            this.account.value = account
            config.value = config.value.copy(enabled = false)
        }
        override fun updateConfig(transform: (DiscordRpcConfig) -> DiscordRpcConfig) {
            config.value = transform(config.value)
        }
        var sessionTokens: DiscordOAuthTokens? = null
        override fun getTokens() = sessionTokens
        override fun updateTokens(tokens: DiscordOAuthTokens) { this.sessionTokens = tokens }
        override val recoveryMessage: String? = null
        override fun clearSession() {
            sessionTokens = null
            account.value = null
            config.value = DiscordRpcConfig()
        }
    }

    private class FakeTransport(override val supported: Boolean = true) : DiscordPresenceTransport {
        val updates = mutableListOf<DiscordLocalActivity>()
        val callbacks = mutableListOf<(DiscordPresenceResult) -> Unit>()
        var clears = 0
        val linkedUpdates = mutableListOf<DiscordLocalActivity>()
        val linkedExpectedIds = mutableListOf<String>()
        override fun publish(activity: DiscordLocalActivity, result: (DiscordPresenceResult) -> Unit) {
            updates += activity
            callbacks += result
        }
        override fun publishLinked(accessToken: String, expectedAccountId: String, activity: DiscordLocalActivity, result: (DiscordPresenceResult) -> Unit) {
            linkedUpdates += activity
            linkedExpectedIds += expectedAccountId
            callbacks += result
        }
        override fun clear() { clears++ }
    }

    private fun track(id: String = "dQw4w9WgXcQ", playing: Boolean = true, position: Long = 15_000L) =
        DiscordNowPlaying(id, "Title", "Artist", positionMs = position,
            durationMs = 120_000L, isPlaying = playing)

    @Test fun actualEntryPointsPublishOnlyAfterOptInAndClearOnDisable() = runTest {
        val store = FakeStore()
        val transport = FakeTransport()
        val manager = DiscordRpcManager(store, transport, backgroundScope)
        manager.updateNowPlaying(track())
        advanceTimeBy(200)
        assertTrue(transport.updates.isEmpty())
        manager.setEnabled(true)
        runCurrent()
        assertEquals(1, transport.updates.size)
        assertEquals(DiscordConnectionState.Connecting, manager.connectionState.value)
        transport.callbacks.single()(DiscordPresenceResult.LOCAL_ACCEPTED)
        assertEquals(DiscordConnectionState.Connected, manager.connectionState.value)
        manager.setEnabled(false)
        assertEquals(1, transport.clears)
        assertEquals(DiscordConnectionState.Disconnected, manager.connectionState.value)
        manager.updateNowPlaying(track(id = "xxxxxxxxxxx"))
        advanceTimeBy(200)
        assertEquals(1, transport.updates.size)
    }

    @Test fun rapidTrackChangesAndSignoutIgnoreStaleCallbacks() = runTest {
        val transport = FakeTransport()
        val manager = DiscordRpcManager(FakeStore(), transport, backgroundScope)
        manager.updateNowPlaying(track())
        manager.setEnabled(true)
        runCurrent()
        manager.updateNowPlaying(track(id = "xxxxxxxxxxx"))
        advanceTimeBy(200)
        runCurrent()
        assertEquals(2, transport.updates.size)
        transport.callbacks[0](DiscordPresenceResult.LOCAL_ACCEPTED)
        assertEquals(DiscordConnectionState.Connecting, manager.connectionState.value)
        manager.disconnectAndLogout()
        transport.callbacks[1](DiscordPresenceResult.LOCAL_ACCEPTED)
        assertEquals(DiscordConnectionState.Disconnected, manager.connectionState.value)
        assertEquals(1, transport.clears)
        assertNull(manager.account.value)
    }

    @Test fun pauseResumeSeekAndServiceStopUseManagerEntryPoints() = runTest {
        val transport = FakeTransport()
        val manager = DiscordRpcManager(FakeStore(), transport, backgroundScope)
        manager.updateNowPlaying(track())
        manager.setEnabled(true)
        runCurrent()
        transport.callbacks[0](DiscordPresenceResult.LOCAL_ACCEPTED)
        manager.updateNowPlaying(track(playing = false))
        assertEquals(1, transport.clears)
        manager.updateNowPlaying(track(playing = true, position = 40_000))
        advanceTimeBy(200)
        runCurrent()
        transport.callbacks[1](DiscordPresenceResult.LOCAL_ACCEPTED)
        manager.updateNowPlaying(track(position = 65_000))
        advanceTimeBy(200)
        runCurrent()
        assertEquals(3, transport.updates.size)
        assertTrue(transport.updates[2].startMs < transport.updates[1].startMs)
        manager.clearNowPlaying()
        assertEquals(2, transport.clears)
        transport.callbacks[2](DiscordPresenceResult.LOCAL_ACCEPTED)
        assertNull(manager.nowPlaying.value)
        assertEquals(DiscordConnectionState.Disconnected, manager.connectionState.value)
    }

    @Test fun linkedModeWithoutGrantNeverPublishesToDevice() = runTest {
        val store = FakeStore()
        val transport = FakeTransport()
        val manager = DiscordRpcManager(store, transport, backgroundScope)
        manager.selectLinkedAccount(true)
        manager.updateNowPlaying(track())
        manager.setEnabled(true)
        runCurrent()
        assertFalse(manager.config.value.enabled)
        assertTrue(transport.updates.isEmpty())
        assertTrue(transport.linkedUpdates.isEmpty())
    }

    @Test fun linkedModeRequiresOptInAndClearsOnSwitch() = runTest {
        val store = FakeStore().apply {
            sessionTokens = DiscordOAuthTokens("testAccess", "testRefresh", System.currentTimeMillis()+3_600_000,
                DiscordRpcPayloadBuilder.LINKED_SCOPES)
        }
        val transport = FakeTransport()
        val manager = DiscordRpcManager(store, transport, backgroundScope)
        manager.selectLinkedAccount(true)
        manager.updateNowPlaying(track())
        runCurrent()
        assertTrue(transport.linkedUpdates.isEmpty())
        manager.setEnabled(true)
        runCurrent()
        assertEquals(1, transport.linkedUpdates.size)
        assertTrue(transport.updates.isEmpty())
        assertEquals(listOf("1557456005737226271"), transport.linkedExpectedIds)
        manager.selectLinkedAccount(false)
        transport.callbacks.single()(DiscordPresenceResult.LINKED_ECHOED)
        runCurrent()
        assertFalse(manager.config.value.enabled)
        assertEquals(1, transport.clears)
        assertEquals(DiscordConnectionState.Disconnected, manager.connectionState.value)
        assertTrue(transport.updates.isEmpty())
    }

    @Test fun linkedAckIsNotEchoAndEchoIsNotPublicProfileVerification() = runTest {
        val store = FakeStore().apply {
            sessionTokens = DiscordOAuthTokens("testAccess", "testRefresh", System.currentTimeMillis()+3_600_000,
                DiscordRpcPayloadBuilder.LINKED_SCOPES)
        }
        val transport = FakeTransport()
        val manager = DiscordRpcManager(store, transport, backgroundScope)
        manager.selectLinkedAccount(true)
        manager.updateNowPlaying(track())
        manager.setEnabled(true)
        runCurrent()
        transport.callbacks.single()(DiscordPresenceResult.LINKED_ACCEPTED_NO_ECHO)
        assertEquals(DiscordConnectionState.AcceptedNoEcho, manager.connectionState.value)
        manager.updateNowPlaying(track(id = "xxxxxxxxxxx"))
        advanceTimeBy(200)
        runCurrent()
        assertEquals(DiscordConnectionState.AcceptedNoEcho, manager.connectionState.value)
        transport.callbacks[1](DiscordPresenceResult.LINKED_ECHOED)
        assertEquals(DiscordConnectionState.LinkedEchoed, manager.connectionState.value)
        assertTrue(transport.updates.isEmpty())
    }

    @Test fun identityMismatchDisablesSharingAndNeverFallsBackToDevice() = runTest {
        val store = FakeStore().apply {
            sessionTokens = DiscordOAuthTokens("testAccess", "testRefresh", System.currentTimeMillis()+3_600_000,
                DiscordRpcPayloadBuilder.LINKED_SCOPES)
        }
        val transport = FakeTransport()
        val manager = DiscordRpcManager(store, transport, backgroundScope)
        manager.selectLinkedAccount(true)
        manager.updateNowPlaying(track())
        manager.setEnabled(true)
        runCurrent()
        transport.callbacks.single()(DiscordPresenceResult.IDENTITY_MISMATCH)
        assertFalse(manager.config.value.enabled)
        assertFalse(manager.hasLinkedGrant)
        assertTrue(manager.connectionState.value is DiscordConnectionState.Error)
        assertEquals(1, transport.clears)
        manager.updateNowPlaying(track(id = "xxxxxxxxxxx"))
        advanceTimeBy(200)
        runCurrent()
        assertTrue(transport.updates.isEmpty())
        assertEquals(1, transport.linkedUpdates.size)
    }

    @Test fun sdkUnavailableDoesNotEnableOrSend() = runTest {
        val transport = FakeTransport(false)
        val manager = DiscordRpcManager(FakeStore(), transport, backgroundScope)
        manager.updateNowPlaying(track())
        manager.setEnabled(true)
        runCurrent()
        assertFalse(manager.config.value.enabled)
        assertTrue(transport.updates.isEmpty())
        assertTrue(manager.connectionState.value is DiscordConnectionState.Error)
    }
}