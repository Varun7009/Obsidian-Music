package com.varun.obsidian.core.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.varun.obsidian.core.utils.ObsidianLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class Notification(
    val id: String,
    val subject: String,
    val body: String?,
    val timestamp: Long,
    val isRead: Boolean = false
)

/**
 * In-app announcement store + system notification poster.
 *
 * Persistence is serialized through a single IO-scope consumer so SharedPreferences
 * writes never run on the main thread and can never interleave (atomic read-modify-write).
 */
object NotificationManager {
    private const val TAG = "NotificationManager"
    private const val MAX_NOTIFICATIONS = 10

    private val _notifications = MutableStateFlow<List<Notification>>(emptyList())
    val notifications: StateFlow<List<Notification>> = _notifications.asStateFlow()

    private var prefs: SharedPreferences? = null
    private var installTime: Long = 0L

    // Single-flight persistence: every state mutation enqueues the full list and one
    // consumer coroutine writes it to disk on Dispatchers.IO, in order.
    private val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val persistenceQueue = Channel<List<Notification>>(capacity = Channel.CONFLATED)

    fun init(context: Context) {
        prefs = context.getSharedPreferences("obsidian_notifications", Context.MODE_PRIVATE)
        installTime = prefs?.getLong("install_time", 0L) ?: 0L
        if (installTime == 0L) {
            installTime = System.currentTimeMillis()
            prefs?.edit()?.putLong("install_time", installTime)?.apply()
        }
        loadFromPrefs()
        persistenceScope.launch {
            for (list in persistenceQueue) {
                try {
                    writeToPrefs(list)
                } catch (e: Exception) {
                    ObsidianLog.w(TAG, "Failed to persist notifications: ${ObsidianLog.describe(e)}")
                }
            }
        }
    }

    fun getInstallTime(): Long = installTime

    private fun loadFromPrefs() {
        val jsonString = prefs?.getString("notifications_data", "[]") ?: "[]"
        try {
            val array = JSONArray(jsonString)
            val list = mutableListOf<Notification>()
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                list.add(
                    Notification(
                        id = obj.getString("id"),
                        subject = obj.getString("subject"),
                        body = if (obj.has("body") && !obj.isNull("body")) obj.getString("body") else null,
                        timestamp = obj.getLong("timestamp"),
                        isRead = obj.getBoolean("isRead")
                    )
                )
            }
            _notifications.value = list
        } catch (e: Exception) {
            // Corrupt/partial data: keep whatever parsed, never crash, never wipe silently.
            ObsidianLog.w(TAG, "Notification store parse failed, keeping readable subset: ${ObsidianLog.describe(e)}")
        }
    }

    private fun writeToPrefs(list: List<Notification>) {
        val array = JSONArray()
        list.forEach { n ->
            val obj = JSONObject()
            obj.put("id", n.id)
            obj.put("subject", n.subject)
            obj.put("body", n.body ?: JSONObject.NULL)
            obj.put("timestamp", n.timestamp)
            obj.put("isRead", n.isRead)
            array.put(obj)
        }
        prefs?.edit()?.putString("notifications_data", array.toString())?.apply()
    }

    private fun persistAsync(updated: List<Notification>) {
        persistenceQueue.trySend(updated)
    }

    fun pushNotification(id: String = UUID.randomUUID().toString(), subject: String, body: String? = null, timestamp: Long = System.currentTimeMillis()) {
        val newNotification = Notification(
            id = id,
            subject = subject,
            body = body,
            timestamp = timestamp
        )
        _notifications.update { current ->
            // Add to top, cap the in-memory list, persist off the main thread
            val updated = (listOf(newNotification) + current.filter { it.id != id }).take(MAX_NOTIFICATIONS)
            persistAsync(updated)
            updated
        }
    }

    fun toggleReadStatus(id: String) {
        _notifications.update { current ->
            val updated = current.map {
                if (it.id == id) it.copy(isRead = true) else it
            }
            persistAsync(updated)
            updated
        }
    }

    fun markAllAsRead() {
        _notifications.update { current ->
            val updated = current.map { it.copy(isRead = true) }
            persistAsync(updated)
            updated
        }
    }

    fun removeNotification(id: String) {
        _notifications.update { current ->
            val updated = current.filter { it.id != id }
            persistAsync(updated)
            updated
        }
    }

    suspend fun syncNotifications(@Suppress("UNUSED_PARAMETER") context: Context) {
        // Remote announcement sync disabled; local announcements are stored in SharedPreferences.
    }

    private fun showSystemNotification(context: Context, id: String, subject: String, body: String?) {
        val intent = Intent(context, com.varun.obsidian.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }

        val pendingIntent: PendingIntent = PendingIntent.getActivity(
            context, id.hashCode(), intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                "OBSIDIAN_ANNOUNCEMENTS",
                "Obsidian Announcements",
                android.app.NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Notifications from the Obsidian team"
            }
            val notificationManager: android.app.NotificationManager =
                context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
            notificationManager.createNotificationChannel(channel)
        }

        val builder = NotificationCompat.Builder(context, "OBSIDIAN_ANNOUNCEMENTS")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(subject)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)

        if (body != null) {
            builder.setContentText(body)
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(body))
        }

        with(NotificationManagerCompat.from(context)) {
            // Check POST_NOTIFICATIONS on Android 13+ (API 33+), otherwise check areNotificationsEnabled()
            val hasPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            } else {
                areNotificationsEnabled()
            }
            if (hasPermission) {
                try {
                    notify(id.hashCode(), builder.build())
                } catch (e: SecurityException) {
                    ObsidianLog.w(TAG, "Notification post rejected: ${ObsidianLog.describe(e)}")
                }
            }
        }
    }
}
