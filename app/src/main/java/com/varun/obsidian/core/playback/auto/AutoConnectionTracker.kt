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
            val removed = activeAutoControllers.remove(controller) ||
                activeAutoControllers.removeAll { it.packageName == controller.packageName && it.uid == controller.uid }
            val nowConnected = activeAutoControllers.isNotEmpty()
            _isAndroidAutoConnected.value = nowConnected
            return removed && !nowConnected
        }
    }

    /**
     * Reconciles tracked Auto controllers with [session]'s live connected list so a frozen
     * or garbage-collected controller can never leave [isAndroidAutoConnected] stuck true.
     *
     * @return current Auto connection state after reconciliation.
     */
    fun refreshFromSession(session: MediaSession): Boolean {
        val liveAuto = runCatching {
            session.connectedControllers.filter { isAutoController(session, it) }
        }.getOrNull() ?: return synchronized(lock) {
            val nowConnected = activeAutoControllers.isNotEmpty()
            _isAndroidAutoConnected.value = nowConnected
            nowConnected
        }
        return synchronized(lock) {
            activeAutoControllers.clear()
            activeAutoControllers.addAll(liveAuto)
            val nowConnected = activeAutoControllers.isNotEmpty()
            _isAndroidAutoConnected.value = nowConnected
            nowConnected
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
