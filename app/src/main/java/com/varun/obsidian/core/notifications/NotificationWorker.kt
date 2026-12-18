package com.varun.obsidian.core.notifications

import android.app.NotificationChannel
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.varun.obsidian.R

class NotificationWorker(
    private val context: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(context, workerParams) {

    override suspend fun getForegroundInfo(): androidx.work.ForegroundInfo {
        val channelId = "obsidian_sync"
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val manager = applicationContext.getSystemService(android.app.NotificationManager::class.java)
            if (manager != null && manager.getNotificationChannel(channelId) == null) {
                manager.createNotificationChannel(
                    NotificationChannel(channelId, "Background sync", android.app.NotificationManager.IMPORTANCE_LOW)
                )
            }
        }
        val notification = NotificationCompat.Builder(applicationContext, channelId)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(applicationContext.getString(R.string.app_name))
            .setSilent(true)
            .setOngoing(true)
            .build()
        return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            androidx.work.ForegroundInfo(
                id.hashCode() or 1,
                notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            androidx.work.ForegroundInfo(id.hashCode() or 1, notification)
        }
    }

    override suspend fun doWork(): Result {
        try {
            NotificationManager.syncNotifications(context)
            return Result.success()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            com.varun.obsidian.core.utils.ObsidianLog.w("Obsidian", "Operation failed", e)
            return Result.retry()
        }
    }
}
