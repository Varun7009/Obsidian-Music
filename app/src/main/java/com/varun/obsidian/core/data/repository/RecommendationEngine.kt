package com.varun.obsidian.core.data.repository

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.varun.obsidian.core.music.SearchResult
import com.varun.obsidian.core.utils.TrackNormalizer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.File
import java.util.PriorityQueue
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.random.Random

internal fun SearchResult.recommendationTrack() =
    RecommendationTrack(videoId, title, uploader, albumName, recordingLanguage)

internal data class MlTrack(val name: String, val artists: String, val similarity: Double)

@Singleton
class RecommendationEngine @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private companion object {
        const val DB_NAME = "recommendations.db"
        const val FEATURE_COUNT = 15
        const val COLUMNS = "name, artists, year, f1, f2, f3, f4, f5, f6, f7, f8, f9, f10, f11, f12, f13, f14, f15"
    }

    private val discovery = Mutex()

    private fun getDbFile(): File {
        val file = File(context.filesDir, DB_NAME)
        if (!file.exists()) {
            val temp = File(context.filesDir, "$DB_NAME.tmp")
            try {
                context.assets.open(DB_NAME).use { input -> temp.outputStream().use { input.copyTo(it) } }
                check(temp.renameTo(file)) { "Failed to install recommendations database" }
            } finally {
                temp.delete()
            }
        }
        return file
    }

    /** Keep only the best candidates in memory. Title alone is too ambiguous to seed a vector. */
    internal suspend fun getRecommendations(
        limit: Int,
        seeds: List<RecommendationTrack>,
        excludeKeys: Set<String>,
        rotationSeed: Long = System.currentTimeMillis() / (1000L * 60L * 30L)
    ): List<MlTrack> = withContext(Dispatchers.IO) {
        if (seeds.isEmpty() || limit <= 0 || !discovery.tryLock()) return@withContext emptyList()
        try {
            SQLiteDatabase.openDatabase(getDbFile().path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                val sample = seeds.distinctBy { it.id }.take(128)
                val names = sample.map { it.title.trim() }.filter { it.isNotBlank() }.distinct()
                if (names.isEmpty()) return@use emptyList()
                val keys = sample.filter { it.artist.isNotBlank() }.mapTo(hashSetOf()) {
                    TrackNormalizer.createTrackKey(it.title, it.artist)
                }
                val vector = DoubleArray(FEATURE_COUNT)
                val years = mutableListOf<Int>()
                // The asset has an index on name. Do not scan its 170k rows when there is no match.
                val slots = names.joinToString(",") { "?" }
                db.rawQuery("SELECT $COLUMNS FROM tracks WHERE name IN ($slots)", names.toTypedArray()).use { c ->
                    while (c.moveToNext()) {
                        val key = TrackNormalizer.createTrackKey(c.getString(0).orEmpty(), c.getString(1).orEmpty())
                        if (!keys.remove(key)) continue
                        for (i in vector.indices) vector[i] += c.getDouble(3 + i)
                        years += c.getInt(2)
                    }
                }
                val magnitude = sqrt(vector.sumOf { it * it })
                if (magnitude == 0.0) return@use emptyList()
                val nearest = PriorityQueue(compareBy<MlTrack> { it.similarity })
                val capacity = limit * 4
                val random = Random(rotationSeed)
                val job = currentCoroutineContext()
                db.rawQuery("SELECT $COLUMNS FROM tracks", null).use { c ->
                    while (c.moveToNext()) {
                        if (c.position % 256 == 0) job.ensureActive()
                        var dot = 0.0
                        var norm = 0.0
                        for (i in vector.indices) {
                            val v = c.getDouble(3 + i)
                            dot += vector[i] * v
                            norm += v * v
                        }
                        if (norm <= 0.0 || dot <= 0.0) continue
                        val cosine = dot / (magnitude * sqrt(norm))
                        if (nearest.size == capacity && cosine + 0.035 < nearest.peek().similarity) continue
                        val year = c.getInt(2)
                        val era = years.count { abs(it - year) < 10 }.toDouble() / years.size
                        val score = cosine + era * 0.025 + random.nextDouble() * 0.01
                        if (nearest.size == capacity && score <= nearest.peek().similarity) continue
                        val name = c.getString(0).orEmpty()
                        val artist = c.getString(1).orEmpty()
                        if (name.isBlank() || artist.isBlank() ||
                            TrackNormalizer.createTrackKey(name, artist) in excludeKeys) continue
                        if (nearest.size == capacity) nearest.remove()
                        nearest.add(MlTrack(name, artist, score))
                    }
                }
                val counts = mutableMapOf<String, Int>()
                nearest.sortedByDescending { it.similarity }
                    .distinctBy { TrackNormalizer.createTrackKey(it.name, it.artists) }
                    .filter {
                        val artist = TrackNormalizer.normalizeArtist(it.artists.substringBefore(','))
                        counts[artist] = (counts[artist] ?: 0) + 1
                        counts.getValue(artist) <= 2
                    }.take(limit)
            }
        } finally {
            discovery.unlock()
        }
    }
}
