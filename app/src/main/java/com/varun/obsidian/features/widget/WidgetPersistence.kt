package com.varun.obsidian.features.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.varun.obsidian.core.playback.PlaybackState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream

/**
 * Persists widget playback state and rendered bitmaps to disk
 * so home screen widgets retain track metadata and artwork
 * even when the app process is terminated or the device reboots.
 */
object WidgetPersistence {
    private const val TAG = "WidgetPersistence"
    private const val PREFS_NAME = "obsidian_widget_prefs"

    private const val KEY_TITLE = "last_title"
    private const val KEY_ARTIST = "last_artist"
    private const val KEY_ARTWORK_URI = "last_artwork_uri"
    private const val KEY_MEDIA_ID = "last_media_id"

    private const val CARD_FILE_NAME = "widget_last_card.png"
    private const val CIRCLE_FILE_NAME = "widget_last_circle.png"

    @Volatile private var cachedCardBitmap: Bitmap? = null
    @Volatile private var cachedCircleBitmap: Bitmap? = null
    private val cachedBucketBitmaps = java.util.concurrent.ConcurrentHashMap<WidgetBlurBucket, Bitmap>()

    private val ioScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    data class PersistedState(
        val title: String,
        val artist: String,
        val artworkUri: String?,
        val mediaId: String?
    )

    /**
     * Saves the latest valid playback state to disk.
     * Rejects empty/blank state so closing the app never wipes the saved track.
     */
    fun saveState(
        context: Context,
        state: PlaybackState,
        cardBitmap: Bitmap? = null,
        circleBitmap: Bitmap? = null,
        bucketBitmaps: Map<WidgetBlurBucket, Bitmap> = emptyMap(),
    ) {
        val title = state.nowPlaying.title?.trim()
        if (title.isNullOrBlank()) return // Do not overwrite with blank placeholder

        val artist = state.nowPlaying.artist?.trim() ?: "Obsidian Music"
        val artworkUri = state.nowPlaying.artworkUri
        val mediaId = state.currentMediaItem?.mediaId ?: state.nowPlaying.mediaId

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_TITLE, title)
            .putString(KEY_ARTIST, artist)
            .putString(KEY_ARTWORK_URI, artworkUri)
            .putString(KEY_MEDIA_ID, mediaId)
            .apply()

        if (cardBitmap != null && !cardBitmap.isRecycled) {
            cachedCardBitmap = cardBitmap
        }
        if (circleBitmap != null && !circleBitmap.isRecycled) {
            cachedCircleBitmap = circleBitmap
        }
        bucketBitmaps.forEach { (bucket, bmp) ->
            if (!bmp.isRecycled) cachedBucketBitmaps[bucket] = bmp
        }

        // Persist bitmaps asynchronously to avoid blocking
        ioScope.launch {
            if (cardBitmap != null && !cardBitmap.isRecycled) {
                saveBitmapToFile(context, cardBitmap, CARD_FILE_NAME)
            }
            if (circleBitmap != null && !circleBitmap.isRecycled) {
                saveBitmapToFile(context, circleBitmap, CIRCLE_FILE_NAME)
            }
            bucketBitmaps.forEach { (bucket, bmp) ->
                if (!bmp.isRecycled) {
                    saveBitmapToFile(context, bmp, bucket.fileName)
                }
            }
        }
    }

    /**
     * Reads the last persisted playback state from disk.
     */
    fun getPersistedState(context: Context): PersistedState? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val title = prefs.getString(KEY_TITLE, null) ?: return null
        val artist = prefs.getString(KEY_ARTIST, null) ?: "Obsidian Music"
        val artworkUri = prefs.getString(KEY_ARTWORK_URI, null)
        val mediaId = prefs.getString(KEY_MEDIA_ID, null)

        return PersistedState(title, artist, artworkUri, mediaId)
    }

    private fun decodePersistedBitmap(
        context: Context,
        cached: Bitmap?,
        fileName: String,
        onDecoded: (Bitmap) -> Unit,
    ): Bitmap? {
        cached?.takeIf { !it.isRecycled }?.let { return it }
        val file = File(context.filesDir, fileName)
        if (!file.exists() || file.length() == 0L) return null
        return runCatching {
            BitmapFactory.decodeFile(file.absolutePath)?.also(onDecoded)
        }.getOrNull()
    }

    /**
     * Loads the last cached card bitmap from disk.
     */
    fun getPersistedCardBitmap(context: Context): Bitmap? =
        decodePersistedBitmap(context, cachedCardBitmap, CARD_FILE_NAME) { cachedCardBitmap = it }

    fun getPersistedBucketBitmap(context: Context, bucket: WidgetBlurBucket): Bitmap? =
        decodePersistedBitmap(context, cachedBucketBitmaps[bucket], bucket.fileName) {
            cachedBucketBitmaps[bucket] = it
        }

    /**
     * Loads the last cached circular artwork bitmap from disk.
     */
    fun getPersistedCircleBitmap(context: Context): Bitmap? =
        decodePersistedBitmap(context, cachedCircleBitmap, CIRCLE_FILE_NAME) { cachedCircleBitmap = it }

    private fun saveBitmapToFile(context: Context, bitmap: Bitmap, fileName: String) {
        runCatching {
            val file = File(context.filesDir, fileName)
            val tempFile = File(context.filesDir, "$fileName.tmp")
            FileOutputStream(tempFile).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                out.flush()
            }
            if (tempFile.exists()) {
                if (file.exists()) file.delete()
                tempFile.renameTo(file)
            }
        }.onFailure { e ->
            Log.w(TAG, "Failed to persist widget bitmap $fileName: ${e.message}")
        }
    }
}
