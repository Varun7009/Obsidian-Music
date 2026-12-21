package com.varun.obsidian.core.playback.auto

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaLibraryService.LibraryParams
import com.google.common.collect.ImmutableList
import com.varun.obsidian.R
import com.varun.obsidian.core.data.local.DownloadDao
import com.varun.obsidian.core.data.local.DownloadEntity
import com.varun.obsidian.core.data.local.DownloadState
import com.varun.obsidian.core.data.local.HistoryDao
import com.varun.obsidian.core.data.local.HistoryEntity
import com.varun.obsidian.core.data.local.PlaylistDao
import com.varun.obsidian.core.data.local.PlaylistEntity
import com.varun.obsidian.core.data.local.PlaylistTrackEntity
import com.varun.obsidian.core.music.LocalFolderItem
import com.varun.obsidian.core.music.LocalFolderScanner
import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.core.utils.TrackNormalizer
import com.varun.obsidian.features.home.data.local.HomeDao
import com.varun.obsidian.features.home.data.local.model.HomeShelfWithTracks
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Local-only data source backing [AutoBrowseTree]. Never triggers network stream resolution.
 */
interface AutoLibraryDataSource {
    suspend fun getHomeShelves(): List<HomeShelfWithTracks>
    suspend fun getAllLibraryPlaylists(): List<PlaylistEntity>
    suspend fun getPlaylistById(playlistId: Long): PlaylistEntity?
    suspend fun getTracksForPlaylist(playlistId: Long): List<PlaylistTrackEntity>
    suspend fun getCompletedDownloads(): List<DownloadEntity>
    suspend fun getHistory(): List<HistoryEntity>
    suspend fun hasLocalStoragePermission(): Boolean
    suspend fun getLocalFolders(): List<LocalFolderItem>
    suspend fun getSongsInLocalFolder(folderPath: String): List<SearchResult>
}

@Singleton
class RoomAutoLibraryDataSource @Inject constructor(
    @ApplicationContext private val context: Context,
    private val homeDao: HomeDao,
    private val playlistDao: PlaylistDao,
    private val downloadDao: DownloadDao,
    private val historyDao: HistoryDao,
) : AutoLibraryDataSource {
    override suspend fun getHomeShelves(): List<HomeShelfWithTracks> =
        homeDao.getAllHomeShelvesOnce()

    override suspend fun getAllLibraryPlaylists(): List<PlaylistEntity> =
        playlistDao.getAllLibraryPlaylistsSync()

    override suspend fun getPlaylistById(playlistId: Long): PlaylistEntity? =
        playlistDao.getPlaylistByIdSync(playlistId)

    override suspend fun getTracksForPlaylist(playlistId: Long): List<PlaylistTrackEntity> =
        playlistDao.getTracksForPlaylistSync(playlistId)

    override suspend fun getCompletedDownloads(): List<DownloadEntity> =
        downloadDao.getAllDownloadsSync()
            .filter { it.status == DownloadState.COMPLETED.name && !it.localFilePath.isNullOrBlank() }
            .sortedByDescending { it.addedAt }

    override suspend fun getHistory(): List<HistoryEntity> =
        historyDao.getAllHistory()

    override suspend fun hasLocalStoragePermission(): Boolean =
        LocalFolderScanner.hasStoragePermission(context)

    @Volatile private var cachedFolders: List<LocalFolderItem>? = null
    @Volatile private var cachedFoldersAtMs: Long = 0L

    override suspend fun getLocalFolders(): List<LocalFolderItem> {
        val now = System.currentTimeMillis()
        val cached = cachedFolders
        if (cached != null && (now - cachedFoldersAtMs) < 30_000L) {
            return cached
        }
        return LocalFolderScanner.scanFolders(context).also {
            cachedFolders = it
            cachedFoldersAtMs = System.currentTimeMillis()
        }
    }

    override suspend fun getSongsInLocalFolder(folderPath: String): List<SearchResult> =
        LocalFolderScanner.getSongsInFolder(context, folderPath)
}

interface AutoArtworkUriResolver {
    fun tabIconUri(tabId: String): Uri?
    fun folderIconUri(): Uri?
    fun trackArtworkUri(rawUrlOrPath: String?, localArtworkPath: String? = null): Uri?
}

