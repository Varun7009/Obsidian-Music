package com.varun.obsidian.features.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.util.Log
import android.util.LruCache
import android.util.SizeF
import android.widget.RemoteViews
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.varun.obsidian.MainActivity
import com.varun.obsidian.R
import com.varun.obsidian.core.playback.NowPlayingState
import com.varun.obsidian.core.playback.PlaybackController
import com.varun.obsidian.core.playback.PlaybackState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * In-memory bitmap cache for rendered widget cards and blurred backdrops
 * to ensure immediate rendering without redundant image decompression or blur processing.
 */
enum class WidgetBlurBucket(
    val fileName: String,
    val width: Int,
    val height: Int,
) {
    WIDE("widget_last_card_4x2.png", 640, 320),
    SQUARE_COMPACT("widget_last_card_2x2.png", 480, 480),
    TALL("widget_last_card_tall.png", 360, 640),
    SQUARE_LARGE("widget_last_card_large.png", 540, 540),
    PILL_4X1("widget_last_pill_4x1.png", 640, 144);

    fun stops(): List<WidgetImageProcessor.WidgetBlurStop> = when (this) {
        WIDE -> WidgetImageProcessor.FOUR_BY_TWO_ELEMENTS_BLUR_STOPS
        SQUARE_COMPACT -> WidgetImageProcessor.TWO_BY_TWO_ELEMENTS_BLUR_STOPS
        TALL -> WidgetImageProcessor.TALL_ELEMENTS_BLUR_STOPS
        SQUARE_LARGE -> WidgetImageProcessor.LARGE_ELEMENTS_BLUR_STOPS
        PILL_4X1 -> WidgetImageProcessor.PILL_4X1_ELEMENTS_BLUR_STOPS
    }

    internal fun blurAxis(): WidgetImageProcessor.BlurAxis = when (this) {
        PILL_4X1 -> WidgetImageProcessor.BlurAxis.HORIZONTAL
        else -> WidgetImageProcessor.BlurAxis.VERTICAL
    }

    internal fun cornerRadiusPx(): Float = when (this) {
        PILL_4X1 -> height / 2f
        else -> 0f
    }
}

internal enum class WidgetCardFormFactor {
    CARD_2X2,
    CARD_3X2,
    CARD_4X2,
    CARD_2X3,
    CARD_2X4,
    CARD_3X4,
    CARD_4X4,
}

internal fun selectCardFormFactor(widthDp: Int, heightDp: Int): WidgetCardFormFactor =
    selectCardFormFactor(widthDp.toFloat(), heightDp.toFloat())

internal fun selectCardFormFactor(widthDp: Float, heightDp: Float): WidgetCardFormFactor {
    val safeH = heightDp.coerceAtLeast(1f)
    val aspect = widthDp / safeH
    val isWideBand = heightDp < 260f || aspect >= 1.30f
    return when {
        widthDp >= 260f && isWideBand -> WidgetCardFormFactor.CARD_4X2
        widthDp >= 200f && (heightDp < 260f || aspect >= 1.25f) -> WidgetCardFormFactor.CARD_3X2
        widthDp < 200f -> when {
            heightDp >= 350f || (widthDp > 0f && safeH / widthDp >= 2.0f) -> WidgetCardFormFactor.CARD_2X4
            heightDp >= 260f || (widthDp > 0f && safeH / widthDp >= 1.55f) -> WidgetCardFormFactor.CARD_2X3
            else -> WidgetCardFormFactor.CARD_2X2
        }
        widthDp >= 260f -> WidgetCardFormFactor.CARD_4X4
        else -> WidgetCardFormFactor.CARD_3X4
    }
}

internal object WidgetBitmapCache {
    private val cardCache = LruCache<String, Bitmap>(8)
    private val bucketCache = LruCache<String, Bitmap>(24)
    private val circleCache = LruCache<String, Bitmap>(8)
    private val bgCache = LruCache<String, Bitmap>(8)

