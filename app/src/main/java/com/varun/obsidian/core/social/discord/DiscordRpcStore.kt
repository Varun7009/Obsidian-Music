package com.varun.obsidian.core.social.discord

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.varun.obsidian.core.utils.ObsidianLog
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

data class DiscordAccount(
    val userId: String,
    val username: String,
    val globalName: String,
    val avatarUrl: String,
) {
    val displayName: String
        get() = globalName.ifBlank { username.ifBlank { "Discord User" } }
}

data class DiscordOAuthTokens(
    val accessToken: String,
    val refreshToken: String,
    val expiresAtMs: Long,
    val scope: String,
)

data class DiscordRpcConfig(
    val enabled: Boolean = false,
    val showArtwork: Boolean = true,
    val showTimestamps: Boolean = true,
    val showButtons: Boolean = true,
    val showWhenPaused: Boolean = false,
    val linkedAccount: Boolean = false,
)

data class DiscordNowPlaying(
    val videoId: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val artworkUrl: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val isPlaying: Boolean = false,
    val updatedAtMs: Long = System.currentTimeMillis(),
    val qualityLabel: String = "",
    val playbackSpeed: Float = 1.0f,
)

sealed interface DiscordConnectionState {
    data object Disconnected : DiscordConnectionState
    data object Connecting : DiscordConnectionState
    data object WaitingForBrowser : DiscordConnectionState
    /** Local Discord RPC accepted the update; the public profile is not verified. */
    data object Connected : DiscordConnectionState
    /** SDK has returned a matching activity for the linked account, not a public-profile view. */
    data object LinkedEchoed : DiscordConnectionState
    /** SDK accepted the update but the linked activity could not be read back. */
    data object AcceptedNoEcho : DiscordConnectionState
    data class Error(val message: String, val authExpired: Boolean = false) : DiscordConnectionState
}

/**
 * Local-only encrypted storage for Discord OAuth2 (PKCE) tokens and Rich Presence settings.
 * Uses Android Keystore AES-256-GCM so tokens are never written as plaintext.
 */
