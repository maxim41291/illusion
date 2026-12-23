package com.illusion.app.data.local.dao

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.illusion.app.data.local.entity.MediaItemEntity
import com.illusion.app.data.local.entity.WatchProgressEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface WatchProgressDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(progress: WatchProgressEntity)

    @Query("SELECT * FROM watch_progress WHERE mediaItemStableId = :stableId")
    suspend fun getForItem(stableId: String): WatchProgressEntity?

    @Query("SELECT * FROM watch_progress WHERE mediaItemStableId = :stableId")
    fun observeForItem(stableId: String): Flow<WatchProgressEntity?>

    @Query(
        """
        SELECT * FROM watch_progress
        WHERE watched = 0 AND positionMs > 0
        ORDER BY updatedAt DESC
        LIMIT :limit
        """
    )
    fun observeContinueWatching(limit: Int = 20): Flow<List<WatchProgressEntity>>

    @Query("SELECT * FROM watch_progress ORDER BY updatedAt DESC")
    fun observeHistory(): Flow<List<WatchProgressEntity>>

    /** Progress of one series' episodes only - the Details screen used to subscribe to the whole table for this. */
    @Query("SELECT w.* FROM watch_progress w JOIN media_items m ON m.stableId = w.mediaItemStableId WHERE m.seriesStableId = :seriesStableId")
    fun observeForSeries(seriesStableId: String): Flow<List<WatchProgressEntity>>

    /**
     * History rows together with their library item, in one query - the History screen used to ask
     * for each row's item separately on every change of the table. Same visibility rule as
     * [MediaItemDao.getVisibleById] (the item exists and its source is enabled), same order as
     * [observeHistory].
     */
    @Query(
        """
        SELECT m.*, w.positionMs AS progressPositionMs, w.durationMs AS progressDurationMs,
               w.watched AS progressWatched, w.updatedAt AS progressUpdatedAt
        FROM watch_progress w JOIN media_items m ON m.stableId = w.mediaItemStableId
        WHERE m.sourceId IN (SELECT id FROM smb_sources WHERE enabled = 1)
        ORDER BY w.updatedAt DESC
        """
    )
    fun observeVisibleHistory(): Flow<List<HistoryRow>>

    /** Все отметки разом - для объединения источников (см. [com.illusion.app.data.repository.progressTransfers]). */
    @Query("SELECT * FROM watch_progress")
    suspend fun getAll(): List<WatchProgressEntity>

    @Query("DELETE FROM watch_progress WHERE mediaItemStableId = :stableId")
    suspend fun deleteForItem(stableId: String)

    /** Fully watched titles that are films / that are episodes - the souvenir ticket's row and seat (see SecretCinemaDialog). */
    @Query("SELECT COUNT(*) FROM watch_progress w JOIN media_items m ON m.stableId = w.mediaItemStableId WHERE w.watched = 1 AND m.seriesStableId IS NULL")
    suspend fun countWatchedFilms(): Int

    @Query("SELECT COUNT(*) FROM watch_progress w JOIN media_items m ON m.stableId = w.mediaItemStableId WHERE w.watched = 1 AND m.seriesStableId IS NOT NULL")
    suspend fun countWatchedEpisodes(): Int

    @Query("DELETE FROM watch_progress")
    suspend fun deleteAll()
}

/** One row of [WatchProgressDao.observeVisibleHistory]: the item plus its progress columns under their own names. */
data class HistoryRow(
    @Embedded val item: MediaItemEntity,
    val progressPositionMs: Long,
    val progressDurationMs: Long,
    val progressWatched: Boolean,
    val progressUpdatedAt: Long
)
