package com.varun.obsidian.core.updater

import android.Manifest
import android.app.NotificationChannel
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.google.gson.Gson
import kotlinx.coroutines.ensureActive
import com.varun.obsidian.R
import com.varun.obsidian.core.utils.ObsidianLog
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton

data class ChangelogItem(
    val title: String,
    val description: String? = null
)

internal fun Gson.parseUpdateInfo(json: String): UpdateInfo {
    // Gson may bypass Kotlin constructor defaults for missing or null JSON fields.
    val info = requireNotNull(fromJson(json, UpdateInfo::class.java))
    require(info.versionCode > 0 && !info.versionName.isNullOrBlank() && !info.downloadUrl.isNullOrBlank())
    return info.copy(
        releaseNotes = info.releaseNotes.orEmpty(),
        changelog = info.changelog?.filterNotNull()?.filter { !it.title.isNullOrBlank() }
    )
}

data class UpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val releaseNotes: String? = "",
    val downloadUrl: String,
    val sha256: String? = null,
    val bannerUrl: String? = null,
    val size: String? = null,
    val releaseDate: String? = null,
    val changelog: List<ChangelogItem>? = null,
    val additionalNotes: String? = null
)

fun parseReleaseNotesToChangelog(notes: String?): List<ChangelogItem> {
    if (notes.isNullOrBlank()) return emptyList()
    val lines = notes.lines().map { it.trim() }.filter { it.isNotEmpty() }
    val items = mutableListOf<ChangelogItem>()

    var currentTitle: String? = null
    val currentDesc = StringBuilder()

    fun flush() {
        if (currentTitle != null) {
            items.add(ChangelogItem(currentTitle!!, currentDesc.toString().trim().ifEmpty { null }))
            currentDesc.clear()
            currentTitle = null
        }
    }

    for (line in lines) {
        if (line.startsWith("#")) {
            flush()
            currentTitle = line.trimStart('#').trim()
        } else if (line.contains(":") && (line.startsWith("•") || line.startsWith("-") || !line.contains("\n"))) {
            flush()
            val colonIdx = line.indexOf(":")
            val titlePart = line.substring(0, colonIdx).removePrefix("•").removePrefix("-").trim()
            val descPart = line.substring(colonIdx + 1).trim()
            items.add(ChangelogItem(titlePart, descPart.ifEmpty { null }))
        } else if (line.startsWith("•") || line.startsWith("-")) {
            flush()
            currentTitle = line.removePrefix("•").removePrefix("-").trim()
        } else {
            if (currentTitle != null) {
                if (currentDesc.isNotEmpty()) currentDesc.append("\n")
                currentDesc.append(line)
            } else {
                if (line.contains(":")) {
                    val colonIdx = line.indexOf(":")
                    val titlePart = line.substring(0, colonIdx).trim()
                    val descPart = line.substring(colonIdx + 1).trim()
                    items.add(ChangelogItem(titlePart, descPart.ifEmpty { null }))
                } else {
                    items.add(ChangelogItem(line, null))
                }
            }
        }
    }
    flush()
    return items
}

sealed class UpdateState {
    object Idle : UpdateState()
    data class UpdateAvailable(val info: UpdateInfo) : UpdateState()
    data class Downloading(val progress: Float) : UpdateState() // 0.0 to 1.0
    data class Downloaded(val info: UpdateInfo, val file: File) : UpdateState()
    data class Error(val message: String) : UpdateState()
}

sealed class CheckResult {
    object UpToDate : CheckResult()
    data class UpdateFound(val info: UpdateInfo) : CheckResult()
    data class Error(val message: String) : CheckResult()
}