@Singleton
class DiscordRpcStore @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val hadStoredIdentity =
        prefs.contains(KEY_USER_ID) || prefs.contains(KEY_ACCESS_ENC) || prefs.contains(KEY_ACCESS_FB)
    private val migrationFailed = migrateLegacySecrets()
    private val _account = MutableStateFlow(loadAccount())
    val recoveryMessage: String? = if (migrationFailed || (hadStoredIdentity && _account.value == null)) {
        "Stored Discord credentials could not be secured. Please sign in again."
    } else null
    val account: StateFlow<DiscordAccount?> = _account.asStateFlow()

    private val _config = MutableStateFlow(loadConfig())
    val config: StateFlow<DiscordRpcConfig> = _config.asStateFlow()

    @Synchronized fun savePendingPkce(pair: DiscordPkcePair) {
        val editor = prefs.edit()
        writeSecret(editor, KEY_PKCE_VERIFIER_ENC, KEY_PKCE_VERIFIER, pair.codeVerifier)
        editor
            .putString(KEY_PKCE_STATE, pair.state)
            .putString(KEY_PKCE_SCOPES, pair.scopes)
            .putLong(KEY_PKCE_CREATED_MS, System.currentTimeMillis())
            .apply()
    }

    @Synchronized fun consumePendingPkce(returnedState: String?): DiscordPkcePair? {
        val savedVerifier = readSecret(KEY_PKCE_VERIFIER_ENC).orEmpty()
        val savedState = prefs.getString(KEY_PKCE_STATE, null).orEmpty()
        val scopes = prefs.getString(KEY_PKCE_SCOPES, DiscordRpcPayloadBuilder.OAUTH_SCOPES).orEmpty()
        val createdMs = prefs.getLong(KEY_PKCE_CREATED_MS, 0L)
        if (savedVerifier.isBlank()) return null
        prefs.edit()
            .remove(KEY_PKCE_VERIFIER_ENC)
            .remove(KEY_PKCE_VERIFIER)
            .remove(KEY_PKCE_STATE)
            .remove(KEY_PKCE_SCOPES)
            .remove(KEY_PKCE_CREATED_MS)
            .apply()
        if (savedVerifier.isBlank() || savedState.isBlank()) return null
        if (System.currentTimeMillis() - createdMs > 10L * 60L * 1000L) return null
        if (returnedState != savedState) return null
        return DiscordPkcePair(
            codeVerifier = savedVerifier,
            codeChallenge = "",
            state = savedState,
            scopes = scopes,
        )
    }

    @Synchronized fun getTokens(): DiscordOAuthTokens? {
        val access = readSecret(KEY_ACCESS_ENC) ?: return null
        val refresh = readSecret(KEY_REFRESH_ENC).orEmpty()
        val expiresAtMs = prefs.getLong(KEY_EXPIRES_AT_MS, 0L)
        val scope = prefs.getString(KEY_SCOPE, "").orEmpty()
        return DiscordOAuthTokens(
            accessToken = access,
            refreshToken = refresh,
            expiresAtMs = expiresAtMs,
            scope = scope,
        )
    }

    @Synchronized fun saveOAuthSession(
        tokens: DiscordOAuthTokens,
        account: DiscordAccount,
        enableByDefault: Boolean = false,
    ) {
        val editor = prefs.edit()
        // Clear any legacy raw user-token entries.
        editor.remove(KEY_LEGACY_TOKEN_ENC).remove(KEY_LEGACY_TOKEN_FB)
        writeSecret(editor, KEY_ACCESS_ENC, KEY_ACCESS_FB, tokens.accessToken)
        if (tokens.refreshToken.isNotBlank()) {
            writeSecret(editor, KEY_REFRESH_ENC, KEY_REFRESH_FB, tokens.refreshToken)
        } else {
            // A completed new sign-in must not inherit another identity's refresh token.
            editor.remove(KEY_REFRESH_ENC).remove(KEY_REFRESH_FB)
        }
        editor
            .putLong(KEY_EXPIRES_AT_MS, tokens.expiresAtMs)
            .putString(KEY_SCOPE, tokens.scope)
            .putString(KEY_USER_ID, account.userId)
            .putString(KEY_USERNAME, account.username)
            .putString(KEY_GLOBAL_NAME, account.globalName)
            .putString(KEY_AVATAR_URL, account.avatarUrl)
        editor.putBoolean(KEY_ENABLED, enableByDefault)
        editor.apply()
        _account.value = account
        _config.value = _config.value.copy(enabled = enableByDefault)
    }

    @Synchronized fun updateTokens(tokens: DiscordOAuthTokens) {
        val editor = prefs.edit()
        writeSecret(editor, KEY_ACCESS_ENC, KEY_ACCESS_FB, tokens.accessToken)
        if (tokens.refreshToken.isNotBlank()) {
            writeSecret(editor, KEY_REFRESH_ENC, KEY_REFRESH_FB, tokens.refreshToken)
        }
        editor
            .putLong(KEY_EXPIRES_AT_MS, tokens.expiresAtMs)
            .putString(KEY_SCOPE, tokens.scope)
            .apply()
    }

    fun updateConfig(transform: (DiscordRpcConfig) -> DiscordRpcConfig) {
        val next = transform(_config.value)
        prefs.edit()
            .putBoolean(KEY_ENABLED, next.enabled)
            .putBoolean(KEY_SHOW_ARTWORK, next.showArtwork)
            .putBoolean(KEY_SHOW_TIMESTAMPS, next.showTimestamps)
            .putBoolean(KEY_SHOW_BUTTONS, next.showButtons)
            .putBoolean(KEY_SHOW_WHEN_PAUSED, next.showWhenPaused)
            .putBoolean(KEY_LINKED_ACCOUNT, next.linkedAccount)
            .apply()
        _config.value = next
    }

    @Synchronized fun clearSession() {
        prefs.edit()
            .remove(KEY_LEGACY_TOKEN_ENC)
            .remove(KEY_LEGACY_TOKEN_FB)
            .remove(KEY_ACCESS_ENC)
            .remove(KEY_ACCESS_FB)
            .remove(KEY_REFRESH_ENC)
            .remove(KEY_REFRESH_FB)
            .remove(KEY_EXPIRES_AT_MS)
            .remove(KEY_SCOPE)
            .remove(KEY_USER_ID)
            .remove(KEY_USERNAME)
            .remove(KEY_GLOBAL_NAME)
            .remove(KEY_AVATAR_URL)
            .remove(KEY_PKCE_VERIFIER_ENC)
            .remove(KEY_PKCE_VERIFIER)
            .remove(KEY_PKCE_STATE)
            .remove(KEY_PKCE_SCOPES)
            .remove(KEY_PKCE_CREATED_MS)
            .putBoolean(KEY_ENABLED, false)
            .putBoolean(KEY_LINKED_ACCOUNT, false)
            .apply()
        _account.value = null
        _config.value = _config.value.copy(enabled = false, linkedAccount = false)
    }

    private fun loadAccount(): DiscordAccount? {
        if (getTokens() == null) return null
        val userId = prefs.getString(KEY_USER_ID, "").orEmpty()
        val username = prefs.getString(KEY_USERNAME, "").orEmpty()
        val globalName = prefs.getString(KEY_GLOBAL_NAME, "").orEmpty()
        val avatarUrl = prefs.getString(KEY_AVATAR_URL, "").orEmpty()
        if (userId.isBlank() && username.isBlank()) return null
        return DiscordAccount(userId, username, globalName, avatarUrl)
    }

    private fun loadConfig(): DiscordRpcConfig = DiscordRpcConfig(
        enabled = prefs.getBoolean(KEY_ENABLED, false),
        showArtwork = prefs.getBoolean(KEY_SHOW_ARTWORK, true),
        showTimestamps = prefs.getBoolean(KEY_SHOW_TIMESTAMPS, true),
        showButtons = prefs.getBoolean(KEY_SHOW_BUTTONS, true),
        showWhenPaused = prefs.getBoolean(KEY_SHOW_WHEN_PAUSED, false),
        linkedAccount = prefs.getBoolean(KEY_LINKED_ACCOUNT, false),
    )

    private fun migrateLegacySecrets(): Boolean {
        val entries = listOf(
            KEY_ACCESS_ENC to KEY_ACCESS_FB,
            KEY_REFRESH_ENC to KEY_REFRESH_FB,
            KEY_PKCE_VERIFIER_ENC to KEY_PKCE_VERIFIER,
        ).map { (enc, legacy) ->
            DiscordCredentialMigration.Entry(enc, legacy, prefs.getString(enc, null), prefs.getString(legacy, null))
        }
        val plan = DiscordCredentialMigration.plan(entries, ::encryptValue) { decryptValue(it)?.isNotBlank() == true }
        // An unavailable Keystore leaves all prior entries untouched. No
        // unencrypted token is usable until secure migration or a fresh login.
        if (plan.failed) return true
        if (plan.encryptedWrites.isNotEmpty() || plan.plaintextRemovals.isNotEmpty()) {
            val editor = prefs.edit()
            plan.encryptedWrites.forEach { (key, value) -> editor.putString(key, value) }
            plan.plaintextRemovals.forEach { editor.remove(it) }
            editor.apply()
        }
        return false
    }

    private fun writeSecret(editor: SharedPreferences.Editor, encKey: String, fbKey: String, value: String) {
        // The caller applies the edit only after every required encryption
        // succeeds. Existing encrypted credentials remain intact on failure.
        val encrypted = encryptValue(value) ?: throw DiscordSecureStorageException()
        editor.putString(encKey, encrypted).remove(fbKey)
    }

    private fun readSecret(encKey: String): String? =
        prefs.getString(encKey, null)?.takeUnless { it.isBlank() }
            ?.let(::decryptValue)?.takeUnless { it.isBlank() }

    private fun getOrCreateKey(): SecretKey? = runCatching {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return@runCatching it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        gen.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        gen.generateKey()
    }.onFailure { err ->
        ObsidianLog.w(TAG, "Keystore key init failed: ${ObsidianLog.describe(err)}")
    }.getOrNull()

    private fun encryptValue(plain: String): String? = runCatching {
        val key = getOrCreateKey() ?: return null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        "${Base64.encodeToString(iv, Base64.NO_WRAP)}:${Base64.encodeToString(ciphertext, Base64.NO_WRAP)}"
    }.onFailure { err ->
        ObsidianLog.w(TAG, "Token encryption failed: ${ObsidianLog.describe(err)}")
    }.getOrNull()

    private fun decryptValue(encoded: String): String? = runCatching {
        val parts = encoded.split(':', limit = 2)
        if (parts.size != 2) return null
        val key = getOrCreateKey() ?: return null
        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val ciphertext = Base64.decode(parts[1], Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }.onFailure { err ->
        ObsidianLog.w(TAG, "Token decryption failed: ${ObsidianLog.describe(err)}")
    }.getOrNull()

    companion object {
        private const val TAG = "DiscordRpcStore"
        private const val PREFS_NAME = "obsidian_discord_rpc"
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "obsidian_discord_rpc_token_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"

        // Legacy user-token keys cleaned automatically on OAuth login/logout.
        private const val KEY_LEGACY_TOKEN_ENC = "token_enc"
        private const val KEY_LEGACY_TOKEN_FB = "token_plain_fb"

        private const val KEY_ACCESS_ENC = "oauth_access_enc"
        private const val KEY_ACCESS_FB = "oauth_access_fb"
        private const val KEY_REFRESH_ENC = "oauth_refresh_enc"
        private const val KEY_REFRESH_FB = "oauth_refresh_fb"
        private const val KEY_EXPIRES_AT_MS = "oauth_expires_at_ms"
        private const val KEY_SCOPE = "oauth_scope"

        private const val KEY_PKCE_VERIFIER_ENC = "pkce_verifier_enc"
        private const val KEY_PKCE_VERIFIER = "pkce_verifier" // Legacy plaintext, read only during verified migration.
        private const val KEY_PKCE_SCOPES = "pkce_scopes"
        private const val KEY_PKCE_STATE = "pkce_state"
        private const val KEY_PKCE_CREATED_MS = "pkce_created_ms"

        private const val KEY_USER_ID = "user_id"
        private const val KEY_USERNAME = "username"
        private const val KEY_GLOBAL_NAME = "global_name"
        private const val KEY_AVATAR_URL = "avatar_url"
        private const val KEY_ENABLED = "local_rpc_enabled_v1" // Never migrate old transport consent.
        private const val KEY_SHOW_ARTWORK = "show_artwork"
        private const val KEY_SHOW_TIMESTAMPS = "show_timestamps"
        private const val KEY_SHOW_BUTTONS = "show_buttons"
        private const val KEY_SHOW_WHEN_PAUSED = "show_when_paused"
        private const val KEY_LINKED_ACCOUNT = "linked_account"
    }
}
