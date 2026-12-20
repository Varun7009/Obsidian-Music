package com.varun.obsidian.core.playback.auto

import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Collections
import java.util.WeakHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tracks whether an Android Auto companion controller is currently connected to the session.
 */
@Singleton
@androidx.annotation.OptIn(UnstableApi::class)
class AutoConnectionTracker @Inject constructor() {
    private val lock = Any()
    private val activeAutoControllers = Collections.newSetFromMap(WeakHashMap<MediaSession.ControllerInfo, Boolean>())

    private val _isAndroidAutoConnected = MutableStateFlow(false)
    val isAndroidAutoConnected: StateFlow<Boolean> = _isAndroidAutoConnected.asStateFlow()

    fun isAutoController(session: MediaSession, controller: MediaSession.ControllerInfo): Boolean {
        return session.isAutoCompanionController(controller) ||
            controller.packageName == GEARHEAD_PACKAGE
    }

    fun onControllerConnected(session: MediaSession, controller: MediaSession.ControllerInfo): Boolean {
        if (!isAutoController(session, controller)) return false
        synchronized(lock) {
            activeAutoControllers.add(controller)
            _isAndroidAutoConnected.value = activeAutoControllers.isNotEmpty()
        }
        return true
    }

    fun onControllerDisconnected(controller: MediaSession.ControllerInfo): Boolean {
        synchronized(lock) {
            val removed = activeAutoControllers.remove(controller)
            val nowConnected = activeAutoControllers.isNotEmpty()
            _isAndroidAutoConnected.value = nowConnected
            return removed && !nowConnected
        }
    }

    fun clear() {
        synchronized(lock) {
            activeAutoControllers.clear()
            _isAndroidAutoConnected.value = false
        }
    }

    companion object {
        private const val GEARHEAD_PACKAGE = "com.google.android.projection.gearhead"
    }
}
