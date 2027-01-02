package com.varun.obsidian.core.music

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.varun.obsidian.core.data.repository.DownloadRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

data class LocalFolderItem(
    val folderName: String,
    val folderPath: String,
    val songCount: Int,
    val firstSongId: Long? = null,
    val albumId: Long? = null,
    val albumArtUri: String? = null
)

object LocalFolderScanner {

    private val audioExtensions = setOf("mp3", "m4a", "flac", "ogg", "opus", "wav", "aac", "webm")
    internal const val MEDIA_STORE_PAGE_SIZE = 250
    private const val CLOUD_LISTING_ATTEMPTS = 20
    private const val CLOUD_LISTING_RETRY_MS = 500L

    internal fun shouldAdvancePage(cursorCount: Int, pageSize: Int): Boolean =
        cursorCount == pageSize && pageSize > 0

    private suspend inline fun queryPagedAudio(
        context: Context,
        projection: Array<String>,
        selection: String,
        selectionArgs: Array<String>?,
        sortOrder: String,
        pageSize: Int = MEDIA_STORE_PAGE_SIZE,
        onRow: (Cursor) -> Unit,
    ) {
        var offset = 0
        while (true) {
            val cursor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val queryArgs = Bundle().apply {
                    putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                    if (selectionArgs != null) {
                        putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, selectionArgs)
                    }
                    putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, sortOrder)
                    putInt(ContentResolver.QUERY_ARG_LIMIT, pageSize)
                    putInt(ContentResolver.QUERY_ARG_OFFSET, offset)
                }
                context.contentResolver.query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    queryArgs,
                    null,
                )
            } else {
                context.contentResolver.query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    selection,
                    selectionArgs,
                    sortOrder,
                )
            } ?: break

            val rowCount = cursor.use { c ->
                val count = c.count
                while (c.moveToNext()) {
                    onRow(c)
                }
                count
            }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !shouldAdvancePage(rowCount, pageSize)) {
                break
            }
            offset += pageSize
        }
    }

    /** Identity of the folder a track sits in directly; listing and opening a folder must agree on it. */
    internal fun folderPathOf(relativePath: String?, data: String): String = when {
        !relativePath.isNullOrBlank() -> relativePath.trimEnd('/')
        data.isNotBlank() -> data.replace('\\', '/').substringBeforeLast('/', "").ifBlank { "Unknown" }
        else -> "Music"
    }

    fun hasStoragePermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_MEDIA_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    private data class ScannedFolderTrack(
        val id: Long,
        val albumId: Long,
        val title: String,
        val artist: String,
        val data: String
    )

    suspend fun scanFolders(context: Context): List<LocalFolderItem> = withContext(Dispatchers.IO) {
        if (!hasStoragePermission(context)) return@withContext emptyList()

        val folderMap = mutableMapOf<String, MutableList<ScannedFolderTrack>>()
        val albumArtBaseUri = Uri.parse("content://media/external/audio/albumart")

        val projection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.RELATIVE_PATH,
                MediaStore.Audio.Media.DATA,
                MediaStore.Audio.Media.ALBUM_ID
            )
        } else {
            arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.DATA,
                MediaStore.Audio.Media.ALBUM_ID
            )
        }

        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
        val seenTrackIds = HashSet<Long>()

        runCatching {
            var idCol = -1
            var titleCol = -1
            var artistCol = -1
            var albumIdCol = -1
            var dataCol = -1
            var relPathCol = -1
            queryPagedAudio(
                context = context,
                projection = projection,
                selection = selection,
                selectionArgs = null,
                sortOrder = "${MediaStore.Audio.Media.DATE_MODIFIED} DESC",
            ) { cursor ->
                if (idCol < 0) {
                    idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                    titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                    artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                    albumIdCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                    dataCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
                    relPathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        cursor.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
                    } else -1
                }
                val id = cursor.getLong(idCol)
                if (!seenTrackIds.add(id)) return@queryPagedAudio
                val title = cursor.getString(titleCol).orEmpty()
                val artist = cursor.getString(artistCol).orEmpty()
                val albumId = cursor.getLong(albumIdCol)
                val data = cursor.getString(dataCol) ?: ""
                val relPath = if (relPathCol >= 0) cursor.getString(relPathCol) else null

                val folderPath = folderPathOf(relPath, data)

                if (folderPath.isNotBlank()) {
                    folderMap.getOrPut(folderPath) { mutableListOf() }.add(
                        ScannedFolderTrack(id = id, albumId = albumId, title = title, artist = artist, data = data)
                    )
                }
            }
        }.onFailure { if (it is CancellationException) throw it }

        val downloadRepo = DownloadRepository.instance
        folderMap.map { (path, songs) ->
            val folderName = path.substringAfterLast('/').ifBlank { path }
            val rep = songs.firstOrNull { it.albumId > 0 } ?: songs.firstOrNull()
            val firstAlbumId = rep?.albumId?.takeIf { it > 0 }
            val savedDownloadArt = rep?.let {
                downloadRepo?.resolveLocalArtworkByMetadataSuspend(it.title, it.artist, it.data)
            }
            val artUri = savedDownloadArt ?: when {
                firstAlbumId != null -> ContentUris.withAppendedId(albumArtBaseUri, firstAlbumId).toString()
                rep != null -> ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, rep.id).toString()
                else -> null
            }

            LocalFolderItem(
                folderName = folderName,
                folderPath = path,
                songCount = songs.size,
                firstSongId = songs.firstOrNull()?.id,
                albumId = firstAlbumId,
                albumArtUri = artUri
            )
        }.sortedByDescending { it.songCount }
    }

    suspend fun getSongsInFolder(context: Context, folderPath: String): List<SearchResult> = withContext(Dispatchers.IO) {
        if (!hasStoragePermission(context)) return@withContext emptyList()

        val results = mutableListOf<SearchResult>()
        val projection = buildList {
            add(MediaStore.Audio.Media._ID)
            add(MediaStore.Audio.Media.TITLE)
            add(MediaStore.Audio.Media.ARTIST)
            add(MediaStore.Audio.Media.DATA)
            add(MediaStore.Audio.Media.ALBUM_ID)
            add(MediaStore.Audio.Media.DURATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) add(MediaStore.Audio.Media.RELATIVE_PATH)
        }.toTypedArray()

        val albumArtBaseUri = Uri.parse("content://media/external/audio/albumart")

        val seenTrackIds = HashSet<Long>()
        runCatching {
            val selection: String
            val selectionArgs: Array<String>
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND " +
                    "(${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ? OR ${MediaStore.Audio.Media.DATA} LIKE ?)"
                selectionArgs = arrayOf("%$folderPath%", "%$folderPath%")
            } else {
                selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DATA} LIKE ?"
                selectionArgs = arrayOf("%$folderPath%")
            }

            var idCol = -1
            var titleCol = -1
            var artistCol = -1
            var dataCol = -1
            var albumIdCol = -1
            var relPathCol = -1
            queryPagedAudio(
                context = context,
                projection = projection,
                selection = selection,
                selectionArgs = selectionArgs,
                sortOrder = "${MediaStore.Audio.Media.TITLE} ASC",
            ) { cursor ->
                if (idCol < 0) {
                    idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                    titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                    artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                    dataCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
                    albumIdCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                    relPathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        cursor.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
                    } else -1
                }
                val id = cursor.getLong(idCol)
                if (!seenTrackIds.add(id)) return@queryPagedAudio
                // The LIKE query is only a prefilter: it also matches subfolders and similarly named folders.
                val rowFolder = folderPathOf(
                    if (relPathCol >= 0) cursor.getString(relPathCol) else null,
                    cursor.getString(dataCol).orEmpty(),
                )
                if (rowFolder != folderPath) return@queryPagedAudio
                val title = cursor.getString(titleCol)?.takeUnless { it.isBlank() } ?: "Track $id"
                val artist = cursor.getString(artistCol)?.takeUnless { it.isNullOrBlank() || it == "<unknown>" } ?: "Local Music"
                val data = cursor.getString(dataCol) ?: ""
                val albumId = cursor.getLong(albumIdCol)
                val contentUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id).toString()
                val savedDownloadArt = DownloadRepository.instance
                    ?.resolveLocalArtworkByMetadataSuspend(title, artist, data)
                val artUri = savedDownloadArt ?: if (albumId > 0) {
                    ContentUris.withAppendedId(albumArtBaseUri, albumId).toString()
                } else {
                    contentUri
                }

                results.add(
                    SearchResult(
                        videoId = contentUri,
                        title = title,
                        uploader = artist,
                        thumbnailUrl = artUri,
                        type = "song"
                    )
                )
            }
        }.onFailure { if (it is CancellationException) throw it }
        results
    }

    private data class TreeChild(val id: String, val name: String, val mime: String)

    /** Cloud providers may return a partial cursor flagged EXTRA_LOADING first; wait briefly for the full listing. */
    private suspend fun queryTreeChildren(context: Context, treeUri: Uri, parentId: String): List<TreeChild> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        var children = emptyList<TreeChild>()
        for (attempt in 0 until CLOUD_LISTING_ATTEMPTS) {
            var loading = false
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                loading = cursor.extras?.getBoolean(DocumentsContract.EXTRA_LOADING, false) == true
                val idCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                children = buildList {
                    while (cursor.moveToNext()) {
                        val id = cursor.getString(idCol) ?: continue
                        val name = cursor.getString(nameCol) ?: continue
                        add(TreeChild(id, name, cursor.getString(mimeCol).orEmpty()))
                    }
                }
            }
            if (!loading) break
            delay(CLOUD_LISTING_RETRY_MS)
        }
        return children
    }

    suspend fun scanDocumentTree(context: Context, treeUri: Uri): Pair<String, List<SearchResult>> = withContext(Dispatchers.IO) {
        val songs = mutableListOf<SearchResult>()
        var folderName = "Local Folder"

        runCatching {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            folderName = docId.substringAfterLast(':').substringAfterLast('/').ifBlank { "Imported Folder" }
            val pending = ArrayDeque(listOf(docId))
            val visited = hashSetOf(docId)
            while (pending.isNotEmpty()) {
                ensureActive()
                val parentId = pending.removeFirst()
                // One unreadable subfolder must not discard the songs already found.
                val children = runCatching { queryTreeChildren(context, treeUri, parentId) }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrDefault(emptyList())
                for (child in children) {
                    if (child.mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (visited.add(child.id)) pending.addLast(child.id)
                        continue
                    }
                    val ext = child.name.substringAfterLast('.', "").lowercase()
                    if (!child.mime.startsWith("audio/") && ext !in audioExtensions) continue
                    val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, child.id).toString()
                    val trackTitle = child.name.substringBeforeLast('.')
                    val artUri = DownloadRepository.instance
                        ?.resolveLocalArtworkByMetadataSuspend(trackTitle, folderName, fileUri)
                        ?: fileUri
                    songs.add(
                        SearchResult(
                            videoId = fileUri,
                            title = trackTitle,
                            uploader = folderName,
                            thumbnailUrl = artUri,
                            type = "song"
                        )
                    )
                }
            }
        }.onFailure { if (it is CancellationException) throw it }

        folderName to songs
    }
}
