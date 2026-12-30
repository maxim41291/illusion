package com.illusion.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Transaction
import androidx.sqlite.db.SupportSQLiteQuery
import com.illusion.app.data.local.entity.MediaItemEntity
import com.illusion.app.domain.model.Category
import kotlinx.coroutines.flow.Flow

@Dao
interface MediaItemDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<MediaItemEntity>)

    @Query("SELECT * FROM media_items WHERE stableId = :stableId")
    suspend fun getById(stableId: String): MediaItemEntity?

    /** Как [getById], но только если источник элемента включён - для экранов, которые показывают
     * библиотеку (продолжить просмотр, история). Само воспроизведение ходит через [getById]:
     * элемент, открытый по прямой ссылке, прятать уже поздно и незачем. */
    @Query("SELECT * FROM media_items WHERE stableId = :stableId AND sourceId IN (SELECT id FROM smb_sources WHERE enabled = 1)")
    suspend fun getVisibleById(stableId: String): MediaItemEntity?

    @Query("DELETE FROM media_items")
    suspend fun deleteAll()

    @Query("DELETE FROM media_items WHERE sourceId = :sourceId")
    suspend fun deleteBySource(sourceId: Long)

    /** Сколько элементов библиотеки зависит от каждого источника - см. [com.illusion.app.ui.settings.SettingsSourcesCategory]. */
    @Query("SELECT sourceId, COUNT(*) AS itemCount FROM media_items GROUP BY sourceId")
    fun observeCountsBySource(): Flow<List<SourceItemCount>>

    // Эти три таблицы ссылаются на элементы по stableId, поэтому чистятся ДО самих элементов -
    // после удаления строк media_items подзапрос уже ничего не найдёт.
    @Query("DELETE FROM watch_progress WHERE mediaItemStableId IN (SELECT stableId FROM media_items WHERE sourceId = :sourceId)")
    suspend fun deleteWatchProgressBySource(sourceId: Long)

    @Query("DELETE FROM favorites WHERE mediaItemStableId IN (SELECT stableId FROM media_items WHERE sourceId = :sourceId)")
    suspend fun deleteFavoritesBySource(sourceId: Long)

    @Query("DELETE FROM thumbnail_sprites WHERE mediaItemStableId IN (SELECT stableId FROM media_items WHERE sourceId = :sourceId)")
    suspend fun deleteThumbnailSpritesBySource(sourceId: Long)

    // Элемент со скачанной копией не трогается ни одним из запросов ниже: файл на телефоне есть
    // и играет, даже если оригинал с сервера убрали.
    @Query("DELETE FROM watch_progress WHERE mediaItemStableId IN (:stableIds) AND mediaItemStableId NOT IN (SELECT stableId FROM downloads)")
    suspend fun deleteWatchProgressOf(stableIds: List<String>)

    @Query("DELETE FROM favorites WHERE mediaItemStableId IN (:stableIds) AND mediaItemStableId NOT IN (SELECT stableId FROM downloads)")
    suspend fun deleteFavoritesOf(stableIds: List<String>)

    @Query("DELETE FROM thumbnail_sprites WHERE mediaItemStableId IN (:stableIds) AND mediaItemStableId NOT IN (SELECT stableId FROM downloads)")
    suspend fun deleteThumbnailSpritesOf(stableIds: List<String>)

    @Query("DELETE FROM media_items WHERE stableId IN (:stableIds) AND stableId NOT IN (SELECT stableId FROM downloads)")
    suspend fun deleteItems(stableIds: List<String>): Int

    /**
     * Элементы, чьих файлов на сервере больше нет (см. LibraryScanner.pruneVanished), вместе с
     * прогрессом, избранным и спрайтами - тот же состав, что у [deleteSourceContent], и по той же
     * причине: без своего элемента они недостижимы. Не больше нескольких сотен id за вызов
     * (ограничение SQLite на число параметров). Возвращает число удалённых элементов.
     */
    @Transaction
    suspend fun deleteVanished(stableIds: List<String>): Int {
        deleteWatchProgressOf(stableIds)
        deleteFavoritesOf(stableIds)
        deleteThumbnailSpritesOf(stableIds)
        return deleteItems(stableIds)
    }

    /**
     * Всё, что осталось в библиотеке от одного источника. Ничего, кроме удаления источника,
     * элементы не удаляет - сканирование только добавляет и обновляет, - поэтому раньше удалённый
     * источник оставлял их навсегда: карточки видны, а открыть их нечем, потому что sourceId
     * больше ни на что не указывает. Прогресс, избранное и спрайты уходят вместе с элементами:
     * они адресуются по stableId, который без своего элемента недостижим, а новое сканирование
     * той же шары выдаст другие stableId (см. StableIdGenerator - в хеш входит sourceId).
     */
    @Transaction
    suspend fun deleteSourceContent(sourceId: Long) {
        deleteWatchProgressBySource(sourceId)
        deleteFavoritesBySource(sourceId)
        deleteThumbnailSpritesBySource(sourceId)
        deleteBySource(sourceId)
    }

    // actors/director are stored as a JSON string array (Converters.fromStringList) - matching
    // against a quoted name (`"Name"`) avoids a false positive on a name that's merely a substring
    // of another (e.g. "Anna" inside "Anna-Maria"). Filters at the DB level instead of pulling
    // every row into memory to filter in Kotlin (previously LibraryRepository.getFilmography did
    // a full getAll() scan, redundant with the one DetailsViewModel already does for the same item
    // just to compute which names are worth linking).
    @Query(
        """
        SELECT * FROM media_items
        WHERE sourceId IN (SELECT id FROM smb_sources WHERE enabled = 1) AND (actors LIKE '%"' || :name || '"%' OR director LIKE '%"' || :name || '"%')
        """
    )
    suspend fun getFilmography(name: String): List<MediaItemEntity>

    // Doubled CASE-per-direction (rather than a single expression whose ASC/DESC could flip at
    // runtime, which SQL has no syntax for) - for any given row, only the CASE matching both the
    // active :sort AND :ascending evaluates non-null, the others are NULL for every row alike
    // and so don't affect relative order, same trick the pre-existing single-direction version
    // already used per-column.
    @Query(
        """
        SELECT * FROM media_items WHERE category = :category AND isOrphanedDownload = 0 AND sourceId IN (SELECT id FROM smb_sources WHERE enabled = 1)
        ORDER BY
            CASE WHEN :sort = 'YEAR' AND :ascending THEN year END ASC,
            CASE WHEN :sort = 'YEAR' AND NOT :ascending THEN year END DESC,
            CASE WHEN :sort = 'RATING' AND :ascending THEN rating END ASC,
            CASE WHEN :sort = 'RATING' AND NOT :ascending THEN rating END DESC,
            CASE WHEN :sort = 'TITLE' AND :ascending THEN title END ASC,
            CASE WHEN :sort = 'TITLE' AND NOT :ascending THEN title END DESC,
            CASE WHEN :sort = 'DATE_ADDED' AND :ascending THEN dateAdded END ASC,
            CASE WHEN :sort = 'DATE_ADDED' AND NOT :ascending THEN dateAdded END DESC
        """
    )
    fun observeByCategory(category: Category, sort: String, ascending: Boolean): Flow<List<MediaItemEntity>>

    @Query("SELECT * FROM media_items WHERE isOrphanedDownload = 0 AND sourceId IN (SELECT id FROM smb_sources WHERE enabled = 1) ORDER BY dateAdded DESC LIMIT :limit")
    fun observeRecentlyAdded(limit: Int = 20): Flow<List<MediaItemEntity>>

    // Title/originalTitle matches are ranked first (rankMatch = 0), everything else (plot, actors,
    // seriesStableId, genre - kept broad on purpose so a search still finds a title by a
    // remembered plot detail, actor name, or genre) sorts after, alphabetically within each group.
    // Without this, a query that happens to appear mid-word in some unrelated item's plot (e.g.
    // "престиж" inside "престижные казино") ranked identically to an actual title match.
    //
    // :translatedGenre - some .nfo sources write genre in English ("Action"), others in Russian
    // ("Боевик"), with no normalization between them (see GenreTranslation.kt) - a Russian query
    // like "боевик" is resolved to its English equivalent by the caller and passed here too, so it
    // still matches English-tagged items. Null when the query isn't a known genre synonym at all,
    // in which case this OR branch is simply never true for any row.
    //
    // LIMIT 200: a one-letter query matched nearly the whole library and materialised every row
    // of it as a full entity on each keystroke; title matches come first, so the cut only ever
    // drops the tail of incidental plot/actor matches nobody scrolls to.
    @Query(
        """
        SELECT *, CASE WHEN title LIKE '%' || :query || '%' OR originalTitle LIKE '%' || :query || '%' THEN 0 ELSE 1 END AS rankMatch
        FROM media_items
        WHERE isOrphanedDownload = 0 AND sourceId IN (SELECT id FROM smb_sources WHERE enabled = 1) AND (
           title LIKE '%' || :query || '%'
           OR originalTitle LIKE '%' || :query || '%'
           OR plot LIKE '%' || :query || '%'
           OR actors LIKE '%' || :query || '%'
           OR seriesStableId LIKE '%' || :query || '%'
           OR genres LIKE '%' || :query || '%'
           OR tags LIKE '%' || :query || '%'
           OR (:translatedGenre IS NOT NULL AND genres LIKE '%' || :translatedGenre || '%')
        )
        ORDER BY rankMatch, title
        LIMIT 200
        """
    )
    fun search(query: String, translatedGenre: String?): Flow<List<MediaItemEntity>>

    @Query("SELECT * FROM media_items WHERE seriesStableId = :seriesStableId AND sourceId IN (SELECT id FROM smb_sources WHERE enabled = 1) ORDER BY seasonNumber, episodeNumber")
    fun observeEpisodes(seriesStableId: String): Flow<List<MediaItemEntity>>

    /** One-shot counterpart of [observeEpisodes], narrowed to a season - the intro detector needs
     * a neighbouring episode once, not a subscription. */
    @Query("SELECT * FROM media_items WHERE seriesStableId = :seriesStableId AND seasonNumber = :seasonNumber AND sourceId IN (SELECT id FROM smb_sources WHERE enabled = 1) ORDER BY episodeNumber")
    suspend fun getSeasonEpisodes(seriesStableId: String, seasonNumber: Int): List<MediaItemEntity>

    /** Which seasons the given items belong to - films and items without a season drop out. At most a few hundred ids per call (SQLite's bound-variable limit). */
    @Query("SELECT DISTINCT seriesStableId, seasonNumber FROM media_items WHERE stableId IN (:stableIds) AND seriesStableId IS NOT NULL AND seasonNumber IS NOT NULL")
    suspend fun getSeasonsOf(stableIds: List<String>): List<com.illusion.app.data.intro.SeasonKey>

    /** Which of the given items are films nobody has searched for credits yet - for the search that follows a scan. Same per-call id limit as [getSeasonsOf]. */
    @Query("SELECT stableId FROM media_items WHERE stableId IN (:stableIds) AND seriesStableId IS NULL AND outroStartMs IS NULL AND postCreditsScenesMs IS NULL AND postCreditsStartMs IS NULL")
    suspend fun getFilmsWithoutCredits(stableIds: List<String>): List<String>

    /** Every episode of a series, once - for the whole-series intro search. */
    @Query("SELECT * FROM media_items WHERE seriesStableId = :seriesStableId AND sourceId IN (SELECT id FROM smb_sources WHERE enabled = 1) ORDER BY seasonNumber, episodeNumber")
    suspend fun getSeriesEpisodes(seriesStableId: String): List<MediaItemEntity>

    /** .nfo <set>-based - Details' own "Другие части" row. */
    @Query("SELECT * FROM media_items WHERE collectionName = :collectionName AND isOrphanedDownload = 0 AND sourceId IN (SELECT id FROM smb_sources WHERE enabled = 1)")
    fun observeByCollection(collectionName: String): Flow<List<MediaItemEntity>>

    /** "<Name> (Коллекция)" NAS-folder-based - Details' own "Коллекция" row, deliberately separate from the .nfo-based [observeByCollection] above (see MediaItemEntity.folderCollectionName's own KDoc for why). */
    @Query("SELECT * FROM media_items WHERE folderCollectionName = :folderCollectionName AND isOrphanedDownload = 0 AND sourceId IN (SELECT id FROM smb_sources WHERE enabled = 1)")
    fun observeByFolderCollection(folderCollectionName: String): Flow<List<MediaItemEntity>>

    /** Every item that belongs to some folder-based collection, for the Home "Коллекции" row - grouped and reduced to one representative + a count per folderCollectionName in [LibraryRepository.observeCollections], not here, since that grouping logic is shared with nothing else SQL-side would make simpler. Deliberately narrower than a full-table observeAll() - most libraries have far fewer collection members than total items. Folder-based (not .nfo <set>-based) since that's the reliable, physically-organized signal a franchise-browsing row should key off. */
    @Query("SELECT * FROM media_items WHERE folderCollectionName IS NOT NULL AND isOrphanedDownload = 0 AND sourceId IN (SELECT id FROM smb_sources WHERE enabled = 1)")
    fun observeAllInFolderCollections(): Flow<List<MediaItemEntity>>

    @Query("SELECT * FROM media_items WHERE category = :category AND isOrphanedDownload = 0 AND sourceId IN (SELECT id FROM smb_sources WHERE enabled = 1)")
    suspend fun getByCategory(category: Category): List<MediaItemEntity>

    /**
     * Same rows [getByCategory] would return, further narrowed at the SQL level to only those
     * sharing at least one genre with the caller's dynamic OR list (built by
     * [com.illusion.app.data.repository.LibraryRepository.getSimilar]) - candidates sharing zero
     * genres never get materialized into a full [MediaItemEntity] at all, which is the expensive
     * part (JSON-decoding every TEXT column), not the WHERE clause itself. The precise "shares >=
     * N genres, ranked by rating" scoring still happens in Kotlin on this smaller candidate set -
     * genres being a JSON-array TEXT column (not a normalized join table) makes expressing that
     * exact threshold in SQL alone (e.g. via json_each) a bigger schema change than this narrowing
     * pass costs, for a "similar titles" list that's inherently fuzzy anyway.
     */
    @RawQuery
    suspend fun getByCategoryMatchingAnyGenre(query: SupportSQLiteQuery): List<MediaItemEntity>

    // Excludes orphaned-download recovery rows (see MediaItemEntity.isOrphanedDownload) - this
    // powers Home's random picks and several other broad "everything in the library" scans, none
    // of which a metadata-less recovered row should ever appear in. [getById] deliberately has no
    // such filter - Downloads/Player still need to find it by id directly.
    @Query("SELECT * FROM media_items WHERE isOrphanedDownload = 0 AND sourceId IN (SELECT id FROM smb_sources WHERE enabled = 1)")
    suspend fun getAll(): List<MediaItemEntity>

    /** What Home's random row needs to choose its cards, for every item [getAll] would return (same filters) - the chosen few are then read whole by [getByIds]. */
    @Query("SELECT stableId, seriesStableId, seasonNumber, episodeNumber, posterPath IS NOT NULL AS hasPoster FROM media_items WHERE isOrphanedDownload = 0 AND sourceId IN (SELECT id FROM smb_sources WHERE enabled = 1)")
    suspend fun getRandomPickCandidates(): List<RandomPickCandidate>

    /** Whole rows for a handful of ids, no visibility filter of its own - the caller has already chosen them from a filtered list. At most a few hundred ids per call (SQLite's bound-variable limit). */
    @Query("SELECT * FROM media_items WHERE stableId IN (:stableIds)")
    suspend fun getByIds(stableIds: List<String>): List<MediaItemEntity>

    /**
     * Narrow projections for callers that need one or two columns of every row. Reading whole
     * MediaItemEntity rows for these meant JSON-decoding a dozen TEXT columns per item across a
     * 3000+ row library, which is the actually expensive part - not the query.
     */
    @Query("SELECT tags FROM media_items WHERE tags IS NOT NULL AND tags != '[]' AND sourceId IN (SELECT id FROM smb_sources WHERE enabled = 1)")
    suspend fun getAllTags(): List<String>

    @Query("SELECT actors, director FROM media_items WHERE sourceId IN (SELECT id FROM smb_sources WHERE enabled = 1)")
    suspend fun getAllCredits(): List<CreditsProjection>

    @Query("SELECT sourceId, posterPath, fanartPath, episodeThumbPath FROM media_items")
    suspend fun getAllImagePaths(): List<ImagePathsProjection>

    @Query("SELECT * FROM media_items WHERE sourceId = :sourceId")
    suspend fun getBySource(sourceId: Long): List<MediaItemEntity>

    @Query("UPDATE media_items SET introStartMs = :startMs, introEndMs = :endMs WHERE stableId = :stableId")
    suspend fun setIntroMarkers(stableId: String, startMs: Long, endMs: Long)

    @Query("UPDATE media_items SET introStartMs = :startMs, introEndMs = :endMs WHERE seriesStableId = :seriesStableId AND seasonNumber = :seasonNumber")
    suspend fun setIntroMarkersForSeason(seriesStableId: String, seasonNumber: Int, startMs: Long, endMs: Long)

    @Query("UPDATE media_items SET introStartMs = NULL, introEndMs = NULL WHERE stableId = :stableId")
    suspend fun clearIntroMarkers(stableId: String)

    @Query("UPDATE media_items SET introStartMs = NULL, introEndMs = NULL WHERE seriesStableId = :seriesStableId AND seasonNumber = :seasonNumber")
    suspend fun clearIntroMarkersForSeason(seriesStableId: String, seasonNumber: Int)

    @Query("UPDATE media_items SET outroStartMs = :startMs WHERE stableId = :stableId")
    suspend fun setOutroMarker(stableId: String, startMs: Long)

    @Query("UPDATE media_items SET outroStartMs = :startMs WHERE seriesStableId = :seriesStableId AND seasonNumber = :seasonNumber")
    suspend fun setOutroMarkerForSeason(seriesStableId: String, seasonNumber: Int, startMs: Long)

    @Query("UPDATE media_items SET outroStartMs = NULL WHERE stableId = :stableId")
    suspend fun clearOutroMarker(stableId: String)

    /** Post-credits scenes are per item, not per season - see [MediaItemEntity.postCreditsStartMs]. */
    @Query("UPDATE media_items SET postCreditsStartMs = :firstStartMs, postCreditsScenesMs = :scenes WHERE stableId = :stableId")
    suspend fun setPostCreditsScenes(stableId: String, firstStartMs: Long?, scenes: String?)

    @Query("UPDATE media_items SET outroStartMs = NULL WHERE seriesStableId = :seriesStableId AND seasonNumber = :seasonNumber")
    suspend fun clearOutroMarkerForSeason(seriesStableId: String, seasonNumber: Int)
}

/** Сколько элементов принадлежит одному источнику - см. [MediaItemDao.observeCountsBySource]. */
data class SourceItemCount(
    val sourceId: Long,
    val itemCount: Int
)

/** One library row reduced to what choosing Home's random cards needs - see [MediaItemDao.getRandomPickCandidates]. */
data class RandomPickCandidate(
    val stableId: String,
    val seriesStableId: String?,
    val seasonNumber: Int?,
    val episodeNumber: Int?,
    val hasPoster: Boolean
)

/** Just the two credit columns - see [MediaItemDao.getAllCredits]. */
data class CreditsProjection(
    val actors: List<String>,
    val director: List<String>
)

/** Everything needed to build a Coil model, nothing else - see [MediaItemDao.getAllImagePaths]. */
data class ImagePathsProjection(
    val sourceId: Long,
    val posterPath: String?,
    val fanartPath: String?,
    val episodeThumbPath: String?
)