    fun getCard(key: String): Bitmap? = synchronized(this) { cardCache.get(key) }
    fun putCard(key: String, bitmap: Bitmap) = synchronized(this) { cardCache.put(key, bitmap) }

    fun getBucket(bucket: WidgetBlurBucket, key: String): Bitmap? =
        synchronized(this) { bucketCache.get("${bucket.name}|$key") }

    fun putBucket(bucket: WidgetBlurBucket, key: String, bitmap: Bitmap) =
        synchronized(this) { bucketCache.put("${bucket.name}|$key", bitmap) }

    fun getCircle(key: String): Bitmap? = synchronized(this) { circleCache.get(key) }
    fun putCircle(key: String, bitmap: Bitmap) = synchronized(this) { circleCache.put(key, bitmap) }

    fun getBg(key: String): Bitmap? = synchronized(this) { bgCache.get(key) }
    fun putBg(key: String, bitmap: Bitmap) = synchronized(this) { bgCache.put(key, bitmap) }

    fun hasAllCardVariants(key: String): Boolean =
        getCircle(key) != null && WidgetBlurBucket.entries.all { getBucket(it, key) != null }

    fun trimMemory(aggressive: Boolean) = synchronized(this) {
        if (aggressive) {
            cardCache.evictAll()
            bucketCache.evictAll()
            circleCache.evictAll()
            bgCache.evictAll()
        } else {
            bucketCache.trimToSize(bucketCache.maxSize() / 2)
            bgCache.trimToSize(bgCache.maxSize() / 2)
        }
    }
}

/**
 * Base AppWidgetProvider supporting all 7 sizes:
 * - 2x2: Compact blurred background layout
 * - 4x2 & 3x2: Classic horizontal with multi-stop progressive blur artwork card
 * - 2x4 & 2x3: Vertical card with multi-stop progressive blur
 * - 4x4 & 3x4: Deluxe large card with multi-stop progressive blur
 */
abstract class ObsidianWidgetProvider : AppWidgetProvider() {

