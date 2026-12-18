package com.varun.obsidian.core.utils

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ProcessExitSummary(
    val timestamp: Long,
    val dateFormatted: String,
    val reasonCode: Int,
    val reasonLabel: String,
    val pid: Int,
    val processName: String,
    val status: Int,
    val description: String?,
    val pssKb: Long,
    val rssKb: Long,
    val traceExcerpt: String?,
)

data class CrashReport(
    val timestamp: Long,
    val dateFormatted: String,
    val threadName: String,
    val exceptionClass: String,
    val message: String?,
    val originFile: String?,
    val originMethod: String?,
    val originLine: Int?,
    val stackTrace: String,
    val cause: String?
)

object ObsidianCrashHandler {
    private const val TAG = "ObsidianCrashHandler"
    private const val CRASH_DIR = "crashes"
    private const val LAST_CRASH_FILE = "last_crash.json"
    private const val CRASH_HISTORY_FILE = "recent_crash_timestamps.txt"
    const val CRASH_REPORT_TTL_MS = 48L * 60L * 60L * 1000L
    const val CRASH_LOOP_WINDOW_MS = 120_000L
    const val CRASH_LOOP_THRESHOLD = 3

    internal fun countRecentCrashesInWindow(
        timestampsMs: List<Long>,
        nowMs: Long,
        windowMs: Long = CRASH_LOOP_WINDOW_MS
    ): List<Long> = timestampsMs.filter { ts -> ts > 0L && (nowMs - ts) in 0L..windowMs }

    internal fun isInCrashLoop(timestampsMs: List<Long>, nowMs: Long): Boolean =
        countRecentCrashesInWindow(timestampsMs, nowMs).size >= CRASH_LOOP_THRESHOLD

    internal fun isCrashReportExpired(
        report: CrashReport,
        nowMs: Long,
        maxAgeMs: Long = CRASH_REPORT_TTL_MS
    ): Boolean {
        if (report.timestamp <= 0L) return true
        return (nowMs - report.timestamp) > maxAgeMs
    }

    // Mirrors ApplicationExitInfo reason codes (API 30+) cleanly on pure-JVM tests.
    private const val EXIT_REASON_LOW_MEMORY = 3
    private const val EXIT_REASON_CRASH = 4
    private const val EXIT_REASON_CRASH_NATIVE = 5
    private const val EXIT_REASON_ANR = 6
    private const val EXIT_REASON_INIT_FAILURE = 7
    private const val EXIT_REASON_EXCESSIVE_RESOURCES = 9
    private const val EXIT_REASON_FREEZER = 14

    internal fun isReportableExitReason(reason: Int): Boolean = when (reason) {
        EXIT_REASON_LOW_MEMORY,
        EXIT_REASON_CRASH,
        EXIT_REASON_CRASH_NATIVE,
        EXIT_REASON_ANR,
        EXIT_REASON_INIT_FAILURE,
        EXIT_REASON_EXCESSIVE_RESOURCES,
        EXIT_REASON_FREEZER -> true
        else -> false
    }

    internal fun formatExitReasonLabel(reason: Int, status: Int): String {
        val base = when (reason) {
            EXIT_REASON_CRASH_NATIVE -> "Native Crash (SIGSEGV/SIGABRT)"
            EXIT_REASON_CRASH -> "Unhandled Exception Crash"
            EXIT_REASON_ANR -> "ANR (Application Not Responding)"
            EXIT_REASON_LOW_MEMORY -> "Low Memory Kill (LMK)"
            EXIT_REASON_INIT_FAILURE -> "Initialization Failure"
            EXIT_REASON_EXCESSIVE_RESOURCES -> "Excessive Resource Kill"
            EXIT_REASON_FREEZER -> "App Freezer Kill"
            else -> "Abnormal Exit ($reason)"
        }
        return if (reason == EXIT_REASON_CRASH_NATIVE && status > 0) "$base [signal $status]" else base
    }