@Singleton
class AndroidAutoArtworkUriResolver @Inject constructor(
    @ApplicationContext private val context: Context,
) : AutoArtworkUriResolver {
    override fun tabIconUri(tabId: String): Uri = when (tabId) {
        AutoMediaIds.TAB_HOME -> AutoArtworkUris.resourceUri(context, R.drawable.ic_auto_home)
        AutoMediaIds.TAB_LIBRARY -> AutoArtworkUris.resourceUri(context, R.drawable.ic_auto_library)
        AutoMediaIds.TAB_DOWNLOADS -> AutoArtworkUris.resourceUri(context, R.drawable.ic_auto_downloads)
        AutoMediaIds.TAB_HISTORY -> AutoArtworkUris.resourceUri(context, R.drawable.ic_auto_history)
        else -> AutoArtworkUris.resourceUri(context, R.drawable.ic_auto_folder)
    }

    override fun folderIconUri(): Uri =
        AutoArtworkUris.resourceUri(context, R.drawable.ic_auto_folder)

    override fun trackArtworkUri(rawUrlOrPath: String?, localArtworkPath: String?): Uri? =
        AutoArtworkUris.artworkUriFor(context, rawUrlOrPath, localArtworkPath)
}

/**
 * Builds the Android Auto browse tree strictly from local Room DAOs and MediaStore.
 *
 * - Root has at most 4 top-level tabs: Home, Library, Downloads & Local, Recent.
 * - Artwork is referenced only via content:// or android.resource:// URIs (never raw Bitmap bytes).
 * - Never resolves streaming URLs while browsing.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class AutoBrowseTree(
    private val dataSource: AutoLibraryDataSource,
    private val artworkResolver: AutoArtworkUriResolver,
) {
    @Inject
    constructor(
        dataSource: RoomAutoLibraryDataSource,
        artworkResolver: AndroidAutoArtworkUriResolver,
    ) : this(dataSource as AutoLibraryDataSource, artworkResolver as AutoArtworkUriResolver)

    fun getRoot(params: LibraryParams?): LibraryResult<MediaItem> {
        val isRecent = params?.isRecent == true
        val rootItem = getRootItem(isRecent)

        val rootExtras = createBundle()?.apply {
            putBoolean("android.media.browse.CONTENT_STYLE_SUPPORTED", true)
            putInt(
                MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE,
                MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM
            )
            putInt(
                MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE,
                MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM
            )
            putBoolean(MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_PREV, true)
            putBoolean(MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_NEXT, true)
        }
        val libraryParams = if (rootExtras != null) {
            LibraryParams.Builder()
                .setRecent(isRecent)
                .setOffline(true)
                .setSuggested(false)
                .setExtras(rootExtras)
                .build()
        } else {
            params
        }
        return LibraryResult.ofItem(rootItem, libraryParams)
    }

    internal fun getRootItem(isRecent: Boolean): MediaItem {
        val rootId = if (isRecent) AutoMediaIds.RECENT_ROOT else AutoMediaIds.ROOT
        val title = if (isRecent) "Recent" else "Obsidian Music"

        return MediaItem.Builder()
            .setMediaId(rootId)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                    .build()
            )
            .build()
    }

    suspend fun getChildren(
        parentId: String,
        page: Int,
        pageSize: Int,
    ): LibraryResult<ImmutableList<MediaItem>> {
        val paged = getChildrenItems(parentId, page, pageSize)
        return LibraryResult.ofItemList(ImmutableList.copyOf(paged), null)
    }

    internal suspend fun getChildrenItems(
        parentId: String,
        page: Int,
        pageSize: Int,
    ): List<MediaItem> = withContext(Dispatchers.IO) {
        val allItems: List<MediaItem> = when (val parsed = AutoMediaIds.parse(parentId)) {
            ParsedAutoId.Root -> buildRootTabs()
            ParsedAutoId.RecentRoot -> buildRecentItems()
            ParsedAutoId.TabHome -> buildHomeChildren()
            ParsedAutoId.TabLibrary -> buildLibraryChildren()
            ParsedAutoId.TabDownloads -> buildDownloadsTabChildren()
            ParsedAutoId.TabHistory -> buildRecentItems()
            is ParsedAutoId.HomeShelf -> buildHomeShelfTracks(parsed.shelfId)
            is ParsedAutoId.Playlist -> buildPlaylistTracks(parsed.playlistId)
            ParsedAutoId.DownloadsAll -> buildDownloadedTracks()
            ParsedAutoId.LocalFolders -> buildLocalFolderContainers()
            is ParsedAutoId.LocalFolder -> buildLocalFolderTracks(parsed.folderPath)
            else -> emptyList()
        }

        paginate(allItems, page, pageSize)
    }

    suspend fun getItem(mediaId: String): LibraryResult<MediaItem> = withContext(Dispatchers.IO) {
        val item: MediaItem? = when (val parsed = AutoMediaIds.parse(mediaId)) {
            ParsedAutoId.Root -> getRoot(null).value
            ParsedAutoId.RecentRoot -> getRoot(LibraryParams.Builder().setRecent(true).build()).value
            ParsedAutoId.TabHome -> buildRootTabs().firstOrNull { it.mediaId == AutoMediaIds.TAB_HOME }
            ParsedAutoId.TabLibrary -> buildRootTabs().firstOrNull { it.mediaId == AutoMediaIds.TAB_LIBRARY }
            ParsedAutoId.TabDownloads -> buildRootTabs().firstOrNull { it.mediaId == AutoMediaIds.TAB_DOWNLOADS }
            ParsedAutoId.TabHistory -> buildRootTabs().firstOrNull { it.mediaId == AutoMediaIds.TAB_HISTORY }
            ParsedAutoId.DownloadsAll -> buildDownloadsTabChildren().firstOrNull { it.mediaId == AutoMediaIds.DOWNLOADS_ALL }
            ParsedAutoId.LocalFolders -> buildDownloadsTabChildren().firstOrNull { it.mediaId == AutoMediaIds.LOCAL_FOLDERS }
            is ParsedAutoId.HomeShelf -> {
                dataSource.getHomeShelves()
                    .firstOrNull { it.shelf.id == parsed.shelfId }
                    ?.let { shelf ->
                        browsableFolder(
                            mediaId = AutoMediaIds.homeShelf(shelf.shelf.id),
                            title = shelf.shelf.title,
                            subtitle = shelf.shelf.subtitle.ifBlank { "${shelf.tracks.size} tracks" },
                            artworkUri = shelf.tracks.firstOrNull()?.thumbnailUrl
                                ?.let { artworkResolver.trackArtworkUri(it) }
                                ?: artworkResolver.folderIconUri(),
                            mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
                        )
                    }
            }
            is ParsedAutoId.Playlist -> {
                dataSource.getPlaylistById(parsed.playlistId)?.let { playlist ->
                    val art = playlist.customCoverUri?.takeIf { it.isNotBlank() } ?: playlist.coverArtUrl
                    browsableFolder(
                        mediaId = AutoMediaIds.playlist(playlist.id),
                        title = playlist.name,
                        subtitle = "${playlist.trackCount} songs",
                        artworkUri = artworkResolver.trackArtworkUri(art) ?: artworkResolver.folderIconUri(),
                        mediaType = MediaMetadata.MEDIA_TYPE_PLAYLIST,
                    )
                }
            }
            is ParsedAutoId.LocalFolder -> {
                dataSource.getLocalFolders()
                    .firstOrNull { it.folderPath == parsed.folderPath }
                    ?.let { folder ->
                        browsableFolder(
                            mediaId = AutoMediaIds.localFolder(folder.folderPath),
                            title = folder.folderName,
                            subtitle = "${folder.songCount} songs",
                            artworkUri = folder.albumArtUri?.let { artworkResolver.trackArtworkUri(it) }
                                ?: artworkResolver.folderIconUri(),
                            mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS,
                        )
                    }
            }
            is ParsedAutoId.PlayHome -> buildHomeShelfTracks(parsed.shelfId).firstOrNull { it.mediaId == mediaId }
            is ParsedAutoId.PlayPlaylist -> buildPlaylistTracks(parsed.playlistId).firstOrNull { it.mediaId == mediaId }
            is ParsedAutoId.PlayDownload -> buildDownloadedTracks().firstOrNull { it.mediaId == mediaId }
            is ParsedAutoId.PlayLocal -> buildLocalFolderTracks(parsed.folderPath).firstOrNull { it.mediaId == mediaId }
            is ParsedAutoId.PlayHistory -> buildRecentItems().firstOrNull { it.mediaId == mediaId }
            is ParsedAutoId.RawTrack -> {
                dataSource.getCompletedDownloads().firstOrNull { it.videoId == parsed.rawId }?.let { dl ->
                    playableTrack(
                        mediaId = AutoMediaIds.playDownload(dl.videoId),
                        title = dl.title,
                        artist = dl.artist,
                        artworkUri = artworkResolver.trackArtworkUri(dl.thumbnailUrl, dl.localArtworkPath),
                        isDownloaded = true,
                    )
                } ?: dataSource.getHistory().firstOrNull { it.videoId == parsed.rawId }?.let { h ->
                    playableTrack(
                        mediaId = AutoMediaIds.playHistory(h.videoId),
                        title = h.title,
                        artist = h.uploader,
                        artworkUri = artworkResolver.trackArtworkUri(h.thumbnailUrl),
                        isDownloaded = false,
                    )
                }
            }
            else -> null
        }

        if (item != null) {
            LibraryResult.ofItem(item, null)
        } else {
            LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
        }
    }

    private fun buildRootTabs(): List<MediaItem> = listOf(
        browsableFolder(
            mediaId = AutoMediaIds.TAB_HOME,
            title = "Home",
            subtitle = "Shelves & picks",
            artworkUri = artworkResolver.tabIconUri(AutoMediaIds.TAB_HOME),
            mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
        ),
        browsableFolder(
            mediaId = AutoMediaIds.TAB_LIBRARY,
            title = "Library",
            subtitle = "Liked songs & playlists",
            artworkUri = artworkResolver.tabIconUri(AutoMediaIds.TAB_LIBRARY),
            mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
        ),
        browsableFolder(
            mediaId = AutoMediaIds.TAB_DOWNLOADS,
            title = "Downloads & Local",
            subtitle = "Offline music & folders",
            artworkUri = artworkResolver.tabIconUri(AutoMediaIds.TAB_DOWNLOADS),
            mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
        ),
        browsableFolder(
            mediaId = AutoMediaIds.TAB_HISTORY,
            title = "Recent",
            subtitle = "Recently played",
            artworkUri = artworkResolver.tabIconUri(AutoMediaIds.TAB_HISTORY),
            mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
        ),
    )

    private suspend fun buildHomeChildren(): List<MediaItem> {
        val shelves = dataSource.getHomeShelves()
            .filter { it.tracks.isNotEmpty() }
        if (shelves.isNotEmpty()) {
            return shelves.map { shelf ->
                val firstArt = shelf.tracks.firstOrNull()?.thumbnailUrl
                browsableFolder(
                    mediaId = AutoMediaIds.homeShelf(shelf.shelf.id),
                    title = shelf.shelf.title,
                    subtitle = shelf.shelf.subtitle.ifBlank { "${shelf.tracks.size} items" },
                    artworkUri = artworkResolver.trackArtworkUri(firstArt) ?: artworkResolver.folderIconUri(),
                    mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
                    contentStyleBrowsable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM,
                )
            }
        }
        // Offline / fresh-install fallback: surface recent history or downloads instead of an empty screen.
        val recentFallback = buildRecentItems()
        if (recentFallback.isNotEmpty()) return recentFallback
        return buildDownloadedTracks()
    }

    private suspend fun buildHomeShelfTracks(shelfId: String): List<MediaItem> {
        val shelf = dataSource.getHomeShelves().firstOrNull { it.shelf.id == shelfId }
            ?: return emptyList()
        val downloadedIds = dataSource.getCompletedDownloads().mapTo(HashSet()) { it.videoId }
        return shelf.tracks
            .sortedBy { it.displayOrder }
            .filter { it.videoId.isNotBlank() && it.type != "playlist" && it.type != "album" && it.type != "artist" }
            .map { track ->
                playableTrack(
                    mediaId = AutoMediaIds.playHome(shelfId, track.videoId),
                    title = track.title,
                    artist = cleanArtist(track.artist),
                    artworkUri = artworkResolver.trackArtworkUri(track.thumbnailUrl),
                    isDownloaded = track.videoId in downloadedIds,
                    durationMs = track.durationSeconds * 1000L,
                )
            }
    }

    private suspend fun buildLibraryChildren(): List<MediaItem> {
        val playlists = dataSource.getAllLibraryPlaylists()
            .filter { !it.isDownloadFolder }
            .sortedWith(
                compareByDescending<PlaylistEntity> { it.isLikedSongs }
                    .thenByDescending { it.lastPlayedTimestamp }
                    .thenByDescending { it.id }
            )
        return playlists.map { playlist ->
            val rawArt = playlist.customCoverUri?.takeIf { it.isNotBlank() } ?: playlist.coverArtUrl
            val artUri = artworkResolver.trackArtworkUri(rawArt) ?: artworkResolver.folderIconUri()
            browsableFolder(
                mediaId = AutoMediaIds.playlist(playlist.id),
                title = playlist.name,
                subtitle = "${playlist.trackCount} songs",
                artworkUri = artUri,
                mediaType = MediaMetadata.MEDIA_TYPE_PLAYLIST,
                contentStyleBrowsable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM,
                groupTitle = if (playlist.isLikedSongs) "Pinned" else "Playlists",
            )
        }
    }

    private suspend fun buildPlaylistTracks(playlistId: Long): List<MediaItem> {
        val tracks = dataSource.getTracksForPlaylist(playlistId)
        val downloadsById = dataSource.getCompletedDownloads().associateBy { it.videoId }
        return tracks.map { track ->
            val dl = downloadsById[track.videoId]
            playableTrack(
                mediaId = AutoMediaIds.playPlaylist(playlistId, track.videoId),
                title = track.title,
                artist = cleanArtist(track.artist),
                artworkUri = artworkResolver.trackArtworkUri(
                    rawUrlOrPath = track.thumbnailUrl,
                    localArtworkPath = dl?.localArtworkPath,
                ),
                isDownloaded = dl != null,
            )
        }
    }

    private suspend fun buildDownloadsTabChildren(): List<MediaItem> {
        val downloads = dataSource.getCompletedDownloads()
        val items = mutableListOf(
            browsableFolder(
                mediaId = AutoMediaIds.DOWNLOADS_ALL,
                title = "Downloaded Songs",
                subtitle = "${downloads.size} offline songs",
                artworkUri = artworkResolver.tabIconUri(AutoMediaIds.TAB_DOWNLOADS),
                mediaType = MediaMetadata.MEDIA_TYPE_PLAYLIST,
                contentStyleBrowsable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
                groupTitle = "Offline",
            )
        )
        if (dataSource.hasLocalStoragePermission()) {
            items.add(
                browsableFolder(
                    mediaId = AutoMediaIds.LOCAL_FOLDERS,
                    title = "Local Folders",
                    subtitle = "Device audio folders",
                    artworkUri = artworkResolver.folderIconUri(),
                    mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS,
                    contentStyleBrowsable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
                    groupTitle = "Offline",
                )
            )
        }
        return items
    }

    private suspend fun buildDownloadedTracks(): List<MediaItem> {
        return dataSource.getCompletedDownloads().map { dl ->
            playableTrack(
                mediaId = AutoMediaIds.playDownload(dl.videoId),
                title = dl.title,
                artist = cleanArtist(dl.artist),
                artworkUri = artworkResolver.trackArtworkUri(dl.thumbnailUrl, dl.localArtworkPath),
                isDownloaded = true,
            )
        }
    }

    private suspend fun buildLocalFolderContainers(): List<MediaItem> {
        if (!dataSource.hasLocalStoragePermission()) return emptyList()
        return dataSource.getLocalFolders().map { folder ->
            browsableFolder(
                mediaId = AutoMediaIds.localFolder(folder.folderPath),
                title = folder.folderName,
                subtitle = "${folder.songCount} songs",
                artworkUri = folder.albumArtUri?.let { artworkResolver.trackArtworkUri(it) }
                    ?: artworkResolver.folderIconUri(),
                mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS,
                contentStyleBrowsable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM,
            )
        }
    }

    private suspend fun buildLocalFolderTracks(folderPath: String): List<MediaItem> {
        if (!dataSource.hasLocalStoragePermission()) return emptyList()
        return dataSource.getSongsInLocalFolder(folderPath).map { track ->
            playableTrack(
                mediaId = AutoMediaIds.playLocal(folderPath, track.videoId),
                title = track.title,
                artist = cleanArtist(track.uploader),
                artworkUri = artworkResolver.trackArtworkUri(track.thumbnailUrl),
                isDownloaded = true,
            )
        }
    }

    private suspend fun buildRecentItems(): List<MediaItem> {
        val downloadsById = dataSource.getCompletedDownloads().associateBy { it.videoId }
        val seen = HashSet<String>()
        return dataSource.getHistory()
            .filter { it.videoId.isNotBlank() && seen.add(it.videoId) }
            .map { entry ->
                val dl = downloadsById[entry.videoId]
                playableTrack(
                    mediaId = AutoMediaIds.playHistory(entry.videoId),
                    title = entry.title,
                    artist = cleanArtist(entry.uploader),
                    artworkUri = artworkResolver.trackArtworkUri(
                        rawUrlOrPath = entry.thumbnailUrl,
                        localArtworkPath = dl?.localArtworkPath,
                    ),
                    isDownloaded = dl != null,
                )
            }
    }

    private fun browsableFolder(
        mediaId: String,
        title: String,
        subtitle: String?,
        artworkUri: Uri?,
        mediaType: Int,
        contentStyleBrowsable: Int? = null,
        groupTitle: String? = null,
    ): MediaItem {
        val extras = if (contentStyleBrowsable != null || !groupTitle.isNullOrBlank()) {
            createBundle()?.apply {
                if (contentStyleBrowsable != null) {
                    putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, contentStyleBrowsable)
                }
                if (!groupTitle.isNullOrBlank()) {
                    putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, groupTitle)
                }
            }
        } else {
            null
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .apply {
                if (!subtitle.isNullOrBlank()) setSubtitle(subtitle)
                if (artworkUri != null) setArtworkUri(artworkUri)
                if (extras != null) setExtras(extras)
            }
            .setIsBrowsable(true)
            .setIsPlayable(false)
            .setMediaType(mediaType)
            .build()

        return MediaItem.Builder()
            .setMediaId(mediaId)
            .setMediaMetadata(metadata)
            .build()
    }

    private fun playableTrack(
        mediaId: String,
        title: String,
        artist: String,
        artworkUri: Uri?,
        isDownloaded: Boolean,
        durationMs: Long = 0L,
    ): MediaItem {
        val extras = createBundle()?.apply {
            if (isDownloaded) {
                putLong(
                    MediaConstants.EXTRAS_KEY_DOWNLOAD_STATUS,
                    MediaConstants.EXTRAS_VALUE_STATUS_DOWNLOADED
                )
            }
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(title.ifBlank { "Unknown Track" })
            .setArtist(artist.ifBlank { "Unknown" })
            .apply {
                if (durationMs > 0L) setDurationMs(durationMs)
                if (artworkUri != null) setArtworkUri(artworkUri)
                if (extras != null) setExtras(extras)
            }
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .build()

        return MediaItem.Builder()
            .setMediaId(mediaId)
            .setMediaMetadata(metadata)
            .build()
    }

    private fun cleanArtist(raw: String): String {
        val (clean, _) = TrackNormalizer.parseSubtitleArtistAndViews(raw)
        return if (clean.isNotBlank() &&
            !clean.equals("song", ignoreCase = true) &&
            !clean.equals("video", ignoreCase = true)
        ) {
            clean
        } else {
            raw.ifBlank { "Unknown" }
        }
    }

    private fun createBundle(): Bundle? = runCatching {
        Bundle().apply {
            putBoolean("_probe", true)
            remove("_probe")
        }
    }.getOrNull()

    internal fun paginate(items: List<MediaItem>, page: Int, pageSize: Int): List<MediaItem> {
        if (items.isEmpty() || page < 0 || pageSize <= 0) return emptyList()
        val fromIndex = page.toLong() * pageSize.toLong()
        if (fromIndex >= items.size) return emptyList()
        val toIndex = minOf(fromIndex + pageSize.toLong(), items.size.toLong()).toInt()
        return items.subList(fromIndex.toInt(), toIndex)
    }
}
