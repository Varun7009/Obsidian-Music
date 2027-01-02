package com.varun.obsidian.core.data.repository

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.varun.obsidian.core.artwork.ArtworkKey
import com.varun.obsidian.core.data.local.DownloadDao
import com.varun.obsidian.core.data.local.DownloadEntity
import com.varun.obsidian.core.data.local.DownloadState
import com.varun.obsidian.core.data.local.PlaylistDao
import com.varun.obsidian.core.data.local.PlaylistEntity
import com.varun.obsidian.core.data.local.PlaylistTrackEntity
import com.varun.obsidian.core.data.local.UserPreferencesManager
import com.varun.obsidian.core.download.DownloadManager
import com.varun.obsidian.core.utils.ObsidianLog
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

@Singleton
class DownloadRepository @Inject constructor(
    private val downloadDao: DownloadDao,
    private val playlistDao: PlaylistDao,
    @ApplicationContext private val context: Context,
    private val userPreferencesManager: UserPreferencesManager,
    private val downloadManagerProvider: Provider<DownloadManager>
) {
    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val downloadsById = ConcurrentHashMap<String, DownloadEntity>()
    private val artworkByUrlOrKey = ConcurrentHashMap<String, String>()
    private val artworkByTitleArtist = ConcurrentHashMap<String, String>()
    private val artworkByLocalPath = ConcurrentHashMap<String, String>()
    private val folderSyncMutex = Mutex()
    @Volatile
    private var cacheHydrated = false

    init {
        instance = this
        userPreferencesManager.watchConnection(context)
        repoScope.launch {
            hydrateCacheFromDb()
        }
    }

    companion object {
        @Volatile
        var instance: DownloadRepository? = null
            private set

        private fun normalizeArtworkPart(value: String?): String =
            value.orEmpty().trim().replace(Regex("\\s+"), " ").lowercase()

        internal fun normalizeArtworkLookupKey(title: String, artist: String): String {
            val cleanTitle = normalizeArtworkPart(title)
            if (cleanTitle.isEmpty()) return ""
            val cleanArtist = normalizeArtworkPart(artist)
                .takeUnless { it == "<unknown>" || it == "unknown artist" || it == "unknown" }
                .orEmpty()
            return if (cleanArtist.isEmpty()) cleanTitle else "$cleanTitle|$cleanArtist"
        }

        internal fun titleOnlyArtworkLookupKey(title: String): String {
            val cleanTitle = normalizeArtworkPart(title)
            return if (cleanTitle.isEmpty()) "" else "title:$cleanTitle"
        }

        fun resolveLocalArtworkFallback(url: String?): String? {
            if (url.isNullOrBlank()) return null
            if (!url.startsWith("http", ignoreCase = true)) return null
            return instance?.getLocalArtworkUriForUrl(url)
        }
    }

    private suspend fun hydrateCacheFromDb() {
        runCatching {
            val all = downloadDao.getAllDownloadsSync()
            downloadsById.clear()
            artworkByUrlOrKey.clear()
            artworkByTitleArtist.clear()
            artworkByLocalPath.clear()
            all.forEach(::indexEntity)
            cacheHydrated = true
        }
    }

    private suspend fun ensureCacheHydrated() {
        if (!cacheHydrated) {
            hydrateCacheFromDb()
        }
    }

    private fun indexEntity(entity: DownloadEntity) {
        downloadsById[entity.videoId] = entity
        val art = entity.localArtworkPath?.takeIf { it.isNotBlank() } ?: return
        if (entity.thumbnailUrl.isNotBlank()) {
            artworkByUrlOrKey[entity.thumbnailUrl] = art
            ArtworkKey.parse(entity.thumbnailUrl)?.value?.let { key ->
                artworkByUrlOrKey[key] = art
            }
        }
        val path = entity.localFilePath?.takeIf { it.isNotBlank() }
        if (path != null) {
            artworkByLocalPath[path] = art
            artworkByLocalPath[path.removePrefix("file://")] = art
        }
        val exactKey = normalizeArtworkLookupKey(entity.title, entity.artist)
        if (exactKey.isNotEmpty()) {
            artworkByTitleArtist[exactKey] = art
        }
        val titleKey = titleOnlyArtworkLookupKey(entity.title)
        if (titleKey.isNotEmpty()) {
            artworkByTitleArtist.putIfAbsent(titleKey, art)
        }
    }

    private fun unindexEntity(videoId: String) {
        val removed = downloadsById.remove(videoId) ?: return
        val art = removed.localArtworkPath?.takeIf { it.isNotBlank() } ?: return
        if (removed.thumbnailUrl.isNotBlank()) {
            artworkByUrlOrKey.remove(removed.thumbnailUrl, art)
            ArtworkKey.parse(removed.thumbnailUrl)?.value?.let { key ->
                artworkByUrlOrKey.remove(key, art)
            }
        }
        removed.localFilePath?.takeIf { it.isNotBlank() }?.let { path ->
            artworkByLocalPath.remove(path, art)
            artworkByLocalPath.remove(path.removePrefix("file://"), art)
        }
        val exactKey = normalizeArtworkLookupKey(removed.title, removed.artist)
        if (exactKey.isNotEmpty()) {
            artworkByTitleArtist.remove(exactKey, art)
        }
        val titleKey = titleOnlyArtworkLookupKey(removed.title)
        if (titleKey.isNotEmpty()) {
            artworkByTitleArtist.remove(titleKey, art)
        }
    }

    /** Validates that [path] points to an existing, non-empty file or content URI, returning a playable URI string. */
    fun resolveValidLocalUri(path: String?): String? {
        if (path.isNullOrBlank()) return null
        return try {
            if (path.startsWith("content://")) {
                val uri = Uri.parse(path)
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { fd ->
                    if (fd.length > 0 || (fd.length < 0 && fd.createInputStream().use { it.read() >= 0 })) path else null
                }
            } else {
                val file = if (path.startsWith("file:")) File(Uri.parse(path).path ?: return null) else File(path)
                if (file.isFile && file.canRead() && file.length() > 0) Uri.fromFile(file).toString() else null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun getCompletedLocalAudioUri(videoId: String): String? {
        val entity = downloadsById[videoId] ?: return null
        if (entity.status != DownloadState.COMPLETED.name) return null
        return resolveValidLocalUri(entity.localFilePath)
    }

    fun getCompletedLocalArtworkUri(videoId: String): String? {
        val entity = downloadsById[videoId] ?: return null
        if (entity.status != DownloadState.COMPLETED.name) return null
        return resolveValidLocalUri(entity.localArtworkPath)
    }

    fun getLocalArtworkUriForUrl(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val direct = artworkByUrlOrKey[url]
            ?: ArtworkKey.parse(url)?.value?.let { artworkByUrlOrKey[it] }
        return resolveValidLocalUri(direct)
    }

    fun resolveLocalArtworkByMetadata(
        title: String?,
        artist: String?,
        localPath: String? = null
    ): String? {
        if (!localPath.isNullOrBlank()) {
            val pathHit = artworkByLocalPath[localPath]
                ?: artworkByLocalPath[localPath.removePrefix("file://")]
            resolveValidLocalUri(pathHit)?.let { return it }
        }
        val cleanTitle = title.orEmpty().trim()
        if (cleanTitle.isEmpty()) return null
        val exactKey = normalizeArtworkLookupKey(cleanTitle, artist.orEmpty())
        if (exactKey.isNotEmpty()) {
            resolveValidLocalUri(artworkByTitleArtist[exactKey])?.let { return it }
        }
        val titleKey = titleOnlyArtworkLookupKey(cleanTitle)
        if (titleKey.isNotEmpty()) {
            resolveValidLocalUri(artworkByTitleArtist[titleKey])?.let { return it }
        }
        return null
    }

    suspend fun resolveLocalArtworkByMetadataSuspend(
        title: String?,
        artist: String?,
        localPath: String? = null
    ): String? {
        ensureCacheHydrated()
        return resolveLocalArtworkByMetadata(title, artist, localPath)
    }

    fun isNetworkConnected(): Boolean = userPreferencesManager.networkConnectedFlow.value

    internal fun currentDefaultNetworkConnected(): Boolean? = userPreferencesManager.currentDefaultNetworkConnected()

    fun observeNetworkConnected(): Flow<Boolean> = userPreferencesManager.networkConnectedFlow

    fun resolvePreferredArtworkUri(
        mediaId: String?,
        title: String?,
        artist: String?,
        rawArtUri: String?,
        mediaUri: String? = null
    ): String? {
        val localSaved = mediaId?.takeIf { it.isNotBlank() }?.let { getCompletedLocalArtworkUri(it) }
            ?: resolveLocalArtworkByMetadata(title, artist, mediaUri)
        if (!rawArtUri.isNullOrBlank()) {
            return if (rawArtUri.startsWith("http", ignoreCase = true)) {
                if (!isNetworkConnected() && localSaved != null) localSaved else rawArtUri
            } else {
                localSaved ?: rawArtUri
            }
        }
        return localSaved ?: mediaUri?.takeIf {
            it.startsWith("content://", ignoreCase = true) || it.startsWith("file://", ignoreCase = true)
        }
    }

    suspend fun reconcileInterruptedDownloads() {
        runCatching {
            val resetDownloads = downloadDao.resetInterruptedDownloads()
            val resetFolders = playlistDao.resetStuckSyncingDownloadFolders()
            downloadDao.folderIds().forEach { reconcileFolderSyncState(it) }
            hydrateCacheFromDb()
            if (resetDownloads > 0 || resetFolders > 0) {
                ObsidianLog.i("DownloadRepository", "Reconciled $resetDownloads interrupted downloads and $resetFolders syncing folders on startup")
            }
        }.onFailure { e ->
            ObsidianLog.w("DownloadRepository", "Startup download reconciliation failed", e)
        }
    }

    private fun sanitizeFilename(name: String): String {
        return name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().takeUnless { it.isBlank() || it == "." || it == ".." } ?: "Untitled"
    }

    fun getDownloadFolders(): Flow<List<PlaylistEntity>> {
        return playlistDao.getDownloadFolders()
    }

    suspend fun createDownloadFolder(name: String): Long = folderSyncMutex.withLock {
        val cleanName = name.trim()
        if (cleanName.isBlank()) return -1L
        val existing = playlistDao.getDownloadFolderByName(cleanName)
        if (existing != null) {
            ObsidianLog.d("DownloadRepository", "Download folder '$cleanName' already exists (id=${existing.id}), reusing")
            return existing.id
        }
        val folder = PlaylistEntity(
            name = cleanName,
            isDownloadFolder = true
        )
        playlistDao.insertPlaylist(folder)
    }

    suspend fun getOrCreateDownloadFolder(name: String): Long {
        val cleanName = name.trim()
        val existing = playlistDao.getDownloadFolderByName(cleanName)
        if (existing != null) return existing.id
        return createDownloadFolder(cleanName)
    }

    suspend fun getDownloadFolderByName(name: String): PlaylistEntity? {
        return playlistDao.getDownloadFolderByName(name.trim())
    }

    suspend fun canCreateDownloadFolder(name: String): Boolean {
        val clean = name.trim()
        if (clean.isBlank()) return false
        return playlistDao.getDownloadFolderByName(clean) == null
    }

    suspend fun canRenameDownloadFolder(folderId: Long, newName: String): Boolean {
        val clean = newName.trim()
        if (clean.isBlank()) return false
        return playlistDao.getOtherDownloadFolderByName(clean, folderId) == null
    }
    
    data class PendingMediaDelete(
        val videoId: String,
        val uri: Uri,
        val artworkPath: String?,
        val folderName: String,
        val fallbackIntentSender: android.content.IntentSender? = null,
    )

    private sealed interface DeleteAttemptResult {
        data object Deleted : DeleteAttemptResult
        data class NeedsPermission(
            val uri: Uri,
            val fallbackIntentSender: android.content.IntentSender? = null,
        ) : DeleteAttemptResult
        data object Failed : DeleteAttemptResult
    }

    private fun deleteEmptyFolderDirs(cleanPlaylistName: String) {
        if (cleanPlaylistName.isBlank()) return
        // Only remove empty directories. A similarly named file could be the user's original.
        runCatching { File(context.filesDir, "Obsidian Music/$cleanPlaylistName").takeIf { it.isDirectory }?.delete() }
        runCatching {
            File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
                "Obsidian Music/$cleanPlaylistName"
            ).takeIf { it.isDirectory }?.delete()
        }
    }

    suspend fun deleteDownloadFolder(folderId: Long): List<PendingMediaDelete> = withContext(Dispatchers.IO + NonCancellable) {
        val playlist = playlistDao.getPlaylistByIdSync(folderId) ?: return@withContext emptyList()
        check(playlist.isDownloadFolder)
        val cleanPlaylistName = sanitizeFilename(playlist.name)
        val tracks = playlistDao.getTracksForPlaylistSync(folderId)
        val dm = downloadManagerProvider.get()
        val pendingDeletes = mutableListOf<PendingMediaDelete>()

        // Remove the parent first so a late batch cannot attach new entries during cleanup.
        playlistDao.deletePlaylist(folderId)
        for (track in tracks) {
            val id = track.videoId
            if (playlistDao.getTrackUsageInOtherDownloadFolders(id, folderId) > 0) continue
            dm.cancelDownloadAndAwait(id, deleteDbRow = false)
            val download = downloadDao.getDownloadSync(id) ?: continue
            if (playlistDao.getTrackUsageInOtherDownloadFolders(id, folderId) > 0) continue
            when (val result = deleteLocalTargetDetailed(download.localFilePath)) {
                DeleteAttemptResult.Deleted -> {
                    deleteLocalTarget(download.localArtworkPath)
                    downloadDao.deleteDownload(id)
                    unindexEntity(id)
                }
                is DeleteAttemptResult.NeedsPermission -> {
                    ObsidianLog.w("DownloadRepository", "MediaStore delete needs permission for $id")
                    pendingDeletes += PendingMediaDelete(
                        videoId = id,
                        uri = result.uri,
                        artworkPath = download.localArtworkPath,
                        folderName = cleanPlaylistName,
                        fallbackIntentSender = result.fallbackIntentSender,
                    )
                }
                DeleteAttemptResult.Failed -> {
                    // Remove stale DB record only when the backing file is already gone on storage.
                    if (resolveValidLocalUri(download.localFilePath) == null) {
                        deleteLocalTarget(download.localArtworkPath)
                        downloadDao.deleteDownload(id)
                        unindexEntity(id)
                    } else {
                        ObsidianLog.w("DownloadRepository", "Could not remove stored download $id after folder deletion")
                    }
                }
            }
        }
        deleteOwnedCover(context.filesDir, folderId, playlist.customCoverUri)
        dm.invalidateSafFolderCache(cleanPlaylistName)
        deleteEmptyFolderDirs(cleanPlaylistName)
        pendingDeletes
    }

    /**
     * Deletes a single track (or occurrence) from a download folder and removes its backing
     * audio file, artwork, and database record when no other download folder references it.
     */
    suspend fun deleteDownloadFromFolder(
        folderId: Long,
        videoId: String,
        occurrenceId: Long? = null,
    ): List<PendingMediaDelete> = withContext(Dispatchers.IO + NonCancellable) {
        val playlist = playlistDao.getPlaylistByIdSync(folderId)
        val cleanPlaylistName = playlist?.name?.let(::sanitizeFilename).orEmpty()
        playlistDao.removeTrack(folderId, videoId, occurrenceId)
        playlistDao.updateTrackCount(folderId)
        val tops = playlistDao.getTopThumbnailsForPlaylist(folderId)
        playlistDao.updateCoverArtUrl(folderId, if (tops.isEmpty()) null else tops.joinToString(","))

        if (playlist?.isDownloadFolder != true) return@withContext emptyList()
        if (playlistDao.getTrackUsageInOtherDownloadFolders(videoId, folderId) > 0) {
            reconcileFolderSyncState(folderId)
            return@withContext emptyList()
        }
        val dm = downloadManagerProvider.get()
        dm.cancelDownloadAndAwait(videoId, deleteDbRow = false)
        val download = downloadDao.getDownloadSync(videoId)
        val pendingDeletes = mutableListOf<PendingMediaDelete>()
        if (download != null && playlistDao.getTrackUsageInOtherDownloadFolders(videoId, folderId) == 0) {
            when (val result = deleteLocalTargetDetailed(download.localFilePath)) {
                DeleteAttemptResult.Deleted -> {
                    deleteLocalTarget(download.localArtworkPath)
                    downloadDao.deleteDownload(videoId)
                    unindexEntity(videoId)
                }
                is DeleteAttemptResult.NeedsPermission -> {
                    ObsidianLog.w("DownloadRepository", "MediaStore delete needs permission for $videoId")
                    pendingDeletes += PendingMediaDelete(
                        videoId = videoId,
                        uri = result.uri,
                        artworkPath = download.localArtworkPath,
                        folderName = cleanPlaylistName,
                        fallbackIntentSender = result.fallbackIntentSender,
                    )
                }
                DeleteAttemptResult.Failed -> {
                    if (resolveValidLocalUri(download.localFilePath) == null) {
                        deleteLocalTarget(download.localArtworkPath)
                        downloadDao.deleteDownload(videoId)
                        unindexEntity(videoId)
                    } else {
                        ObsidianLog.w("DownloadRepository", "Could not remove stored download $videoId from folder")
                    }
                }
            }
        }
        reconcileFolderSyncState(folderId)
        if (playlistDao.getTracksForPlaylistSync(folderId).isEmpty()) {
            deleteEmptyFolderDirs(cleanPlaylistName)
        }
        pendingDeletes
    }

    /** Completes DB & artwork cleanup after Android's MediaStore delete dialog approves removal. */
    suspend fun finalizePendingDeletes(items: List<PendingMediaDelete>) = withContext(Dispatchers.IO + NonCancellable) {
        val folders = linkedSetOf<String>()
        for (item in items) {
            deleteLocalTarget(item.artworkPath)
            downloadDao.deleteDownload(item.videoId)
            unindexEntity(item.videoId)
            if (item.folderName.isNotBlank()) folders += item.folderName
        }
        folders.forEach(::deleteEmptyFolderDirs)
    }

    /**
     * Renames a download folder on storage (local + SAF) and keeps `downloads.localFilePath`
     * synchronized so subsequent playback and deletion still locate every track.
     */
    suspend fun onDownloadFolderRenamed(folderId: Long, oldName: String, newName: String) = withContext(Dispatchers.IO + NonCancellable) {
        val oldClean = sanitizeFilename(oldName)
        val newClean = sanitizeFilename(newName)
        if (oldClean == newClean) return@withContext
        downloadManagerProvider.get().invalidateSafFolderCache(oldClean)
        downloadManagerProvider.get().invalidateSafFolderCache(newClean)

        val tracks = playlistDao.getTracksForPlaylistSync(folderId)
        val newSafFilesByName = HashMap<String, String>()
        val customTreeUriStr = userPreferencesManager.downloadDirectoryUri
        if (!customTreeUriStr.isNullOrBlank()) {
            runCatching {
                val rootDoc = DocumentFile.fromTreeUri(context, Uri.parse(customTreeUriStr))
                val obsidianDir = rootDoc?.findFile("Obsidian Music")
                val oldSafDir = obsidianDir?.findFile(oldClean)
                if (oldSafDir != null && oldSafDir.exists() && obsidianDir.findFile(newClean) == null) {
                    if (oldSafDir.renameTo(newClean)) {
                        oldSafDir.listFiles().forEach { f ->
                            val name = f.name
                            if (!name.isNullOrBlank()) newSafFilesByName[name] = f.uri.toString()
                        }
                    }
                }
            }.onFailure {
                ObsidianLog.w("DownloadRepository", "SAF folder rename failed ($oldClean -> $newClean): ${it.message}")
            }
        }

        val internalOldDir = File(context.filesDir, "Obsidian Music/$oldClean")
        val internalNewDir = File(context.filesDir, "Obsidian Music/$newClean")
        if (internalOldDir.exists() && !internalNewDir.exists()) {
            internalOldDir.renameTo(internalNewDir)
        }

        for (track in tracks) {
            val dl = downloadDao.getDownloadSync(track.videoId) ?: continue
            val currentPath = dl.localFilePath ?: continue
            val updatedPath = if (currentPath.startsWith("content://media/") && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                runCatching {
                    val values = android.content.ContentValues().apply {
                        put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/Obsidian Music/$newClean/")
                    }
                    context.contentResolver.update(Uri.parse(currentPath), values, null, null)
                }
                currentPath
            } else if (currentPath.startsWith("content://")) {
                val fileName = runCatching {
                    DocumentFile.fromSingleUri(context, Uri.parse(currentPath))?.name
                        ?: Uri.decode(currentPath).substringAfterLast('/')
                }.getOrNull()
                fileName?.let { newSafFilesByName[it] }
            } else {
                val oldPrefix = internalOldDir.absolutePath
                val raw = currentPath.removePrefix("file://")
                if (raw.startsWith(oldPrefix)) {
                    val candidate = internalNewDir.absolutePath + raw.removePrefix(oldPrefix)
                    if (File(candidate).exists()) candidate else null
                } else null
            }
            if (updatedPath != null && updatedPath != currentPath) {
                markCompleted(dl.videoId, updatedPath, dl.localArtworkPath)
            }
        }
    }

    private fun deleteLocalTargetDetailed(path: String?): DeleteAttemptResult {
        if (path.isNullOrBlank()) return DeleteAttemptResult.Deleted
        return try {
            if (path.startsWith("content://")) {
                val uri = Uri.parse(path)
                val isMediaStore = path.startsWith("content://media/")
                if (!isMediaStore) {
                    val deletedByDoc = runCatching { DocumentFile.fromSingleUri(context, uri)?.delete() == true }.getOrDefault(false)
                    if (deletedByDoc) return DeleteAttemptResult.Deleted
                    val deletedByContract = runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }.getOrDefault(false)
                    if (deletedByContract) return DeleteAttemptResult.Deleted
                }
                val deletedByResolver = try {
                    context.contentResolver.delete(uri, null, null) > 0
                } catch (e: SecurityException) {
                    val sender = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                        e is android.app.RecoverableSecurityException
                    ) {
                        e.userAction.actionIntent.intentSender
                    } else null
                    if (isMediaStore) {
                        return DeleteAttemptResult.NeedsPermission(uri, sender)
                    }
                    throw e
                }
                if (deletedByResolver) return DeleteAttemptResult.Deleted
                if (resolveValidLocalUri(path) == null) return DeleteAttemptResult.Deleted
                if (isMediaStore) return DeleteAttemptResult.NeedsPermission(uri, null)
                ObsidianLog.w("DownloadRepository", "Failed to delete SAF document: $path")
                DeleteAttemptResult.Failed
            } else {
                val f = if (path.startsWith("file:")) File(Uri.parse(path).path ?: return DeleteAttemptResult.Failed) else File(path)
                if (!f.exists() || f.delete()) DeleteAttemptResult.Deleted else DeleteAttemptResult.Failed
            }
        } catch (e: Exception) {
            ObsidianLog.w("DownloadRepository", "Delete failed for $path: ${e.message}")
            if (resolveValidLocalUri(path) == null) DeleteAttemptResult.Deleted else DeleteAttemptResult.Failed
        }
    }

    private fun deleteLocalTarget(path: String?): Boolean =
        deleteLocalTargetDetailed(path) is DeleteAttemptResult.Deleted

    fun getAllDownloads(): Flow<List<DownloadEntity>> {
        return downloadDao.getAllDownloads()
    }

    fun getDownload(videoId: String): Flow<DownloadEntity?> {
        return downloadDao.getDownload(videoId)
    }

    suspend fun getDownloadSync(videoId: String): DownloadEntity? {
        return downloadDao.getDownloadSync(videoId)?.also(::indexEntity)
    }

    /** Fast in-memory check whether [videoId] currently has a completed download record. */
    fun hasCachedCompletedDownload(videoId: String): Boolean {
        val entry = downloadsById[videoId] ?: return false
        return entry.status == DownloadState.COMPLETED.name && !entry.localFilePath.isNullOrBlank()
    }

    /** Removes a stale download record whose backing file was deleted externally. */
    suspend fun forgetMissingDownload(videoId: String) = withContext(Dispatchers.IO) {
        unindexEntity(videoId)
        runCatching { downloadDao.deleteDownload(videoId) }
            .onFailure { ObsidianLog.w("DownloadRepository", "Failed to forget missing download $videoId: ${it.message}") }
    }

    suspend fun insertDownload(folderId: Long, download: DownloadEntity) {
        downloadDao.insertDownload(download)
        indexEntity(download)
        downloadDao.beginTransfer(folderId)
    }

    suspend fun updateProgress(videoId: String, progress: Float, status: String) {
        downloadDao.updateProgress(videoId, progress, status)
        downloadsById[videoId]?.let { downloadsById[videoId] = it.copy(progress = progress, status = status) }
    }

    suspend fun markCompleted(videoId: String, path: String, artworkPath: String? = null) {
        downloadDao.markCompleted(videoId, path, artworkPath)
        val existing = downloadsById[videoId] ?: downloadDao.getDownloadSync(videoId)
        if (existing != null) {
            indexEntity(
                existing.copy(
                    localFilePath = path,
                    localArtworkPath = artworkPath,
                    status = DownloadState.COMPLETED.name,
                    progress = 1.0f
                )
            )
        }
    }

    suspend fun markCompletedWithMetadata(
        videoId: String,
        path: String,
        artworkPath: String? = null,
        title: String,
        artist: String,
        thumbnailUrl: String = "",
    ) {
        val cleanTitle = title.trim()
        val cleanArtist = artist.trim()
        val updated = downloadDao.markCompletedWithMetadata(
            videoId = videoId,
            path = path,
            artworkPath = artworkPath,
            title = cleanTitle,
            artist = cleanArtist,
            thumbnailUrl = thumbnailUrl,
        )
        check(updated == 1) { "Download was removed during publication" }
        runCatching {
            playlistDao.updateDownloadFolderTrackMetadata(
                videoId = videoId,
                title = cleanTitle,
                artist = cleanArtist,
                thumbnailUrl = thumbnailUrl,
            )
        }
        val existing = downloadsById[videoId] ?: downloadDao.getDownloadSync(videoId)
        if (existing != null) {
            indexEntity(
                existing.copy(
                    title = cleanTitle.ifBlank { existing.title },
                    artist = cleanArtist.ifBlank { existing.artist },
                    thumbnailUrl = thumbnailUrl.ifBlank { existing.thumbnailUrl },
                    localFilePath = path,
                    localArtworkPath = artworkPath,
                    status = DownloadState.COMPLETED.name,
                    progress = 1.0f,
                )
            )
        }
    }

    suspend fun updateArtworkPath(videoId: String, artworkPath: String) {
        downloadDao.updateArtworkPath(videoId, artworkPath)
        val existing = downloadsById[videoId] ?: downloadDao.getDownloadSync(videoId)
        if (existing != null) {
            indexEntity(existing.copy(localArtworkPath = artworkPath))
        }
    }

    suspend fun markFailed(videoId: String) {
        downloadDao.markFailed(videoId)
        downloadsById[videoId]?.let { downloadsById[videoId] = it.copy(status = DownloadState.FAILED.name, progress = 0f) }
    }

    suspend fun discardCancelledDownload(videoId: String) {
        if (downloadDao.deleteFailedDownload(videoId) == 1) unindexEntity(videoId)
    }

    fun isDownloadsAllowedNow(): Boolean = userPreferencesManager.downloadsAllowedNow

    suspend fun enqueueBatchFolderDownload(
        playlistName: String,
        tracks: List<PlaylistTrackEntity>,
        onMessage: ((String) -> Unit)? = null
    ) {
        val assets = tracks.distinctBy { it.videoId }
        val missing = withContext(Dispatchers.IO) {
            val verified = assets.map { it.videoId }.chunked(500)
                .flatMap { downloadDao.getDownloads(it) }
                .filter { it.status == DownloadState.COMPLETED.name && resolveValidLocalUri(it.localFilePath) != null }
                .mapTo(HashSet()) { it.videoId }
            assets.filter { it.videoId !in verified }
        }
        val decision = resolveBatchDownloadDecision(
            playlistName, assets.size, missing.size,
            isDownloadsAllowedNow() || missing.all { AudioStreamRepository.isLocalMediaId(it.videoId) }
        )
        onMessage?.invoke(decision.message)
        if (assets.isEmpty() || (!decision.shouldEnqueue && missing.isNotEmpty())) return

        val folderId = getOrCreateDownloadFolder(playlistName)
        if (folderId < 0L) return
        // A shared file needs membership in every requested folder, even when already stored.
        folderSyncMutex.withLock {
            if (playlistDao.getPlaylistByIdSync(folderId)?.isDownloadFolder != true) return
            val members = playlistDao.getTracksForPlaylistSync(folderId).mapTo(HashSet()) { it.videoId }
            val additions = assets.filter { it.videoId !in members }.map {
                PlaylistTrackEntity(playlistId = folderId, videoId = it.videoId, title = it.title,
                    artist = it.artist, thumbnailUrl = it.thumbnailUrl)
            }
            if (additions.isNotEmpty()) {
                playlistDao.insertTracks(additions)
                playlistDao.updateTrackCount(folderId)
                playlistDao.updateCoverArtUrl(folderId, playlistDao.getTopThumbnailsForPlaylist(folderId).joinToString(","))
            }
            if (missing.isNotEmpty()) {
                val total = members.size + additions.size
                playlistDao.updateSyncState(folderId, "SYNCING", total - missing.size, total)
            }
        }
        if (missing.isEmpty()) {
            reconcileFolderSyncState(folderId)
            return
        }
        val dm = downloadManagerProvider.get()
        for (track in missing) {
            dm.startDownload(
                videoId = track.videoId,
                title = track.title,
                artist = track.artist,
                thumbnailUrl = track.thumbnailUrl,
                playlistName = playlistName,
                folderId = folderId,
                onComplete = { reconcileFolderSyncState(folderId) }
            )
        }
    }

    suspend fun activeTrackIds(folderId: Long): Set<String> = downloadDao.activeTrackIds(folderId).toSet()

    suspend fun isFolderMember(folderId: Long, videoId: String): Boolean =
        playlistDao.isTrackInPlaylist(folderId, videoId)

    suspend fun reconcileFolderSyncState(folderId: Long) {
        folderSyncMutex.withLock {
            val folder = playlistDao.getPlaylistByIdSync(folderId) ?: return@withLock
            if (!folder.isDownloadFolder) return@withLock
            val counts = downloadDao.folderCounts(folderId)
            if (folder.syncState != counts.state || folder.syncProgress != counts.completed || folder.syncTotal != counts.total) {
                playlistDao.updateSyncState(folderId, counts.state, counts.completed, counts.total)
            }
        }
    }
}