    companion object {
        const val ACTION_PLAY_PAUSE = "com.varun.obsidian.widget.ACTION_PLAY_PAUSE"
        const val ACTION_NEXT = "com.varun.obsidian.widget.ACTION_NEXT"
        const val ACTION_PREV = "com.varun.obsidian.widget.ACTION_PREV"

        private val coroutineScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

        /**
         * Resolves the PlaybackController singleton across components.
         */
        fun getPlaybackController(context: Context): PlaybackController? {
            PlaybackController.instance?.let { return it }
            return runCatching {
                dagger.hilt.android.EntryPointAccessors.fromApplication(
                    context.applicationContext,
                    WidgetEntryPoint::class.java
                ).playbackController()
            }.getOrNull()
        }

        /**
         * Broadcasts a state update to all active Obsidian widgets across all sizes.
         */
        fun updateAll(context: Context, state: PlaybackState? = null) {
            val appWidgetManager = AppWidgetManager.getInstance(context)
            val currentState = state ?: getPlaybackController(context)?.playbackState?.value ?: PlaybackState()

            val artUri = currentState.nowPlaying.artworkUri
            // Persist valid playback metadata & bitmaps to disk so widgets survive app closure
            if (!currentState.nowPlaying.title.isNullOrBlank()) {
                val cardBitmap = artUri?.let { WidgetBitmapCache.getCard(it) }
                val circleBitmap = artUri?.let { WidgetBitmapCache.getCircle(it) }
                val bucketBitmaps = artUri?.let { uri ->
                    WidgetBlurBucket.entries.mapNotNull { b -> WidgetBitmapCache.getBucket(b, uri)?.let { b to it } }.toMap()
                } ?: emptyMap()
                WidgetPersistence.saveState(context, currentState, cardBitmap, circleBitmap, bucketBitmaps)
            }

            // Immediately load crystal-clear Ultra HD artwork when track changes
            if (!artUri.isNullOrBlank() && !WidgetBitmapCache.hasAllCardVariants(artUri)) {
                ensureArtCachedAsync(context, artUri, currentState) {
                    broadcastUpdate(context, appWidgetManager)
                }
            }

            broadcastUpdate(context, appWidgetManager)
        }

        internal fun ensureArtCachedAsync(
            context: Context,
            artUri: String,
            state: PlaybackState,
            onReady: () -> Unit,
        ) {
            coroutineScope.launch {
                val rawBitmap = WidgetImageProcessor.loadArtworkBitmap(context, artUri, 640)
                if (rawBitmap != null) {
                    val generated = withContext(Dispatchers.Default) {
                        val circle = WidgetImageProcessor.createCircularArtwork(rawBitmap, 200)
                        val card = WidgetImageProcessor.createMultiStopProgressiveBlurCard(rawBitmap, 500, 500)
                        val buckets = WidgetBlurBucket.entries.associateWith { bucket ->
                            WidgetImageProcessor.createMultiStopElementsBlurCard(
                                source = rawBitmap,
                                targetWidth = bucket.width,
                                targetHeight = bucket.height,
                                stops = bucket.stops(),
                                axis = bucket.blurAxis(),
                                cornerRadiusPx = bucket.cornerRadiusPx(),
                            )
                        }
                        Triple(card, circle, buckets)
                    }
                    WidgetBitmapCache.putCard(artUri, generated.first)
                    WidgetBitmapCache.putCircle(artUri, generated.second)
                    generated.third.forEach { (bucket, bmp) ->
                        WidgetBitmapCache.putBucket(bucket, artUri, bmp)
                    }
                    WidgetPersistence.saveState(context, state, generated.first, generated.second, generated.third)
                    onReady()
                }
            }
        }

        private fun broadcastUpdate(context: Context, appWidgetManager: AppWidgetManager) {
            val providerClasses = listOf(
                ObsidianMiniWidgetProvider::class.java,
                ObsidianStripWidgetProvider::class.java,
                ObsidianClassicWidgetProvider::class.java,
                ObsidianVerticalWidgetProvider::class.java,
                ObsidianDeluxeWidgetProvider::class.java
            )

            for (providerClass in providerClasses) {
                val componentName = ComponentName(context, providerClass)
                val ids = appWidgetManager.getAppWidgetIds(componentName)
                if (ids != null && ids.isNotEmpty()) {
                    val intent = Intent(context, providerClass).apply {
                        action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                        putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
                    }
                    context.sendBroadcast(intent)
                }
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_PLAY_PAUSE -> {
                val pendingResult = goAsync()
                coroutineScope.launch {
                    try {
                        val controller = getPlaybackController(context)
                        val isPlaying = controller?.playbackState?.value?.isPlaying == true
                        val hasActiveSession = controller?.hasActiveSession() == true

                        if (isPlaying) {
                            controller?.togglePlayPause()
                        } else if (hasActiveSession) {
                            controller?.resumePlayback()
                        } else {
                            // Player is idle or app was closed -> search YouTube Music for the track on the widget and play it fresh
                            val lastState = WidgetPersistence.getPersistedState(context)
                            val title = lastState?.title?.takeIf { it.isNotBlank() && !it.equals("Song title", ignoreCase = true) }
                                ?: controller?.playbackState?.value?.nowPlaying?.title?.takeIf { it.isNotBlank() && !it.equals("Song title", ignoreCase = true) }
                            val artist = lastState?.artist ?: controller?.playbackState?.value?.nowPlaying?.artist ?: "Obsidian Music"
                            val mediaId = lastState?.mediaId ?: controller?.playbackState?.value?.currentMediaItem?.mediaId

                            if (title != null) {
                                controller?.playSongFromWidget(
                                    title = title,
                                    artist = artist,
                                    mediaId = mediaId
                                )
                            } else {
                                controller?.togglePlayPause()
                            }
                        }
                    } catch (e: Exception) {
                        Log.e("ObsidianWidget", "Error handling ACTION_PLAY_PAUSE", e)
                    } finally {
                        delay(600)
                        pendingResult.finish()
                    }
                }
            }
            ACTION_NEXT -> {
                val pendingResult = goAsync()
                coroutineScope.launch {
                    try {
                        getPlaybackController(context)?.skipToNext()
                    } catch (e: Exception) {
                        Log.e("ObsidianWidget", "Error handling ACTION_NEXT", e)
                    } finally {
                        delay(400)
                        pendingResult.finish()
                    }
                }
            }
            ACTION_PREV -> {
                val pendingResult = goAsync()
                coroutineScope.launch {
                    try {
                        getPlaybackController(context)?.skipToPrevious()
                    } catch (e: Exception) {
                        Log.e("ObsidianWidget", "Error handling ACTION_PREV", e)
                    } finally {
                        delay(400)
                        pendingResult.finish()
                    }
                }
            }
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val controllerState = getPlaybackController(context)?.playbackState?.value
        val persisted = WidgetPersistence.getPersistedState(context)
        val state = if (controllerState != null && !controllerState.nowPlaying.title.isNullOrBlank()) {
            controllerState
        } else if (persisted != null) {
            PlaybackState(
                nowPlaying = NowPlayingState(
                    title = persisted.title,
                    artist = persisted.artist,
                    artworkUri = persisted.artworkUri
                ),
                isPlaying = false
            )
        } else {
            controllerState ?: PlaybackState()
        }

        val artUri = state.nowPlaying.artworkUri

        // 1. Immediately update all widgets with cached art or metadata
        for (appWidgetId in appWidgetIds) {
            val views = buildResponsiveRemoteViews(context, appWidgetId, state, appWidgetManager)
            appWidgetManager.updateAppWidget(appWidgetId, views)
        }

        // 2. Asynchronously load and generate 4K HD artwork if not cached
        if (!artUri.isNullOrBlank() && !WidgetBitmapCache.hasAllCardVariants(artUri)) {
            ensureArtCachedAsync(context, artUri, state) {
                for (appWidgetId in appWidgetIds) {
                    val updatedViews = buildResponsiveRemoteViews(context, appWidgetId, state, appWidgetManager)
                    appWidgetManager.updateAppWidget(appWidgetId, updatedViews)
                }
            }
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: android.os.Bundle?
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        val controllerState = getPlaybackController(context)?.playbackState?.value
        val persisted = WidgetPersistence.getPersistedState(context)
        val state = if (controllerState != null && !controllerState.nowPlaying.title.isNullOrBlank()) {
            controllerState
        } else if (persisted != null) {
            PlaybackState(
                nowPlaying = NowPlayingState(
                    title = persisted.title,
                    artist = persisted.artist,
                    artworkUri = persisted.artworkUri
                ),
                isPlaying = false
            )
        } else {
            controllerState ?: PlaybackState()
        }
        val views = buildResponsiveRemoteViews(context, appWidgetId, state, appWidgetManager)
        appWidgetManager.updateAppWidget(appWidgetId, views)
    }

    /**
     * Builds RemoteViews using Android 12+ responsive layout map when supported,
     * or selecting the primary layout for older versions.
     */
    protected abstract fun buildResponsiveRemoteViews(
        context: Context,
        appWidgetId: Int,
        state: PlaybackState,
        appWidgetManager: AppWidgetManager
    ): RemoteViews

    // ── Helper builders for each of the 7 supported sizes ──

    protected fun buildSmallViews(context: Context, state: PlaybackState): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_small_2x2)
        bindMetadata(context, views, state)
        bindControls(context, views, state)
        bindBucketArtwork(context, views, state, WidgetBlurBucket.SQUARE_COMPACT)
        return views
    }

    protected fun buildMedium4x2Views(context: Context, state: PlaybackState): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_medium_4x2)
        bindMetadata(context, views, state)
        bindControls(context, views, state)
        bindBucketArtwork(context, views, state, WidgetBlurBucket.WIDE)
        return views
    }

    protected fun buildMedium3x2Views(context: Context, state: PlaybackState): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_medium_3x2)
        bindMetadata(context, views, state)
        bindControls(context, views, state)
        bindBucketArtwork(context, views, state, WidgetBlurBucket.WIDE)
        return views
    }

    protected fun buildVertical2x4Views(context: Context, state: PlaybackState): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_vertical_2x4)
        bindMetadata(context, views, state)
        bindControls(context, views, state)
        bindBucketArtwork(context, views, state, WidgetBlurBucket.TALL)
        return views
    }

    protected fun buildVertical2x3Views(context: Context, state: PlaybackState): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_vertical_2x3)
        bindMetadata(context, views, state)
        bindControls(context, views, state)
        bindBucketArtwork(context, views, state, WidgetBlurBucket.TALL)
        return views
    }

    protected fun buildLarge4x4Views(context: Context, state: PlaybackState): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_large_4x4)
        bindMetadata(context, views, state)
        bindControls(context, views, state)
        bindBucketArtwork(context, views, state, WidgetBlurBucket.SQUARE_LARGE)
        return views
    }

    protected fun buildLarge3x4Views(context: Context, state: PlaybackState): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_large_3x4)
        bindMetadata(context, views, state)
        bindControls(context, views, state)
        bindBucketArtwork(context, views, state, WidgetBlurBucket.SQUARE_LARGE)
        return views
    }

    private fun buildViewForFormFactor(
        context: Context,
        state: PlaybackState,
        formFactor: WidgetCardFormFactor,
    ): RemoteViews = when (formFactor) {
        WidgetCardFormFactor.CARD_2X2 -> buildSmallViews(context, state)
        WidgetCardFormFactor.CARD_3X2 -> buildMedium3x2Views(context, state)
        WidgetCardFormFactor.CARD_4X2 -> buildMedium4x2Views(context, state)
        WidgetCardFormFactor.CARD_2X3 -> buildVertical2x3Views(context, state)
        WidgetCardFormFactor.CARD_2X4 -> buildVertical2x4Views(context, state)
        WidgetCardFormFactor.CARD_3X4 -> buildLarge3x4Views(context, state)
        WidgetCardFormFactor.CARD_4X4 -> buildLarge4x4Views(context, state)
    }

    /**
     * Unified responsive RemoteViews shared by all resizable card providers (2x2, 4x2, 2x4, 4x4)
     * so dragging any card widget directly in the launcher morphs smoothly between every card layout.
     */
    internal fun buildUnifiedCardRemoteViews(
        context: Context,
        appWidgetId: Int,
        state: PlaybackState,
        appWidgetManager: AppWidgetManager,
        defaultFormFactor: WidgetCardFormFactor,
    ): RemoteViews {
        val opts = appWidgetManager.getAppWidgetOptions(appWidgetId)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val reportedSizes = opts?.let {
                androidx.core.os.BundleCompat.getParcelableArrayList(
                    it,
                    AppWidgetManager.OPTION_APPWIDGET_SIZES,
                    SizeF::class.java,
                )
            }
            if (!reportedSizes.isNullOrEmpty()) {
                val viewMap = reportedSizes.distinct().associateWith { sz ->
                    buildViewForFormFactor(context, state, selectCardFormFactor(sz.width, sz.height))
                }
                return RemoteViews(viewMap)
            }
            val fallbackMap = mapOf(
                SizeF(100f, 95f) to buildSmallViews(context, state),
                SizeF(205f, 95f) to buildMedium3x2Views(context, state),
                SizeF(270f, 95f) to buildMedium4x2Views(context, state),
                SizeF(100f, 260f) to buildVertical2x3Views(context, state),
                SizeF(100f, 350f) to buildVertical2x4Views(context, state),
                SizeF(205f, 260f) to buildLarge3x4Views(context, state),
                SizeF(270f, 260f) to buildLarge4x4Views(context, state),
            )
            return RemoteViews(fallbackMap)
        }
        val minW = opts?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0) ?: 0
        val minH = opts?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0) ?: 0
        val target = if (minW > 0 && minH > 0) selectCardFormFactor(minW, minH) else defaultFormFactor
        return buildViewForFormFactor(context, state, target)
    }

    protected fun buildStrip4x1Views(context: Context, state: PlaybackState): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_strip_4x1)
        bindMetadata(context, views, state)
        bindControls(context, views, state)
        bindCircleArtwork(context, views, state)
        bindBucketArtwork(
            context = context,
            views = views,
            state = state,
            bucket = WidgetBlurBucket.PILL_4X1,
            viewId = R.id.widget_pill_bg_image,
            fallbackRes = R.drawable.widget_pill_bg,
        )
        return views
    }

    private fun bindCircleArtwork(context: Context, views: RemoteViews, state: PlaybackState) {
        val artUri = state.nowPlaying.artworkUri
        val circleBitmap = (artUri?.let { WidgetBitmapCache.getCircle(it) })
            ?: WidgetPersistence.getPersistedCircleBitmap(context)

        if (circleBitmap != null) {
            views.setImageViewBitmap(R.id.widget_art_image, circleBitmap)
        } else {
            views.setImageViewResource(R.id.widget_art_image, R.drawable.widget_art_preview_circle)
        }
    }

    private fun bindMetadata(context: Context, views: RemoteViews, state: PlaybackState) {
        val persisted = WidgetPersistence.getPersistedState(context)
        val title = state.nowPlaying.title?.takeIf { it.isNotBlank() }
            ?: persisted?.title?.takeIf { it.isNotBlank() }
            ?: "Song Title"
        val artist = state.nowPlaying.artist?.takeIf { it.isNotBlank() }
            ?: persisted?.artist?.takeIf { it.isNotBlank() }
            ?: "Obsidian Music"

        views.setTextViewText(R.id.widget_title, title)
        views.setTextViewText(R.id.widget_artist, artist)

        // Tapping the widget body, artwork, or background opens the player in MainActivity
        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("open_player", true)
        }
        val openAppPendingIntent = PendingIntent.getActivity(
            context,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        views.setOnClickPendingIntent(R.id.widget_click_area, openAppPendingIntent)
        views.setOnClickPendingIntent(R.id.widget_art_image, openAppPendingIntent)
        views.setOnClickPendingIntent(R.id.widget_art_container, openAppPendingIntent)
        views.setOnClickPendingIntent(android.R.id.background, openAppPendingIntent)
    }

    private fun bindControls(context: Context, views: RemoteViews, state: PlaybackState) {
        val playPauseIcon = if (state.isPlaying) R.drawable.ic_player_pause else R.drawable.ic_player_play
        views.setImageViewResource(R.id.widget_btn_play_pause, playPauseIcon)

        views.setOnClickPendingIntent(
            R.id.widget_btn_play_pause,
            createActionPendingIntent(context, ACTION_PLAY_PAUSE, 101)
        )
        views.setOnClickPendingIntent(
            R.id.widget_btn_next,
            createActionPendingIntent(context, ACTION_NEXT, 102)
        )
        views.setOnClickPendingIntent(
            R.id.widget_btn_prev,
            createActionPendingIntent(context, ACTION_PREV, 103)
        )
    }

    private fun bindArtwork(context: Context, views: RemoteViews, state: PlaybackState) {
        val artUri = state.nowPlaying.artworkUri
        val cardBitmap = (artUri?.let { WidgetBitmapCache.getCard(it) })
            ?: WidgetPersistence.getPersistedCardBitmap(context)

        if (cardBitmap != null) {
            views.setImageViewBitmap(R.id.widget_art_image, cardBitmap)
        } else {
            views.setImageViewResource(R.id.widget_art_image, R.drawable.widget_art_preview_black)
        }
    }

    private fun bindBucketArtwork(
        context: Context,
        views: RemoteViews,
        state: PlaybackState,
        bucket: WidgetBlurBucket,
        viewId: Int = R.id.widget_art_image,
        fallbackRes: Int = R.drawable.widget_art_preview_black,
    ) {
        val artUri = state.nowPlaying.artworkUri
        val cardBitmap = (artUri?.let { WidgetBitmapCache.getBucket(bucket, it) })
            ?: WidgetPersistence.getPersistedBucketBitmap(context, bucket)

        if (cardBitmap != null) {
            views.setImageViewBitmap(viewId, cardBitmap)
        } else {
            views.setImageViewResource(viewId, fallbackRes)
        }
    }

    private fun createActionPendingIntent(context: Context, action: String, requestCode: Int): PendingIntent {
        val intent = Intent(context, this::class.java).apply {
            this.action = action
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}

/**
 * Hilt EntryPoint to obtain PlaybackController when instance is not yet cached.
 */
@dagger.hilt.EntryPoint
@dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
interface WidgetEntryPoint {
    fun playbackController(): PlaybackController
}

// ─────────────────────────────────────────────────────────────────────────────
// Concrete Widget Providers - Isolated Layout Families (Pill is strictly 4x1)
// ─────────────────────────────────────────────────────────────────────────────

/**
 * 2x2 Mini Widget Provider (Resizes fluidly across all 7 card layouts)
 */
class ObsidianMiniWidgetProvider : ObsidianWidgetProvider() {
    override fun buildResponsiveRemoteViews(
        context: Context,
        appWidgetId: Int,
        state: PlaybackState,
        appWidgetManager: AppWidgetManager
    ): RemoteViews = buildUnifiedCardRemoteViews(
        context = context,
        appWidgetId = appWidgetId,
        state = state,
        appWidgetManager = appWidgetManager,
        defaultFormFactor = WidgetCardFormFactor.CARD_2X2,
    )
}

/**
 * 4x1 Strip Widget Provider (Pill Layout with Circular Artwork - strictly isolated)
 */
class ObsidianStripWidgetProvider : ObsidianWidgetProvider() {
    override fun buildResponsiveRemoteViews(
        context: Context,
        appWidgetId: Int,
        state: PlaybackState,
        appWidgetManager: AppWidgetManager
    ): RemoteViews {
        return buildStrip4x1Views(context, state)
    }
}

/**
 * 4x2 Classic Horizontal Widget Provider (Resizes fluidly across all 7 card layouts)
 */
class ObsidianClassicWidgetProvider : ObsidianWidgetProvider() {
    override fun buildResponsiveRemoteViews(
        context: Context,
        appWidgetId: Int,
        state: PlaybackState,
        appWidgetManager: AppWidgetManager
    ): RemoteViews = buildUnifiedCardRemoteViews(
        context = context,
        appWidgetId = appWidgetId,
        state = state,
        appWidgetManager = appWidgetManager,
        defaultFormFactor = WidgetCardFormFactor.CARD_4X2,
    )
}

/**
 * 2x4 Vertical Widget Provider (Resizes fluidly across all 7 card layouts)
 */
class ObsidianVerticalWidgetProvider : ObsidianWidgetProvider() {
    override fun buildResponsiveRemoteViews(
        context: Context,
        appWidgetId: Int,
        state: PlaybackState,
        appWidgetManager: AppWidgetManager
    ): RemoteViews = buildUnifiedCardRemoteViews(
        context = context,
        appWidgetId = appWidgetId,
        state = state,
        appWidgetManager = appWidgetManager,
        defaultFormFactor = WidgetCardFormFactor.CARD_2X4,
    )
}

/**
 * 4x4 Deluxe Large Widget Provider (Resizes fluidly across all 7 card layouts)
 */
class ObsidianDeluxeWidgetProvider : ObsidianWidgetProvider() {
    override fun buildResponsiveRemoteViews(
        context: Context,
        appWidgetId: Int,
        state: PlaybackState,
        appWidgetManager: AppWidgetManager
    ): RemoteViews = buildUnifiedCardRemoteViews(
        context = context,
        appWidgetId = appWidgetId,
        state = state,
        appWidgetManager = appWidgetManager,
        defaultFormFactor = WidgetCardFormFactor.CARD_4X4,
    )
}
