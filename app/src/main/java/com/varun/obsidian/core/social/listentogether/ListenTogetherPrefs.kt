package com.varun.obsidian.core.social.listentogether

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Persists Listen Together settings locally.
 */
@Singleton
class ListenTogetherPrefs @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _displayName = MutableStateFlow(prefs.getString(KEY_DISPLAY_NAME, "").orEmpty())
    val displayName: StateFlow<String> = _displayName.asStateFlow()

    private val _serverUrl = MutableStateFlow(prefs.getString(KEY_SERVER_URL, "").orEmpty())
    val serverUrl: StateFlow<String> = _serverUrl.asStateFlow()

    private val _autoApproveJoins = MutableStateFlow(prefs.getBoolean(KEY_AUTO_APPROVE_JOINS, false))
    val autoApproveJoins: StateFlow<Boolean> = _autoApproveJoins.asStateFlow()

    private val _autoApproveSuggestions = MutableStateFlow(prefs.getBoolean(KEY_AUTO_APPROVE_SUGGESTIONS, false))
    val autoApproveSuggestions: StateFlow<Boolean> = _autoApproveSuggestions.asStateFlow()

    private val _followHostVolume = MutableStateFlow(prefs.getBoolean(KEY_FOLLOW_HOST_VOLUME, true))
    val followHostVolume: StateFlow<Boolean> = _followHostVolume.asStateFlow()

    private val _waitForHostToLoad = MutableStateFlow(prefs.getBoolean(KEY_WAIT_FOR_HOST_TO_LOAD, true))
    val waitForHostToLoad: StateFlow<Boolean> = _waitForHostToLoad.asStateFlow()

    private val _blockedNames = MutableStateFlow(readBlocklist())
    val blockedNames: StateFlow<List<String>> = _blockedNames.asStateFlow()

    fun setDisplayName(name: String) {
        val clean = name.take(MAX_LISTEN_TOGETHER_USERNAME_LENGTH)
        prefs.edit().putString(KEY_DISPLAY_NAME, clean).apply()
        _displayName.value = clean
    }

    fun setServerUrl(url: String) {
        val clean = url.trim()
        prefs.edit().putString(KEY_SERVER_URL, clean).apply()
        _serverUrl.value = clean
    }

    fun useDefaultServer() = setServerUrl("")

    fun effectiveServerUrl(): String =
        _serverUrl.value.trim().ifBlank { DEFAULT_SERVER_URL }

    fun setAutoApproveJoins(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_APPROVE_JOINS, enabled).apply()
        _autoApproveJoins.value = enabled
    }

    fun setAutoApproveSuggestions(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_APPROVE_SUGGESTIONS, enabled).apply()
        _autoApproveSuggestions.value = enabled
    }

    fun setFollowHostVolume(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_FOLLOW_HOST_VOLUME, enabled).apply()
        _followHostVolume.value = enabled
    }

    fun setWaitForHostToLoad(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_WAIT_FOR_HOST_TO_LOAD, enabled).apply()
        _waitForHostToLoad.value = enabled
    }

    fun blockName(username: String) {
        val clean = username.trim()
        if (clean.isEmpty()) return
        val current = _blockedNames.value
        if (current.any { it.equals(clean, ignoreCase = true) }) return
        val updated = current + clean
        writeBlocklist(updated)
    }

    fun unblockName(username: String) {
        val updated = _blockedNames.value.filterNot { it.equals(username, ignoreCase = true) }
        writeBlocklist(updated)
    }

    fun isBlocked(username: String): Boolean =
        _blockedNames.value.any { it.equals(username.trim(), ignoreCase = true) }

    private fun readBlocklist(): List<String> =
        prefs.getString(KEY_BLOCKLIST, "").orEmpty()
            .split(BLOCKLIST_SEPARATOR)
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    private fun writeBlocklist(names: List<String>) {
        prefs.edit().putString(KEY_BLOCKLIST, names.joinToString(BLOCKLIST_SEPARATOR)).apply()
        _blockedNames.value = names
    }

    companion object {
        const val DEFAULT_SERVER_URL = "wss://metroserverx.meowery.eu/ws"
        private const val PREFS_NAME = "obsidian_listen_together"
        private const val KEY_DISPLAY_NAME = "lt_display_name"
        private const val KEY_SERVER_URL = "lt_server_url"
        private const val KEY_AUTO_APPROVE_JOINS = "lt_auto_approve_joins"
        private const val KEY_AUTO_APPROVE_SUGGESTIONS = "lt_auto_approve_suggestions"
        private const val KEY_FOLLOW_HOST_VOLUME = "lt_follow_host_volume"
        private const val KEY_WAIT_FOR_HOST_TO_LOAD = "lt_wait_for_host_to_load"
        private const val KEY_BLOCKLIST = "lt_blocklist"
        private const val BLOCKLIST_SEPARATOR = "\n"
    }
}
