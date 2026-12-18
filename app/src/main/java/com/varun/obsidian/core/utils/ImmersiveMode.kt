package com.varun.obsidian.core.utils

import android.app.Activity
import android.content.ContextWrapper
import android.view.ViewTreeObserver
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/**
 * Deduplicates redundant status-bar visibility updates across Activity/Player/Screen controllers
 * so Compose recompositions do not spam WindowManager `InsetsController` IPC calls.
 */
internal object StatusBarVisibilityCoordinator {
    private var lastWindowHash: Int = 0
    private var lastHidden: Boolean? = null

    @Synchronized
    fun shouldApply(
        windowHash: Int,
        hide: Boolean,
        force: Boolean = false,
        actualStatusBarsHidden: Boolean? = null
    ): Boolean {
        if (lastWindowHash == windowHash && lastHidden == hide) {
            if (!force || actualStatusBarsHidden == hide) return false
        }
        lastWindowHash = windowHash
        lastHidden = hide
        return true
    }

    fun apply(
        window: Window?,
        controller: WindowInsetsControllerCompat?,
        hide: Boolean,
        force: Boolean = false,
    ) {
        if (controller == null) return
        val actualHidden = if (force) {
            window?.decorView?.let { decor ->
                androidx.core.view.ViewCompat.getRootWindowInsets(decor)
                    ?.isVisible(WindowInsetsCompat.Type.statusBars())
                    ?.let { visible -> !visible }
            }
        } else null
        if (!shouldApply(System.identityHashCode(window), hide, force, actualHidden)) return
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (hide) {
            controller.hide(WindowInsetsCompat.Type.statusBars())
        } else {
            controller.show(WindowInsetsCompat.Type.statusBars())
        }
    }

    @Synchronized
    fun resetForTest() {
        lastWindowHash = 0
        lastHidden = null
    }
}

/**
 * Enforces a strictly robust immersive mode on the current window.
 *
 * Re-asserts hiding the status/notification bar when:
 * 1. The composable enters the composition
 * 2. The window regains focus (e.g. user pulled down and dismissed the notification shade)
 * 3. The Activity lifecycle resumes (e.g. user switched back from another app)
 *
 * Intentionally does NOT call [WindowInsetsControllerCompat.show] on disposal,
 * leaving global exit restoration to the centralized navigation controller in MainActivity.
 */
@Composable
fun RobustImmersiveMode(enabled: Boolean = true) {
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(enabled, view, lifecycleOwner) {
        val window = (view.context as? Activity)?.window ?: generateSequence(view.context) {
            (it as? ContextWrapper)?.baseContext
        }.firstNotNullOfOrNull { it as? Activity }?.window

        val decorView = window?.decorView
        val insetsController = window?.let { WindowCompat.getInsetsController(it, decorView ?: view) }
        insetsController?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

        fun apply(force: Boolean = false) {
            if (enabled) {
                StatusBarVisibilityCoordinator.apply(window, insetsController, hide = true, force = force)
            }
        }

        apply()

        // 1. Re-assert whenever the window gains focus
        val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
            if (hasFocus && enabled) {
                apply(force = true)
            }
        }
        try {
            decorView?.viewTreeObserver?.addOnWindowFocusChangeListener(focusListener)
        } catch (_: Exception) {}

        // 2. Re-assert when Activity lifecycle resumes
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && enabled) {
                apply(force = true)
            }
        }
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)

        onDispose {
            try {
                val observer = decorView?.viewTreeObserver
                if (observer?.isAlive == true) {
                    observer.removeOnWindowFocusChangeListener(focusListener)
                }
            } catch (_: Exception) {}
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
        }
    }
}