internal data class BatchDownloadDecision(
    val shouldEnqueue: Boolean,
    val message: String
)

internal fun resolveBatchDownloadDecision(
    playlistName: String,
    totalTracks: Int,
    missingTracksCount: Int,
    downloadsAllowedNow: Boolean
): BatchDownloadDecision = when {
    totalTracks <= 0 -> BatchDownloadDecision(false, "No songs to download in '$playlistName'.")
    missingTracksCount <= 0 -> BatchDownloadDecision(false, "All $totalTracks songs are already downloaded offline!")
    !downloadsAllowedNow -> BatchDownloadDecision(
        false,
        "Download over Wi-Fi only is enabled. Connect to Wi-Fi to download."
    )
    missingTracksCount == totalTracks -> BatchDownloadDecision(
        true,
        "Downloading $totalTracks songs to '$playlistName'..."
    )
    else -> BatchDownloadDecision(
        true,
        "Downloading $missingTracksCount new songs to '$playlistName'..."
    )
}

internal fun computeFolderActiveProgress(
    folderTrackIds: Set<String>,
    activeDownloads: List<DownloadEntity>,
    syncProgress: Int,
    syncTotal: Int
): Float {
    if (folderTrackIds.isEmpty() || activeDownloads.isEmpty() || syncTotal <= syncProgress) return 0f
    val maxRemaining = (syncTotal - syncProgress).coerceAtLeast(0).toFloat()
    val sum = activeDownloads
        .asSequence()
        .filter { it.videoId in folderTrackIds }
        .sumOf { it.progress.toDouble() }
        .toFloat()
    return sum.coerceIn(0f, maxRemaining)
}
