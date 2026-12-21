package com.varun.obsidian.core.playback.auto

import android.os.Bundle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.varun.obsidian.R
import com.varun.obsidian.core.playback.EXTRA_RAPID_PREVIOUS
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * [MediaLibrarySession.Callback] bridging Android Auto browse/search/resumption with
 * Obsidian's existing playback, crossfade, and custom command pipeline.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class ObsidianLibrarySessionCallback(
    private val serviceScope: CoroutineScope,
    private val browseTree: AutoBrowseTree,
    private val playbackResolver: AutoPlaybackResolver,
    private val searchHandler: AutoSearchHandler,
    private val autoConnectionTracker: AutoConnectionTracker,
    private val sessionCommands: SessionCommandsConfig,
    private val host: ServiceHost,
) : MediaLibrarySession.Callback {

    data class SessionCommandsConfig(
        val likeCommand: SessionCommand,
        val cancelXfadeCmd: SessionCommand,
        val skipNextXfadeCmd: SessionCommand,
        val skipPrevXfadeCmd: SessionCommand,
        val seekCmd: SessionCommand,
        val swapVersionCmd: SessionCommand,
        val manualUpgradeCmd: SessionCommand,
        val revertOriginalCmd: SessionCommand,
        val cycleRepeatCmd: SessionCommand = SessionCommand(ACTION_AUTO_CYCLE_REPEAT, Bundle.EMPTY),
    )

    interface ServiceHost {
        fun enrichSessionMediaItem(item: MediaItem): MediaItem
        fun isCurrentTrackLiked(): Boolean
        fun getRepeatMode(): Int
        fun onCycleRepeatMode(): Int
        fun onLike()
        fun onCancelCrossfade()
        fun onSkipPreviousCrossfade(isRapidPrevious: Boolean)
        fun onSkipNextCrossfade()
        fun onSeek(positionMs: Long)
        fun onSwapVersion(args: Bundle)
        fun onManualQualityUpgrade()
        fun onRevertOriginalAudio()
        fun onAutoConnectionChanged(connected: Boolean)
    }

    companion object {
        const val ACTION_AUTO_CYCLE_REPEAT = "ACTION_AUTO_CYCLE_REPEAT"
    }

    override fun onConnect(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
    ): MediaSession.ConnectionResult {
        val baseResult = super.onConnect(session, controller)
        val availableSessionCommands = baseResult.availableSessionCommands
            .buildUpon()
            .add(sessionCommands.likeCommand)
            .add(sessionCommands.cancelXfadeCmd)
            .add(sessionCommands.skipNextXfadeCmd)
            .add(sessionCommands.skipPrevXfadeCmd)
            .add(sessionCommands.seekCmd)
            .add(sessionCommands.swapVersionCmd)
            .add(sessionCommands.manualUpgradeCmd)
            .add(sessionCommands.revertOriginalCmd)
            .add(sessionCommands.cycleRepeatCmd)
            .build()

        // COMMAND_SET_SHUFFLE_MODE is deliberately NOT advertised: native shuffle stays
        // permanently off (QueueManager materializes shuffle into the Media3 timeline).
        val availablePlayerCommands = baseResult.availablePlayerCommands
            .buildUpon()
            .add(Player.COMMAND_SET_REPEAT_MODE)
            .build()

        val isAuto = autoConnectionTracker.onControllerConnected(session, controller)
        if (isAuto) {
            host.onAutoConnectionChanged(true)
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(availableSessionCommands)
                .setAvailablePlayerCommands(availablePlayerCommands)
                .setCustomLayout(buildAutoCustomLayout())
                .build()
        }

        return MediaSession.ConnectionResult.accept(
            availableSessionCommands,
            availablePlayerCommands,
        )
    }

    override fun onDisconnected(session: MediaSession, controller: MediaSession.ControllerInfo) {
        if (autoConnectionTracker.onControllerDisconnected(controller)) {
            host.onAutoConnectionChanged(false)
        }
        super.onDisconnected(session, controller)
    }

    fun buildAutoCustomLayout(): ImmutableList<CommandButton> {
        val isLiked = host.isCurrentTrackLiked()
        val likeButton = CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setDisplayName(if (isLiked) "Unlike" else "Like")
            .setSessionCommand(sessionCommands.likeCommand)
            .setCustomIconResId(
                if (isLiked) R.drawable.ic_favorite_notification else R.drawable.ic_favorite_border_notification
            )
            .build()

        val repeatMode = host.getRepeatMode()
        val (repeatLabel, repeatIcon) = when (repeatMode) {
            Player.REPEAT_MODE_ONE -> "Repeat One" to R.drawable.ic_player_repeat_one
            Player.REPEAT_MODE_ALL -> "Repeat All" to R.drawable.ic_player_repeat
            else -> "Repeat Off" to R.drawable.ic_player_repeat
        }
        val repeatButton = CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setDisplayName(repeatLabel)
            .setSessionCommand(sessionCommands.cycleRepeatCmd)
            .setCustomIconResId(repeatIcon)
            .build()

        return ImmutableList.of(likeButton, repeatButton)
    }

    override fun onCustomCommand(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        customCommand: SessionCommand,
        args: Bundle,
    ): ListenableFuture<SessionResult> {
        when (customCommand.customAction) {
            "ACTION_LIKE" -> host.onLike()
            ACTION_AUTO_CYCLE_REPEAT -> {
                host.onCycleRepeatMode()
                if (autoConnectionTracker.isAutoController(session, controller)) {
                    session.setCustomLayout(controller, buildAutoCustomLayout())
                }
            }
            sessionCommands.cancelXfadeCmd.customAction -> host.onCancelCrossfade()
            sessionCommands.skipPrevXfadeCmd.customAction -> {
                val isRapidPrevious = args.getBoolean(EXTRA_RAPID_PREVIOUS, false)
                host.onSkipPreviousCrossfade(isRapidPrevious)
            }
            sessionCommands.skipNextXfadeCmd.customAction -> host.onSkipNextCrossfade()
            sessionCommands.seekCmd.customAction -> {
                val pos = args.getLong("position", 0L)
                host.onSeek(pos)
            }
            sessionCommands.swapVersionCmd.customAction -> host.onSwapVersion(args)
            sessionCommands.manualUpgradeCmd.customAction -> host.onManualQualityUpgrade()
            sessionCommands.revertOriginalCmd.customAction -> host.onRevertOriginalAudio()
        }
        return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
    }

    override fun onSetMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: MutableList<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<MediaItemsWithStartPosition> {
        val needsAutoResolution = mediaItems.any {
            AutoMediaIds.isAutoId(it.mediaId) || !it.requestMetadata.searchQuery.isNullOrBlank()
        }
        if (!needsAutoResolution) {
            val enriched = mediaItems.map(host::enrichSessionMediaItem)
            return Futures.immediateFuture(
                MediaItemsWithStartPosition(enriched, startIndex, startPositionMs)
            )
        }

        return futureFrom {
            val queryItem = mediaItems.firstOrNull { !it.requestMetadata.searchQuery.isNullOrBlank() }
            if (queryItem != null) {
                val query = queryItem.requestMetadata.searchQuery.orEmpty()
                val searchItems = searchHandler.search(query)
                if (searchItems.isNotEmpty()) {
                    playbackResolver.resolveMediaItems(
                        mediaItems = listOf(searchItems.first()),
                        requestedStartIndex = 0,
                        requestedStartPositionMs = C.TIME_UNSET,
                        searchResultLookup = searchHandler::findSearchResultsForVideoId,
                    )
                } else {
                    MediaItemsWithStartPosition(emptyList(), C.INDEX_UNSET, C.TIME_UNSET)
                }
            } else {
                playbackResolver.resolveMediaItems(
                    mediaItems = mediaItems,
                    requestedStartIndex = startIndex,
                    requestedStartPositionMs = startPositionMs,
                    searchResultLookup = searchHandler::findSearchResultsForVideoId,
                )
            }
        }
    }

    override fun onAddMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: MutableList<MediaItem>,
    ): ListenableFuture<MutableList<MediaItem>> {
        val needsAutoResolution = mediaItems.any {
            AutoMediaIds.isAutoId(it.mediaId) || !it.requestMetadata.searchQuery.isNullOrBlank()
        }
        if (!needsAutoResolution) {
            val enriched = mediaItems.map(host::enrichSessionMediaItem).toMutableList()
            return Futures.immediateFuture(enriched)
        }

        return futureFrom {
            val queryItem = mediaItems.firstOrNull { !it.requestMetadata.searchQuery.isNullOrBlank() }
            if (queryItem != null) {
                val searchItems = searchHandler.search(queryItem.requestMetadata.searchQuery.orEmpty())
                if (searchItems.isNotEmpty()) {
                    playbackResolver.resolveMediaItems(
                        mediaItems = listOf(searchItems.first()),
                        requestedStartIndex = 0,
                        requestedStartPositionMs = C.TIME_UNSET,
                        searchResultLookup = searchHandler::findSearchResultsForVideoId,
                    ).mediaItems.toMutableList()
                } else {
                    mutableListOf()
                }
            } else {
                playbackResolver.resolveMediaItems(
                    mediaItems = mediaItems,
                    requestedStartIndex = 0,
                    requestedStartPositionMs = C.TIME_UNSET,
                    searchResultLookup = searchHandler::findSearchResultsForVideoId,
                ).mediaItems.toMutableList()
            }
        }
    }

    override fun onGetLibraryRoot(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<MediaItem>> {
        return Futures.immediateFuture(browseTree.getRoot(params))
    }

    override fun onGetChildren(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        parentId: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        return futureFrom {
            browseTree.getChildren(parentId, page, pageSize)
        }
    }

    override fun onGetItem(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        mediaId: String,
    ): ListenableFuture<LibraryResult<MediaItem>> {
        return futureFrom {
            browseTree.getItem(mediaId)
        }
    }

    override fun onSearch(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<Void>> {
        return futureFrom {
            val items = searchHandler.search(query)
            session.notifySearchResultChanged(browser, query, items.size, params)
            LibraryResult.ofVoid(params)
        }
    }

    override fun onGetSearchResult(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        return futureFrom {
            val items = searchHandler.getSearchResult(query, page, pageSize)
            LibraryResult.ofItemList(ImmutableList.copyOf(items), params)
        }
    }

    override fun onPlaybackResumption(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        isForPlayback: Boolean,
    ): ListenableFuture<MediaItemsWithStartPosition> {
        return futureFrom {
            val resumption = playbackResolver.resolvePlaybackResumption()
                ?: throw IllegalStateException("No resumable playback queue available")
            withContext(Dispatchers.Main.immediate) {
                mediaSession.player.repeatMode = resumption.repeatMode
            }
            resumption.itemsWithStartPosition
        }
    }

    private fun <T> futureFrom(block: suspend () -> T): ListenableFuture<T> {
        val future = SettableFuture.create<T>()
        serviceScope.launch {
            try {
                future.set(block())
            } catch (t: Throwable) {
                future.setException(t)
            }
        }
        return future
    }
}
