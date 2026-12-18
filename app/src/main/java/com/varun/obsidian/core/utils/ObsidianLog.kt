package com.varun.obsidian.core.utils

import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.Log

/**
 * Central, privacy-conscious logging facade.
 *
 * Rules:
 * - Verbose/debug logs are compiled in but only emitted in debug builds
 *   (BuildConfig.VERBOSE_LOGGING). Release builds drop them entirely.
 * - Never log tokens, full URLs with query strings, file paths of user media,
 *   or raw user data. Pass short, static tags + exception class names only.
 * - WARN/ERROR are emitted in all builds (needed for crash diagnostics),
 *   but messages must stay free of sensitive material.
 */
object ObsidianLog {

    @Volatile
    private var verboseEnabled: Boolean = false

    fun init(context: Context) {
        verboseEnabled = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }

    fun d(tag: String, message: String) {
        if (verboseEnabled) Log.d(tag, message)
    }

    fun i(tag: String, message: String) {
        val safeMsg = redactSensitiveMediaUris(message)
        if (verboseEnabled) Log.i(tag, safeMsg)
        AppDiagnosticManager.recordEvent("INFO", tag, safeMsg)
    }

    private val lastNetworkLogMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    internal fun isTransientNetworkError(error: Throwable?): Boolean {
        if (error == null) return false
        val queue = ArrayDeque<Throwable>()
        val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Throwable, Boolean>())
        queue.add(error)
        var inspected = 0
        while (queue.isNotEmpty() && inspected < 16) {
            val cur = queue.removeFirst()
            if (!seen.add(cur)) continue
            inspected++
            if (cur is java.net.UnknownHostException ||
                cur is java.net.ConnectException ||
                cur is java.net.SocketTimeoutException ||
                cur is java.net.SocketException ||
                cur is java.io.InterruptedIOException
            ) {
                return true
            }
            val msg = cur.message.orEmpty()
            if (msg.contains("ENETUNREACH", ignoreCase = true) ||
                msg.contains("ECONNREFUSED", ignoreCase = true) ||
                msg.contains("ECONNRESET", ignoreCase = true) ||
                msg.contains("Unable to resolve host", ignoreCase = true) ||
                msg.contains("Failed to connect to", ignoreCase = true) ||
                msg.contains("timeout", ignoreCase = true)
            ) {
                return true
            }
            cur.cause?.let { queue.addLast(it) }
            cur.suppressedExceptions?.forEach { sup -> queue.addLast(sup) }
        }
        return false
    }

    private fun isThrottledNetworkLog(tag: String, message: String, error: Throwable?): Boolean {
        val isNet = isTransientNetworkError(error) ||
            message.contains("DNS lookup failed", ignoreCase = true)
        if (!isNet) return false
        val key = "$tag|$message|${error?.javaClass?.simpleName}:${error?.message.orEmpty()}"
        val now = System.currentTimeMillis()
        val prev = lastNetworkLogMs[key]
        if (prev != null && (now - prev) < AppDiagnosticManager.NETWORK_EVENT_COOLDOWN_MS) {
            return true
        }
        if (lastNetworkLogMs.size >= 64) lastNetworkLogMs.clear()
        lastNetworkLogMs[key] = now
        return false
    }

    fun w(tag: String, message: String, error: Throwable? = null) {
        val safeMsg = redactSensitiveMediaUris(message)
        val compactNetwork = error != null && isTransientNetworkError(error)
        val emittedMsg = if (compactNetwork) "$safeMsg (${describe(error!!)})" else safeMsg
        if (!isThrottledNetworkLog(tag, safeMsg, error)) {
            safeLog {
                if (compactNetwork) Log.w(tag, emittedMsg) else Log.w(tag, safeMsg, error)
            }
        }
        AppDiagnosticManager.recordEvent("WARN", tag, emittedMsg, if (compactNetwork) null else error)
    }

    fun e(tag: String, message: String, error: Throwable? = null) {
        val safeMsg = redactSensitiveMediaUris(message)
        val compactNetwork = error != null && isTransientNetworkError(error)
        val emittedMsg = if (compactNetwork) "$safeMsg (${describe(error!!)})" else safeMsg
        if (!isThrottledNetworkLog(tag, safeMsg, error)) {
            safeLog {
                if (compactNetwork) Log.e(tag, emittedMsg) else Log.e(tag, safeMsg, error)
            }
        }
        AppDiagnosticManager.recordEvent("ERROR", tag, emittedMsg, if (compactNetwork) null else error)
    }

    private inline fun safeLog(block: () -> Unit) {
        try {
            block()
        } catch (e: RuntimeException) {
            if (e.message?.contains("not mocked") != true) throw e
        }
    }

    /** Compact, safe description of a throwable for logs (class + message, no stack). */
    fun describe(error: Throwable): String =
        "${error.javaClass.simpleName}: ${error.message ?: "no message"}"
}