@Singleton
class UpdateManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val okHttpClient: OkHttpClient,
    val bannerManager: UpdateBannerManager
) {
    companion object {
        private const val PREFS_NAME = "obsidian_updater_prefs"
        private const val KEY_CACHED_UPDATE_INFO = "cached_update_info_json"
        private const val KEY_DOWNLOADED_APK_VERSION_CODE = "downloaded_apk_version_code"
        private const val KEY_DOWNLOADED_APK_SHA256 = "downloaded_apk_sha256"
    }

    private val gson = Gson()
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val UPDATE_JSON_URL = "https://raw.githubusercontent.com/Varun7009/Obsidian-Music/main/update.json"

    private val _updateState = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val updateState: StateFlow<UpdateState> = _updateState.asStateFlow()

    private val _latestInfo = MutableStateFlow<UpdateInfo?>(null)
    val latestInfo: StateFlow<UpdateInfo?> = _latestInfo.asStateFlow()

    private val _isChecking = MutableStateFlow(false)
    val isChecking: StateFlow<Boolean> = _isChecking.asStateFlow()

    fun getDownloadedApkFile(): File {
        // Internal storage: other apps must not be able to swap the APK after it is verified.
        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        return File(updatesDir, "update.apk")
    }

    fun isDownloadedApkReady(targetVersionCode: Int, expectedSha: String? = null): Boolean {
        val apkFile = getDownloadedApkFile()
        if (!apkFile.exists() || apkFile.length() <= 0) return false
        val recordedCode = prefs.getInt(KEY_DOWNLOADED_APK_VERSION_CODE, -1)
        if (recordedCode != targetVersionCode) return false
        val requiredSha = UpdateVerification.normalizeSha256(expectedSha) ?: return false
        val actualSha = sha256OfFile(apkFile) ?: return false
        if (actualSha != requiredSha) {
            apkFile.delete()
            return false
        }
        return true
    }

    fun cleanupInstalledApk(currentVersionCode: Int) {
        try {
            // Older versions staged the APK in external cache.
            context.externalCacheDir?.let { File(it, "update.apk").delete() }
            val downloadedCode = prefs.getInt(KEY_DOWNLOADED_APK_VERSION_CODE, -1)
            if (downloadedCode != -1 && currentVersionCode >= downloadedCode) {
                val apkFile = getDownloadedApkFile()
                if (apkFile.exists()) {
                    apkFile.delete()
                    ObsidianLog.d("UpdateManager", "Cleaned up downloaded update.apk for installed version $currentVersionCode")
                }
                prefs.edit()
                    .remove(KEY_DOWNLOADED_APK_VERSION_CODE)
                    .remove(KEY_DOWNLOADED_APK_SHA256)
                    .apply()
            }
        } catch (e: Exception) {
            ObsidianLog.w("UpdateManager", "Failed to clean up installed APK: ${e.message}")
        }
    }

    init {
        try {
            val cachedJson = prefs.getString(KEY_CACHED_UPDATE_INFO, null)
            if (!cachedJson.isNullOrBlank()) {
                val parsed = gson.parseUpdateInfo(cachedJson)
                _latestInfo.value = parsed
                val apkFile = getDownloadedApkFile()
                if (isDownloadedApkReady(parsed.versionCode, parsed.sha256)) {
                    _updateState.value = UpdateState.Downloaded(parsed, apkFile)
                }
            }
        } catch (_: Exception) {}
    }

    fun resetState() {
        _updateState.value = UpdateState.Idle
    }

    suspend fun checkForUpdates(
        currentVersionCode: Int,
        postNotificationOnFound: Boolean = true
    ): CheckResult = withContext(Dispatchers.IO) {
        _isChecking.value = true
        // Automatically purge leftover update.apk if app was upgraded
        cleanupInstalledApk(currentVersionCode)

        try {
            // Background banner sync
            bannerManager.syncBanner()

            val cacheBustedJsonUrl = if (UPDATE_JSON_URL.contains("?")) {
                "$UPDATE_JSON_URL&_t=${System.currentTimeMillis()}"
            } else {
                "$UPDATE_JSON_URL?_t=${System.currentTimeMillis()}"
            }

            val request = Request.Builder()
                .url(cacheBustedJsonUrl)
                .cacheControl(okhttp3.CacheControl.Builder().noCache().noStore().build())
                .header("Cache-Control", "no-cache, no-store")
                .header("Pragma", "no-cache")
                .build()
            val (isSuccess, body) = okHttpClient.newCall(request).execute().use { response ->
                response.isSuccessful to response.body?.string()
            }

            if (isSuccess && !body.isNullOrBlank()) {
                val updateInfo = gson.parseUpdateInfo(body)

                // Persist latest update info to memory and disk for offline & up-to-date display
                _latestInfo.value = updateInfo
                try {
                    prefs.edit().putString(KEY_CACHED_UPDATE_INFO, body).apply()
                } catch (_: Exception) {}

                // Sync new banner URL if defined in update.json
                if (!updateInfo.bannerUrl.isNullOrBlank()) {
                    bannerManager.syncBanner(updateInfo.bannerUrl)
                }

                if (updateInfo.versionCode > currentVersionCode) {
                    val apkFile = getDownloadedApkFile()
                    if (isDownloadedApkReady(updateInfo.versionCode, updateInfo.sha256)) {
                        _updateState.value = UpdateState.Downloaded(updateInfo, apkFile)
                    } else {
                        _updateState.value = UpdateState.UpdateAvailable(updateInfo)
                    }
                    if (postNotificationOnFound) {
                        showUpdateNotification(updateInfo)
                    }
                    _isChecking.value = false
                    return@withContext CheckResult.UpdateFound(updateInfo)
                } else {
                    cleanupInstalledApk(currentVersionCode)
                    _updateState.value = UpdateState.Idle
                    _isChecking.value = false
                    return@withContext CheckResult.UpToDate
                }
            } else {
                _isChecking.value = false
                return@withContext CheckResult.Error("Unable to fetch update info")
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ObsidianLog.w("UpdateManager", "Update check failed: ${ObsidianLog.describe(e)}")
            _isChecking.value = false
            return@withContext CheckResult.Error(e.message ?: "Network error")
        }
    }

    suspend fun downloadAndInstallUpdate(updateInfo: UpdateInfo) {
        withContext(Dispatchers.IO) {
            try {
                if (!UpdateVerification.isTrustedDownloadUrl(updateInfo.downloadUrl)) {
                    _updateState.value = UpdateState.Error("Update is not from the official release page")
                    return@withContext
                }
                val expectedSha = UpdateVerification.normalizeSha256(updateInfo.sha256)
                if (expectedSha == null) {
                    _updateState.value = UpdateState.Error("Update is missing a valid checksum")
                    return@withContext
                }
                _updateState.value = UpdateState.Downloading(0f)

                val request = Request.Builder().url(updateInfo.downloadUrl).build()
                val apkFile = getDownloadedApkFile()
                val stage = File.createTempFile("obsidian-update-", ".apk", apkFile.parentFile)
                try {
                    val call = okHttpClient.newCall(request)
                    // The catalog deadline is too short for an APK on slower mobile connections.
                    call.timeout().timeout(10, java.util.concurrent.TimeUnit.MINUTES)
                    call.execute().use { response ->
                        val body = response.body
                        if (response.code != 200 || body == null) {
                            _updateState.value = UpdateState.Error("Failed to start download")
                            return@withContext
                        }
                        val expectedLength = body.contentLength()
                        var copied = 0L
                        var lastPercent = -1
                        FileOutputStream(stage).use { output ->
                            val input = body.byteStream()
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                                copied += count
                                if (expectedLength > 0) {
                                    val percent = (100L * copied / expectedLength).toInt()
                                    if (percent != lastPercent) {
                                        _updateState.value = UpdateState.Downloading(percent / 100f)
                                        lastPercent = percent
                                    }
                                }
                            }
                        }
                        check(copied > 0L && (expectedLength < 0L || copied == expectedLength))
                    }
                    if (sha256OfFile(stage) != expectedSha) {
                        _updateState.value = UpdateState.Error("Update file failed integrity verification")
                        return@withContext
                    }
                    // GET_SIGNATURES is used for both packages because GET_SIGNING_CERTIFICATES needs API 28
                    // and is unreliable for archives there. Android's installer still makes the final check.
                    @Suppress("DEPRECATION", "PackageManagerGetSignatures")
                    val archive = context.packageManager.getPackageArchiveInfo(
                        stage.absolutePath,
                        PackageManager.GET_SIGNATURES
                    )
                    check(archive != null && archive.packageName == context.packageName &&
                        androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(archive) == updateInfo.versionCode.toLong())
                    @Suppress("DEPRECATION", "PackageManagerGetSignatures")
                    val installed = context.packageManager.getPackageInfo(
                        context.packageName,
                        PackageManager.GET_SIGNATURES
                    )
                    if (!UpdateVerification.signersMatch(signerDigests(installed), signerDigests(archive))) {
                        _updateState.value = UpdateState.Error("Update signature does not match the installed app")
                        return@withContext
                    }
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    check(stage.renameTo(apkFile))
                } finally {
                    stage.delete()
                }

                // Persist downloaded APK version and SHA for cross-navigation and cross-session persistence
                prefs.edit()
                    .putInt(KEY_DOWNLOADED_APK_VERSION_CODE, updateInfo.versionCode)
                    .putString(KEY_DOWNLOADED_APK_SHA256, expectedSha)
                    .apply()

                _updateState.value = UpdateState.Downloaded(updateInfo, apkFile)
                installApk(apkFile)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                ObsidianLog.w("UpdateManager", "Download failed: ${ObsidianLog.describe(e)}")
                _updateState.value = UpdateState.Error("Download failed")
            }
        }
    }

    fun installDownloadedApk() {
        val ready = _updateState.value as? UpdateState.Downloaded ?: return
        installApk(ready.file)
    }

    private fun signerDigests(info: android.content.pm.PackageInfo): Set<String> {
        @Suppress("DEPRECATION")
        val signatures = info.signatures ?: return emptySet()
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        return signatures.mapNotNull { signature ->
            signature?.let { digest.digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) } }
        }.toSet()
    }

    private fun sha256OfFile(file: File): String? {
        return try {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                var read: Int
                while (input.read(buffer).also { read = it } != -1) {
                    digest.update(buffer, 0, read)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        } catch (e: Exception) {
            ObsidianLog.w("UpdateManager", "Checksum computation failed: ${ObsidianLog.describe(e)}")
            null
        }
    }

    fun installApk(apkFile: File) {
        try {
            if (!apkFile.exists() || apkFile.length() <= 0) {
                ObsidianLog.w("UpdateManager", "Cannot install: APK file does not exist or is empty")
                return
            }

            // Android 8.0+ (API 26+) unknown sources install permission check
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
                val manageIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                try {
                    context.startActivity(manageIntent)
                } catch (e: Exception) {
                    try {
                        context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                        })
                    } catch (_: Exception) {}
                }
                return
            }

            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )

            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            ObsidianLog.w("UpdateManager", "Installer launch failed: ${ObsidianLog.describe(e)}")
            _updateState.value = UpdateState.Error("Installer launch failed: ${e.message}")
        }
    }

    private fun showUpdateNotification(updateInfo: UpdateInfo) {
        val channelId = "OBSIDIAN_UPDATES"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "App Updates",
                android.app.NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Notifications when a new Obsidian release is available"
            }
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager
            nm?.createNotificationChannel(channel)
        }

        val intent = Intent(context, com.varun.obsidian.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("open_update", true)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            2001,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val bodyText = "Obsidian V${updateInfo.versionName} is ready to install. Tap to update."
        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Update Available")
            .setContentText(bodyText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(updateInfo.releaseNotes.orEmpty().ifBlank { bodyText }))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)

        val canPostNotification = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (canPostNotification) {
            try {
                NotificationManagerCompat.from(context).notify(2001, builder.build())
            } catch (e: Exception) {
                ObsidianLog.w("UpdateManager", "Notification failed: ${ObsidianLog.describe(e)}")
            }
        }
    }
}