    internal fun summarizeTraceText(raw: String, maxChars: Int = 2_400, maxLines: Int = 45): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val kept = trimmed.lineSequence().take(maxLines).joinToString("\n")
        return if (kept.length <= maxChars) kept else kept.take(maxChars) + "\n... (truncated)"
    }

    private val gson: Gson = GsonBuilder().setPrettyPrinting().create()
    private var defaultHandler: Thread.UncaughtExceptionHandler? = null
    private var initialized = false

    fun install(context: Context) {
        if (initialized) return
        initialized = true

        defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        val appContext = context.applicationContext

        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                recordCrash(appContext, thread, throwable)
            } catch (e: Exception) {
                android.util.Log.e(TAG, "Failed to record crash dump", e)
            } finally {
                defaultHandler?.uncaughtException(thread, throwable)
            }
        }
    }

    private fun recordCrash(context: Context, thread: Thread, throwable: Throwable) {
        val stackTraceElements = throwable.stackTrace
        val topElement = stackTraceElements.firstOrNull { elem ->
            elem.className.startsWith("com.varun.obsidian")
        } ?: stackTraceElements.firstOrNull()

        val fullTrace = java.io.StringWriter().also { sw ->
            java.io.PrintWriter(sw).use { pw ->
                throwable.printStackTrace(pw)
            }
        }.toString()

        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        val now = System.currentTimeMillis()

        val report = CrashReport(
            timestamp = now,
            dateFormatted = sdf.format(Date(now)),
            threadName = thread.name,
            exceptionClass = throwable.javaClass.name,
            message = throwable.message,
            originFile = topElement?.fileName,
            originMethod = topElement?.let { "${it.className}.${it.methodName}" },
            originLine = topElement?.lineNumber,
            stackTrace = fullTrace,
            cause = throwable.cause?.let { "${it.javaClass.name}: ${it.message}" }
        )

        val dir = File(context.filesDir, CRASH_DIR).apply { mkdirs() }
        val lastCrashFile = File(dir, LAST_CRASH_FILE)
        lastCrashFile.writeText(gson.toJson(report))

        val historyFile = File(dir, CRASH_HISTORY_FILE)
        val existingTs = if (historyFile.exists()) {
            historyFile.readLines().mapNotNull { it.trim().toLongOrNull() }
        } else emptyList()
        val recent = countRecentCrashesInWindow(existingTs + now, now)
        historyFile.writeText(recent.joinToString("\n"))
    }

    fun isInRecentCrashLoop(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        return try {
            val historyFile = File(File(context.filesDir, CRASH_DIR), CRASH_HISTORY_FILE)
            val raw = if (historyFile.exists()) {
                historyFile.readLines().mapNotNull { it.trim().toLongOrNull() }
            } else {
                emptyList()
            }
            val recent = countRecentCrashesInWindow(raw, nowMs)
            if (historyFile.exists() && recent.size != raw.size) {
                if (recent.isEmpty()) historyFile.delete() else historyFile.writeText(recent.joinToString("\n"))
            }
            val nativeOrInitExits = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching {
                    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                    am?.getHistoricalProcessExitReasons(context.packageName, 0, 8)
                        ?.filter {
                            (it.reason == EXIT_REASON_CRASH_NATIVE ||
                                it.reason == EXIT_REASON_CRASH ||
                                it.reason == EXIT_REASON_INIT_FAILURE) &&
                                (nowMs - it.timestamp) in 0L..CRASH_LOOP_WINDOW_MS
                        }
                        ?.map { it.timestamp }
                        .orEmpty()
                }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            val combined = (recent + nativeOrInitExits)
                .sorted()
                .fold(mutableListOf<Long>()) { acc, ts ->
                    if (acc.isEmpty() || ts - acc.last() > 1_500L) acc.add(ts)
                    acc
                }
            combined.size >= CRASH_LOOP_THRESHOLD
        } catch (_: Exception) {
            false
        }
    }

    @JvmOverloads
    fun getLastAbnormalProcessExit(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = CRASH_REPORT_TTL_MS,
    ): ProcessExitSummary? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return null
            val info = am.getHistoricalProcessExitReasons(context.packageName, 0, 12)
                .firstOrNull { entry ->
                    isReportableExitReason(entry.reason) &&
                        entry.timestamp > 0L &&
                        (nowMs - entry.timestamp) in 0L..maxAgeMs
                } ?: return null
            val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
            val trace = runCatching {
                info.traceInputStream?.bufferedReader()?.use { reader ->
                    summarizeTraceText(reader.readText())
                }
            }.getOrNull()
            ProcessExitSummary(
                timestamp = info.timestamp,
                dateFormatted = sdf.format(Date(info.timestamp)),
                reasonCode = info.reason,
                reasonLabel = formatExitReasonLabel(info.reason, info.status),
                pid = info.pid,
                processName = info.processName.orEmpty(),
                status = info.status,
                description = info.description?.takeIf { it.isNotBlank() },
                pssKb = info.pss,
                rssKb = info.rss,
                traceExcerpt = trace,
            )
        }.getOrNull()
    }

    @JvmOverloads
    fun getLastCrashReport(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = CRASH_REPORT_TTL_MS
    ): CrashReport? {
        return try {
            val dir = File(context.filesDir, CRASH_DIR)
            val file = File(dir, LAST_CRASH_FILE)
            if (!file.exists() || file.length() <= 0) return null
            val report = gson.fromJson(file.readText(), CrashReport::class.java) ?: return null
            if (isCrashReportExpired(report, nowMs, maxAgeMs)) {
                file.delete()
                null
            } else {
                report
            }
        } catch (e: Exception) {
            null
        }
    }

    fun clearLastCrashReport(context: Context) {
        try {
            val dir = File(context.filesDir, CRASH_DIR)
            val file = File(dir, LAST_CRASH_FILE)
            if (file.exists()) file.delete()
        } catch (e: Exception) {
            // Ignored
        }
    }
}
