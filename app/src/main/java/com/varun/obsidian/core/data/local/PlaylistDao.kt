package com.varun.obsidian.core.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface PlaylistDao {
    @Query("""
        SELECT p.id, p.name, p.isLikedSongs, p.isDownloadFolder, p.coverArtUrl, 
               COALESCE((SELECT COUNT(*) FROM playlist_tracks pt WHERE pt.playlistId = p.id), 0) AS trackCount, 
               p.spotifyPlaylistId, p.syncState, p.syncProgress, p.syncTotal, p.lastPlayedTimestamp, p.customCoverUri, p.customOrder, p.restoreSourceOrderPending 
        FROM playlists p 
        WHERE p.isDownloadFolder = 0 
        ORDER BY p.isLikedSongs DESC, p.lastPlayedTimestamp DESC, p.id DESC
    """)
    fun getAllPlaylists(): Flow<List<PlaylistEntity>>

    @Query("""
        SELECT p.id, p.name, p.isLikedSongs, p.isDownloadFolder, p.coverArtUrl, 
               COALESCE((SELECT COUNT(*) FROM playlist_tracks pt WHERE pt.playlistId = p.id), 0) AS trackCount, 
               p.spotifyPlaylistId, p.syncState, p.syncProgress, p.syncTotal, p.lastPlayedTimestamp, p.customCoverUri, p.customOrder, p.restoreSourceOrderPending 
        FROM playlists p 
        WHERE p.isDownloadFolder = 0 
          AND (
              p.isLikedSongs = 1
              OR p.spotifyPlaylistId IS NOT NULL
              OR NOT EXISTS (
                  SELECT 1 FROM playlist_tracks pt 
                  WHERE pt.playlistId = p.id 
                    AND (pt.videoId LIKE 'content:%' OR pt.videoId LIKE 'file:%' OR pt.videoId LIKE '/%' OR pt.videoId LIKE 'local:%')
              )
              OR EXISTS (
                  SELECT 1 FROM playlist_tracks pt 
                  WHERE pt.playlistId = p.id 
                    AND NOT (pt.videoId LIKE 'content:%' OR pt.videoId LIKE 'file:%' OR pt.videoId LIKE '/%' OR pt.videoId LIKE 'local:%')
              )
          )
        ORDER BY p.isLikedSongs DESC, p.lastPlayedTimestamp DESC, p.id DESC
    """)
    fun getOnlinePlaylists(): Flow<List<PlaylistEntity>>

    @Query("""
        SELECT p.id, p.name, p.isLikedSongs, p.isDownloadFolder, p.coverArtUrl, 
               COALESCE((SELECT COUNT(*) FROM playlist_tracks pt WHERE pt.playlistId = p.id), 0) AS trackCount, 
               p.spotifyPlaylistId, p.syncState, p.syncProgress, p.syncTotal, p.lastPlayedTimestamp, p.customCoverUri, p.customOrder, p.restoreSourceOrderPending 
        FROM playlists p 
        WHERE p.isDownloadFolder = 0 
          AND p.isLikedSongs = 0
          AND p.spotifyPlaylistId IS NULL
          AND EXISTS (
              SELECT 1 FROM playlist_tracks pt 
              WHERE pt.playlistId = p.id 
                AND (pt.videoId LIKE 'content:%' OR pt.videoId LIKE 'file:%' OR pt.videoId LIKE '/%' OR pt.videoId LIKE 'local:%')
          )
          AND NOT EXISTS (
              SELECT 1 FROM playlist_tracks pt 
              WHERE pt.playlistId = p.id 
                AND NOT (pt.videoId LIKE 'content:%' OR pt.videoId LIKE 'file:%' OR pt.videoId LIKE '/%' OR pt.videoId LIKE 'local:%')
          )
        ORDER BY p.lastPlayedTimestamp DESC, p.id DESC
    """)
    fun getLocalPlaylists(): Flow<List<PlaylistEntity>>

    @Query("""
        SELECT p.id, p.name, p.isLikedSongs, p.isDownloadFolder, p.coverArtUrl, 
               COALESCE((SELECT COUNT(*) FROM playlist_tracks pt WHERE pt.playlistId = p.id), 0) AS trackCount, 
               p.spotifyPlaylistId, p.syncState, p.syncProgress, p.syncTotal, p.lastPlayedTimestamp, p.customCoverUri, p.customOrder, p.restoreSourceOrderPending 
        FROM playlists p 
        WHERE p.isDownloadFolder = 1 
        ORDER BY p.lastPlayedTimestamp DESC, p.id DESC
    """)
    fun getDownloadFolders(): Flow<List<PlaylistEntity>>

    @Query("SELECT * FROM playlists WHERE isDownloadFolder = 1 AND LOWER(TRIM(name)) = LOWER(TRIM(:name)) LIMIT 1")
    suspend fun getDownloadFolderByName(name: String): PlaylistEntity?

    @Query("SELECT * FROM playlists WHERE isDownloadFolder = 1 AND LOWER(TRIM(name)) = LOWER(TRIM(:name)) AND id != :excludeId LIMIT 1")
    suspend fun getOtherDownloadFolderByName(name: String, excludeId: Long): PlaylistEntity?

    @Query("SELECT * FROM playlists WHERE isLikedSongs = 1 LIMIT 1")
    suspend fun getLikedSongsPlaylist(): PlaylistEntity?

    // Project only the fields needed for complete Discover exclusions and taste signals.
    @Query("""
        SELECT t.videoId, t.title, t.artist, p.isLikedSongs AS liked, p.name AS playlist,
               COALESCE(p.spotifyPlaylistId, '') LIKE 'artist:%' AS artistCollection
        FROM playlist_tracks t INNER JOIN playlists p ON p.id = t.playlistId
        ORDER BY t.timestamp DESC, t.id DESC
    """)
    fun discoveryLibrary(): Flow<List<DiscoveryLibraryTrack>>

    @Insert
    suspend fun insertPlaylist(playlist: PlaylistEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTrackRow(track: PlaylistTrackEntity): Long

    @Transaction
    suspend fun insertTrack(track: PlaylistTrackEntity): Long {
        // A background import may finish after its playlist was deleted.
        if (getPlaylistByIdSync(track.playlistId) == null) return -1L
        if (isTrackInPlaylist(track.playlistId, track.videoId)) return -1L
        return insertTrackRow(track)
    }

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTrackRows(tracks: List<PlaylistTrackEntity>): List<Long>

    @Transaction
    suspend fun insertTracks(tracks: List<PlaylistTrackEntity>): List<Long> {
        val parent = tracks.firstOrNull()?.playlistId ?: return emptyList()
        require(tracks.all { it.playlistId == parent })
        if (getPlaylistByIdSync(parent) == null) return List(tracks.size) { -1L }
        return insertTrackRows(tracks)
    }

    @Transaction
    suspend fun refreshImportedLikes(
        playlistId: Long, incoming: List<PlaylistTrackEntity>, previous: Map<String, Long>
    ): Map<String, Long> {
        if (getLikedSongsPlaylist()?.id != playlistId || incoming.isEmpty()) return previous
        val current = getTracksForPlaylistSync(playlistId).associate { it.videoId to it.id }
        val remote = incoming.mapTo(hashSetOf()) { it.videoId }
        val (add, remove) = likeChanges(remote, previous, current)
        for (videoId in remove) removeTrack(playlistId, videoId, previous.getValue(videoId))
        val updated = previous.filterKeys { it in remote }.toMutableMap()
        val additions = incoming.filter { it.playlistId == playlistId && it.videoId in add }.distinctBy { it.videoId }
        if (additions.isNotEmpty()) {
            insertSourceTracks(additions).forEachIndexed { index, id -> updated[additions[index].videoId] = id }
        }
        updateTrackCount(playlistId)
        return updated
    }

    @Transaction
    suspend fun ensureLikedSongs(): Long = getLikedSongsPlaylist()?.id
        ?: insertPlaylist(PlaylistEntity(name = "Liked Songs", isLikedSongs = true))

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :playlistId AND occurrence != 0")
    suspend fun clearSourceTracks(playlistId: Long)

    @Insert
    suspend fun insertSourceTracks(tracks: List<PlaylistTrackEntity>): List<Long>

    @Transaction
    suspend fun replaceRemoteTracks(
        playlistId: Long, expectedTag: String, tracks: List<PlaylistTrackEntity>, coverUrl: String? = null,
        onlyIfEmpty: Boolean = false
    ): List<Long>? {
        val parent = getPlaylistByIdSync(playlistId) ?: return null
        if (parent.spotifyPlaylistId != expectedTag || parent.isDownloadFolder || parent.isLikedSongs) return null
        val current = getTracksForPlaylistSync(playlistId)
        val old = current.filter { it.occurrence != 0 }
        if (onlyIfEmpty && old.isNotEmpty()) return emptyList()
        val sourceSnapshot = orderedSnapshot(playlistId, current, tracks)
        // A requested restore is applied here, inside the sync's own transaction, so a sync that
        // fails, is cancelled or never runs leaves the custom order (and the flag) untouched.
        val restoring = parent.customOrder && parent.restoreSourceOrderPending
        val keepCustom = parent.customOrder && !restoring
        val ordered: Pair<List<PlaylistTrackEntity>, Map<Long, Int>> = when {
            keepCustom -> customSyncOrder(current, sourceSnapshot)
            restoring -> sourceSnapshot to restoredLocalPositions(current, sourceSnapshot)
            else -> sourceSnapshot to emptyMap<Long, Int>()
        }
        val snapshot = ordered.first
        val localPositions = ordered.second
        // With a custom order, rows are in source order but positions follow the user, so compare by row.
        val unchanged = if (keepCustom) {
            old.sortedBy { it.id } == snapshot.sortedBy { it.id }
        } else {
            old == snapshot
        }
        localPositions.forEach { (rowId, position) -> setTrackPosition(playlistId, rowId, position) }
        if (restoring) setCustomOrderState(playlistId, customOrder = false, restorePending = false)
        val results = if (unchanged) {
            List(snapshot.size) { -1L }
        } else {
            clearSourceTracks(playlistId)
            insertSourceTracks(snapshot).take(tracks.size).mapIndexed { index, id -> if (snapshot[index].id == 0L) id else -1L }
        }
        updateTrackCount(playlistId)
        val art = coverUrl?.takeIf { it.isNotBlank() }
            ?: getTopThumbnailsForPlaylist(playlistId).takeIf { it.isNotEmpty() }?.joinToString(",")
        if (parent.coverArtUrl != art) updateCoverArtUrl(playlistId, art)
        return results
    }

    @Transaction
    suspend fun commitRemotePlaylist(
        playlist: PlaylistEntity, expectedId: Long?, tracks: List<PlaylistTrackEntity>
    ): Pair<Long, List<Long>>? {
        val tag = requireNotNull(playlist.spotifyPlaylistId)
        if (getPlaylistBySpotifyId(tag)?.id != expectedId) return null
        val id = expectedId ?: insertPlaylist(playlist)
        val rows = checkNotNull(replaceRemoteTracks(id, tag, tracks, playlist.coverArtUrl))
        return id to rows
    }

    @Query("SELECT * FROM playlist_tracks WHERE playlistId = :playlistId ORDER BY sourcePosition, timestamp, id")
    fun getTracksForPlaylist(playlistId: Long): Flow<List<PlaylistTrackEntity>>

    @Query("UPDATE playlist_tracks SET sourcePosition = :position WHERE id = :rowId AND playlistId = :playlistId")
    suspend fun setTrackPosition(playlistId: Long, rowId: Long, position: Int)

    /**
     * Saves a user-chosen song order. Rows are identified by their row id, so a song that
     * appears twice keeps both copies. Rows added since the editor opened go after the
     * reordered ones, in their current order. Returns false when the playlist is gone.
     */
    @Transaction
    suspend fun reorderTracks(playlistId: Long, orderedRowIds: List<Long>): Boolean {
        if (getPlaylistByIdSync(playlistId) == null) return false
        val current = getTracksForPlaylistSync(playlistId).map { it.id }
        customOrder(current, orderedRowIds).forEachIndexed { position, rowId ->
            setTrackPosition(playlistId, rowId, position)
        }
        // A new hand-made order replaces any restore that was still waiting for a sync.
        setCustomOrderState(playlistId, customOrder = true, restorePending = false)
        return true
    }

    @Query("UPDATE playlists SET customOrder = :customOrder, restoreSourceOrderPending = :restorePending WHERE id = :playlistId")
    suspend fun setCustomOrderState(playlistId: Long, customOrder: Boolean, restorePending: Boolean)

    /** Asks the next successful source sync to bring back the provider's order. */
    @Query("UPDATE playlists SET restoreSourceOrderPending = 1 WHERE id = :playlistId AND customOrder = 1")
    suspend fun requestSourceOrderRestore(playlistId: Long)

    @Query("SELECT COUNT(*) FROM playlist_tracks WHERE playlistId = :playlistId")
    fun getTrackCountForPlaylist(playlistId: Long): Flow<Int>

    @Query("SELECT videoId FROM playlist_tracks WHERE playlistId = (SELECT id FROM playlists WHERE isLikedSongs = 1 LIMIT 1)")
    fun getLikedVideoIds(): Flow<List<String>>

    @Query("DELETE FROM playlist_tracks WHERE id = (SELECT id FROM playlist_tracks WHERE playlistId = :playlistId AND videoId = :videoId AND (:occurrenceId IS NULL OR id = :occurrenceId) ORDER BY sourcePosition, timestamp, id LIMIT 1)")
    suspend fun removeTrack(playlistId: Long, videoId: String, occurrenceId: Long?)

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :playlistId")
    suspend fun deleteTracksForPlaylist(playlistId: Long)
    
    @Query("UPDATE playlists SET trackCount = (SELECT COUNT(*) FROM playlist_tracks WHERE playlistId = :playlistId) WHERE id = :playlistId")
    suspend fun updateTrackCount(playlistId: Long)

    @Query("DELETE FROM playlists WHERE id = :playlistId")
    suspend fun deletePlaylist(playlistId: Long)

    @Query("UPDATE playlists SET name = :newName WHERE id = :playlistId")
    suspend fun renamePlaylist(playlistId: Long, newName: String)

    @Query("UPDATE playlists SET customCoverUri = :customCoverUri WHERE id = :playlistId")
    suspend fun updateCustomCoverUri(playlistId: Long, customCoverUri: String?)

    @Query("UPDATE playlists SET name = :newName, customCoverUri = :customCoverUri WHERE id = :playlistId")
    suspend fun updatePlaylistDetails(playlistId: Long, newName: String, customCoverUri: String?)

    @Query("UPDATE playlists SET lastPlayedTimestamp = :timestamp WHERE id = :playlistId")
    suspend fun updateLastPlayed(playlistId: Long, timestamp: Long)

    @Query("UPDATE playlists SET syncState = :state, syncTotal = :total, syncProgress = :progress WHERE id = :playlistId")
    suspend fun updateSyncState(playlistId: Long, state: String, progress: Int, total: Int)

    @Query("UPDATE playlists SET syncProgress = syncProgress + 1 WHERE id = :playlistId")
    suspend fun incrementSyncProgress(playlistId: Long)

    @Query("UPDATE playlists SET syncState = 'IDLE' WHERE isDownloadFolder = 1 AND syncState = 'SYNCING'")
    suspend fun resetStuckSyncingDownloadFolders(): Int

    @Query("SELECT COUNT(*) > 0 FROM playlist_tracks WHERE playlistId = :playlistId AND videoId = :videoId")
    suspend fun isTrackInPlaylist(playlistId: Long, videoId: String): Boolean

    @Query("""
        SELECT p.id, p.name, p.isLikedSongs, p.isDownloadFolder, p.coverArtUrl, 
               COALESCE((SELECT COUNT(*) FROM playlist_tracks pt WHERE pt.playlistId = p.id), 0) AS trackCount, 
               p.spotifyPlaylistId, p.syncState, p.syncProgress, p.syncTotal, p.lastPlayedTimestamp, p.customCoverUri, p.customOrder, p.restoreSourceOrderPending 
        FROM playlists p 
        WHERE p.id = :playlistId 
        LIMIT 1
    """)
    fun getPlaylistById(playlistId: Long): Flow<PlaylistEntity?>
    
    @Query("SELECT * FROM playlists WHERE id = :playlistId LIMIT 1")
    suspend fun getPlaylistByIdSync(playlistId: Long): PlaylistEntity?

    @Query("SELECT * FROM playlist_tracks WHERE playlistId = :playlistId ORDER BY sourcePosition, timestamp, id")
    suspend fun getTracksForPlaylistSync(playlistId: Long): List<PlaylistTrackEntity>

    @Query("SELECT * FROM playlist_tracks WHERE videoId != :currentId GROUP BY videoId ORDER BY RANDOM() LIMIT 12")
    suspend fun sampleLibraryTracks(currentId: String): List<PlaylistTrackEntity>

    @Query("SELECT COUNT(*) FROM playlist_tracks pt INNER JOIN playlists p ON pt.playlistId = p.id WHERE p.isDownloadFolder = 1 AND pt.videoId = :videoId AND p.id != :excludeFolderId")
    suspend fun getTrackUsageInOtherDownloadFolders(videoId: String, excludeFolderId: Long): Int

    @Query("SELECT thumbnailUrl FROM playlist_tracks WHERE playlistId = :playlistId ORDER BY sourcePosition, timestamp, id LIMIT 7")
    suspend fun getTopThumbnailsForPlaylist(playlistId: Long): List<String>

    @Query("UPDATE playlists SET coverArtUrl = :urls WHERE id = :playlistId")
    suspend fun updateCoverArtUrl(playlistId: Long, urls: String?)

    @Query("""
        UPDATE playlist_tracks
        SET title = :title,
            artist = :artist,
            thumbnailUrl = COALESCE(NULLIF(:thumbnailUrl, ''), thumbnailUrl)
        WHERE videoId = :videoId
          AND playlistId IN (SELECT id FROM playlists WHERE isDownloadFolder = 1)
    """)
    suspend fun updateDownloadFolderTrackMetadata(
        videoId: String,
        title: String,
        artist: String,
        thumbnailUrl: String,
    )

    // --- Spotify Data Engine Methods ---

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSpotifyTrack(track: TrackEntity): Long

    @Query("SELECT EXISTS(SELECT 1 FROM tracks WHERE id = :trackId)")
    suspend fun hasSpotifyTrack(trackId: String): Boolean

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPlaylistTrackCrossRefRow(crossRef: PlaylistTrackCrossRef)

    @Transaction
    suspend fun insertPlaylistTrackCrossRef(crossRef: PlaylistTrackCrossRef) {
        if (getPlaylistByIdSync(crossRef.playlistId) == null || !hasSpotifyTrack(crossRef.trackId)) {
            return
        }
        insertPlaylistTrackCrossRefRow(crossRef)
    }

    @Query("SELECT MAX(orderIndex) FROM playlist_track_cross_ref WHERE playlistId = :playlistId")
    suspend fun getMaxOrderIndex(playlistId: Long): Int?

    @Query("SELECT trackId FROM playlist_track_cross_ref WHERE playlistId = :playlistId")
    suspend fun getExistingTrackIdsForPlaylist(playlistId: Long): List<String>
    
    @Query("SELECT * FROM playlists WHERE isDownloadFolder = 0 AND spotifyPlaylistId = :spotifyId LIMIT 1")
    suspend fun getPlaylistBySpotifyId(spotifyId: String): PlaylistEntity?

    @Query("UPDATE playlists SET spotifyPlaylistId = :spotifyId WHERE id = :playlistId")
    suspend fun updateSpotifyPlaylistId(playlistId: Long, spotifyId: String)

    @Query("SELECT * FROM playlists WHERE isDownloadFolder = 0 AND LOWER(TRIM(name)) = LOWER(TRIM(:name)) LIMIT 1")
    suspend fun getPlaylistByName(name: String): PlaylistEntity?

    @Query("SELECT * FROM playlists WHERE isDownloadFolder = 0 AND LOWER(TRIM(name)) = LOWER(TRIM(:name)) AND id != :excludeId LIMIT 1")
    suspend fun getOtherPlaylistByName(name: String, excludeId: Long): PlaylistEntity?

    @Query("""
        SELECT p.* FROM playlists p 
        WHERE p.isDownloadFolder = 0 
          AND p.isLikedSongs = 0
          AND p.spotifyPlaylistId IS NULL
          AND LOWER(TRIM(p.name)) = LOWER(TRIM(:name))
          AND EXISTS (
              SELECT 1 FROM playlist_tracks pt 
              WHERE pt.playlistId = p.id 
                AND (pt.videoId LIKE 'content:%' OR pt.videoId LIKE 'file:%' OR pt.videoId LIKE '/%' OR pt.videoId LIKE 'local:%')
          )
          AND NOT EXISTS (
              SELECT 1 FROM playlist_tracks pt 
              WHERE pt.playlistId = p.id 
                AND NOT (pt.videoId LIKE 'content:%' OR pt.videoId LIKE 'file:%' OR pt.videoId LIKE '/%' OR pt.videoId LIKE 'local:%')
          )
        LIMIT 1
    """)
    suspend fun getLocalPlaylistByName(name: String): PlaylistEntity?

    @Transaction
    suspend fun upsertLocalPlaylistWithTracks(
        existingPlaylistId: Long?,
        newPlaylist: PlaylistEntity?,
        tracks: List<PlaylistTrackEntity>
    ): Long {
        val targetId = existingPlaylistId ?: insertPlaylist(requireNotNull(newPlaylist))
        val existingIds = if (existingPlaylistId != null) {
            getTracksForPlaylistSync(targetId).mapTo(HashSet()) { it.videoId }
        } else {
            emptySet()
        }
        val newTracks = tracks
            .filter { it.videoId !in existingIds }
            .map { it.copy(playlistId = targetId) }
        if (newTracks.isNotEmpty()) {
            insertTracks(newTracks)
        }
        updateTrackCount(targetId)
        val thumbs = getTopThumbnailsForPlaylist(targetId)
        updateCoverArtUrl(targetId, if (thumbs.isEmpty()) null else thumbs.joinToString(","))
        return targetId
    }

    @Query("""
        SELECT p.id, p.name, p.isLikedSongs, p.isDownloadFolder, p.coverArtUrl, 
               COALESCE((SELECT COUNT(*) FROM playlist_tracks pt WHERE pt.playlistId = p.id), 0) AS trackCount, 
               p.spotifyPlaylistId, p.syncState, p.syncProgress, p.syncTotal, p.lastPlayedTimestamp, p.customCoverUri, p.customOrder, p.restoreSourceOrderPending 
        FROM playlists p 
        WHERE p.isDownloadFolder = 0 
          AND (
              p.isLikedSongs = 1
              OR p.spotifyPlaylistId IS NOT NULL
              OR NOT EXISTS (
                  SELECT 1 FROM playlist_tracks pt 
                  WHERE pt.playlistId = p.id 
                    AND (pt.videoId LIKE 'content:%' OR pt.videoId LIKE 'file:%' OR pt.videoId LIKE '/%' OR pt.videoId LIKE 'local:%')
              )
              OR EXISTS (
                  SELECT 1 FROM playlist_tracks pt 
                  WHERE pt.playlistId = p.id 
                    AND NOT (pt.videoId LIKE 'content:%' OR pt.videoId LIKE 'file:%' OR pt.videoId LIKE '/%' OR pt.videoId LIKE 'local:%')
              )
          )
        ORDER BY p.isLikedSongs DESC, p.lastPlayedTimestamp DESC, p.id DESC
    """)
    suspend fun getOnlinePlaylistsSync(): List<PlaylistEntity>

    @Query("""
        SELECT p.id, p.name, p.isLikedSongs, p.isDownloadFolder, p.coverArtUrl, 
               COALESCE((SELECT COUNT(*) FROM playlist_tracks pt WHERE pt.playlistId = p.id), 0) AS trackCount, 
               p.spotifyPlaylistId, p.syncState, p.syncProgress, p.syncTotal, p.lastPlayedTimestamp, p.customCoverUri, p.customOrder, p.restoreSourceOrderPending 
        FROM playlists p 
        WHERE p.isDownloadFolder = 0 
        ORDER BY p.isLikedSongs DESC, p.lastPlayedTimestamp DESC, p.id DESC
    """)
    suspend fun getAllLibraryPlaylistsSync(): List<PlaylistEntity>

    @Query("""
        DELETE FROM playlist_tracks 
        WHERE playlistId = :playlistId 
          AND length(videoId) != 11 AND (videoId LIKE 'VL%' OR videoId LIKE 'PL%' OR videoId LIKE 'MPRE%' OR videoId LIKE 'OLAK%')
    """)
    suspend fun cleanInvalidLikedTracks(playlistId: Long): Int

    @Query("SELECT spotifyPlaylistId FROM playlists WHERE isDownloadFolder = 0 AND spotifyPlaylistId IS NOT NULL")
    fun getSavedExternalPlaylistIds(): Flow<List<String>>
}

internal fun orderedSnapshot(
    playlistId: Long, old: List<PlaylistTrackEntity>, incoming: List<PlaylistTrackEntity>
): List<PlaylistTrackEntity> {
    val previous = old.associateBy { it.videoId to it.occurrence }
    val seen = HashMap<String, Int>()
    val rows = incoming.mapIndexed { position, row ->
        val ordinal = (seen[row.videoId] ?: 0) + 1
        seen[row.videoId] = ordinal
        val existing = previous[row.videoId to ordinal]
            ?: if (ordinal == 1) previous[row.videoId to -1] else null
        row.copy(
            playlistId = playlistId, id = existing?.id ?: 0L,
            timestamp = existing?.timestamp ?: row.timestamp,
            occurrence = ordinal, sourcePosition = position
        )
    }
    // v14 could not distinguish user-added videos from a removed provider row.
    // Keep unmatched rows as local additions, outside the source reconciliation counts.
    return rows + old.filter { it.occurrence == -1 && it.videoId !in seen && (it.videoId to 0) !in previous }
        .map { it.copy(occurrence = 0, sourcePosition = Int.MAX_VALUE) }
}

/**
 * Final row order for a custom reorder. [requested] is the order the user arranged; ids that
 * no longer exist are dropped, and rows the user never saw (added meanwhile) keep their
 * relative order at the end.
 */
internal fun customOrder(current: List<Long>, requested: List<Long>): List<Long> {
    val existing = current.toHashSet()
    val kept = requested.distinct().filter { it in existing }
    val keptSet = kept.toHashSet()
    return kept + current.filter { it !in keptSet }
}

/**
 * Sync result for a playlist the user arranged by hand. [current] is the playlist in its
 * displayed order and [sourceSnapshot] is what [orderedSnapshot] built from the provider.
 *
 * Songs still on the provider keep the user's positions, songs the provider removed are gone,
 * songs added on this phone stay where the user put them, and new provider songs go at the
 * end in provider order. The snapshot keeps its list order (callers match it to the incoming
 * tracks); only positions change. Also returns new positions for phone-added rows, which a
 * sync does not rewrite.
 */
internal fun customSyncOrder(
    current: List<PlaylistTrackEntity>, sourceSnapshot: List<PlaylistTrackEntity>
): Pair<List<PlaylistTrackEntity>, Map<Long, Int>> {
    val kept = sourceSnapshot.filter { it.id != 0L }.associateBy { it.id }
    val order = ArrayList<Long>(current.size + sourceSnapshot.size)
    val placed = HashSet<Long>()
    current.forEach { row ->
        val stillThere = row.id in kept || row.occurrence == 0
        if (stillThere && placed.add(row.id)) order += row.id
    }
    val positions = HashMap<Long, Int>()
    order.forEachIndexed { index, id -> positions[id] = index }
    var next = order.size
    val snapshot = sourceSnapshot.map { row ->
        val position = if (row.id != 0L) positions[row.id] ?: next++ else next++
        row.copy(sourcePosition = position)
    }
    val localPositions = current
        .filter { it.occurrence == 0 && it.id !in kept }
        .mapNotNull { row -> positions[row.id]?.takeIf { it != row.sourcePosition }?.let { row.id to it } }
        .toMap()
    return snapshot to localPositions
}

/**
 * Positions for phone-added rows when a custom order is dropped: back to the end, the place
 * new local songs get in a playlist that follows its source.
 */
internal fun restoredLocalPositions(
    current: List<PlaylistTrackEntity>, sourceSnapshot: List<PlaylistTrackEntity>
): Map<Long, Int> {
    val inSnapshot = sourceSnapshot.mapTo(HashSet()) { it.id }
    return current
        .filter { it.occurrence == 0 && it.id !in inSnapshot && it.sourcePosition != Int.MAX_VALUE }
        .associate { it.id to Int.MAX_VALUE }
}

internal fun likeChanges(
    remote: Set<String>, previous: Map<String, Long>, current: Map<String, Long>
): Pair<Set<String>, Set<String>> {
    if (remote.isEmpty()) return emptySet<String>() to emptySet()
    val add = remote - previous.keys - current.keys
    val remove = previous.keys.filterTo(hashSetOf()) { it !in remote && previous[it] == current[it] }
    return add to remove
}

data class DiscoveryLibraryTrack(
    val videoId: String, val title: String, val artist: String,
    val liked: Boolean, val artistCollection: Boolean, val playlist: String,
)
