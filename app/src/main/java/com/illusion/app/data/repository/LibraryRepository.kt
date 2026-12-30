package com.illusion.app.data.repository

import androidx.sqlite.db.SimpleSQLiteQuery
import com.illusion.app.data.local.dao.MediaItemDao
import com.illusion.app.data.local.entity.MediaItemEntity
import com.illusion.app.domain.model.Category
import com.illusion.app.domain.model.SortOrder
import com.illusion.app.domain.model.canonicalGenre
import com.illusion.app.domain.model.genreSynonyms
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

class LibraryRepository(private val dao: MediaItemDao) {

    suspend fun getAll(): List<MediaItemEntity> = dao.getAll()

    /** Элемент для экранов библиотеки - null, если его источник отключён. См. [MediaItemDao.getVisibleById]. */
    suspend fun getVisibleById(stableId: String): MediaItemEntity? = dao.getVisibleById(stableId)

    /** Tags of every item, still JSON-encoded per row - see [MediaItemDao.getAllTags]. */
    suspend fun getAllTags(): List<List<String>> = dao.getAllTags().map { json ->
        runCatching { kotlinx.serialization.json.Json.decodeFromString<List<String>>(json) }.getOrDefault(emptyList())
    }

    suspend fun getAllCredits(): List<com.illusion.app.data.local.dao.CreditsProjection> = dao.getAllCredits()

    suspend fun getAllImagePaths(): List<com.illusion.app.data.local.dao.ImagePathsProjection> = dao.getAllImagePaths()
    suspend fun getBySource(sourceId: Long): List<MediaItemEntity> = dao.getBySource(sourceId)
    suspend fun clearAll() = dao.deleteAll()

    /** См. [MediaItemDao.deleteSourceContent] - вызывается при удалении источника, чтобы его элементы не остались сиротами. */
    suspend fun deleteBySource(sourceId: Long) = dao.deleteSourceContent(sourceId)

    /** Сколько элементов библиотеки открывается через каждый источник, по его id. */
    fun observeItemCountsBySource(): Flow<Map<Long, Int>> =
        dao.observeCountsBySource().map { rows -> rows.associate { it.sourceId to it.itemCount } }
    fun observeByCategory(category: Category, sort: SortOrder, ascending: Boolean): Flow<List<MediaItemEntity>> =
        dao.observeByCategory(category, sort.name, ascending)

    /**
     * Same as [observeByCategory] but collapses every episode of a series down to a single
     * representative row (its earliest season/episode) - for a TV/cartoon-series library grid,
     * so browsing shows one card per show instead of one per episode. Only this representative's
     * own copy gets its title swapped for the show's name (derived from its folder) - elsewhere
     * (recently-added, filmography, similar) an episode should still show its own episode title.
     */
    fun observeSeriesGroupedByCategory(category: Category, sort: SortOrder, ascending: Boolean): Flow<List<MediaItemEntity>> =
        observeByCategory(category, sort, ascending).map { collapseSeriesToRepresentatives(it) }

    /** How many seasons/episodes each series representative stands for, keyed by that representative's stableId - a series card's most useful caption, and only computable while the un-collapsed episode list is still at hand. */
    fun observeSeriesCountsByCategory(category: Category, sort: SortOrder, ascending: Boolean): Flow<Map<String, SeriesCounts>> =
        observeByCategory(category, sort, ascending).map { countSeries(it) }

    /**
     * [observeSeriesGroupedByCategory] and [observeSeriesCountsByCategory] from ONE query: the
     * library's series tabs used to subscribe to both, so the same every-episode-of-the-category
     * query ran (and was decoded) twice, and both groupings ran on the main thread. The grouping
     * now runs on Default.
     */
    fun observeSeriesGroupedWithCounts(category: Category, sort: SortOrder, ascending: Boolean): Flow<Pair<List<MediaItemEntity>, Map<String, SeriesCounts>>> =
        observeByCategory(category, sort, ascending)
            .map { items -> collapseSeriesToRepresentatives(items) to countSeries(items) }
            .flowOn(Dispatchers.Default)

    private fun countSeries(items: List<MediaItemEntity>): Map<String, SeriesCounts> =
        items
            .filter { it.seriesStableId != null }
            .groupBy { it.seriesStableId }
            .values
            .mapNotNull { group ->
                val representative = group.minWith(compareBy({ it.seasonNumber ?: Int.MAX_VALUE }, { it.episodeNumber ?: Int.MAX_VALUE }))
                representative.stableId to SeriesCounts(
                    seasons = group.mapNotNull { it.seasonNumber }.distinct().size,
                    episodes = group.size
                )
            }
            .toMap()

    /** Collapses every episode of a series down to a single representative row (its earliest season/episode, title swapped for the show's own name) - [getRandom] applies the same rule to a narrow projection. Standalone (non-series) items pass through untouched. */
    private fun collapseSeriesToRepresentatives(items: List<MediaItemEntity>): List<MediaItemEntity> {
        val (episodes, standalone) = items.partition { it.seriesStableId != null }
        val representatives = episodes
            .groupBy { it.seriesStableId }
            .values
            .map { group ->
                val representative = group.minWith(compareBy({ it.seasonNumber ?: Int.MAX_VALUE }, { it.episodeNumber ?: Int.MAX_VALUE }))
                val seriesTitle = representative.seriesStableId?.substringAfterLast('\\')
                if (seriesTitle != null) representative.copy(title = seriesTitle) else representative
            }
        return standalone + representatives
    }

    fun observeRecentlyAdded(limit: Int = 20): Flow<List<MediaItemEntity>> =
        dao.observeRecentlyAdded(limit)

    /** Random pick for the Home screen's "Случайная подборка" row - one card per series (its earliest episode, retitled to the show's name), not one per individual episode, same collapsing as the library grids. */
    suspend fun getRandom(limit: Int = 20): List<MediaItemEntity> = withContext(Dispatchers.Default) {
        // Choosing happens on a narrow projection and only the chosen rows are read whole: this
        // used to load and JSON-decode the entire library as full entities (on the caller's main
        // thread) to show 20 cards. Same rules as collapseSeriesToRepresentatives, in the same
        // order: a series is its earliest episode, and it is that episode's poster that counts.
        val (episodes, standalone) = dao.getRandomPickCandidates().partition { it.seriesStableId != null }
        val representatives = episodes
            .groupBy { it.seriesStableId }
            .values
            .map { group -> group.minWith(compareBy({ it.seasonNumber ?: Int.MAX_VALUE }, { it.episodeNumber ?: Int.MAX_VALUE })) }
        // Без постера карточка в подборке - серая заглушка («Деревня дураков (Коллекция)»): случайный ряд не место для неё.
        val pickedIds = (standalone + representatives).filter { it.hasPoster }.shuffled().take(limit).map { it.stableId }
        if (pickedIds.isEmpty()) return@withContext emptyList()
        val byId = dao.getByIds(pickedIds).associateBy { it.stableId }
        pickedIds.mapNotNull { byId[it] }.map { item ->
            val seriesTitle = item.seriesStableId?.substringAfterLast('\\')
            if (seriesTitle != null) item.copy(title = seriesTitle) else item
        }
    }

    fun observeEpisodes(seriesStableId: String): Flow<List<MediaItemEntity>> =
        dao.observeEpisodes(seriesStableId)

    /** .nfo <set>-based - Details' own "Другие части" row. */
    fun observeByCollection(collectionName: String): Flow<List<MediaItemEntity>> =
        dao.observeByCollection(collectionName)

    /** "<Name> (Коллекция)" NAS-folder-based - Details' own "Коллекция" row. */
    fun observeByFolderCollection(folderCollectionName: String): Flow<List<MediaItemEntity>> =
        dao.observeByFolderCollection(folderCollectionName)

    /**
     * One card per collection for the Home "Коллекции" row - browsing a big franchise
     * folder (see LibraryScanner's own "(Коллекция)" folder support) as dozens of individual
     * poster cards buried the ones a user actually wants (e.g. "Капитан Марвел" lost somewhere
     * in 30+ MCU cards) with no way to jump straight to the whole set. Folder-based (not .nfo
     * <set>-based) - that's the reliable, physically-organized signal, per feedback distinct from
     * whatever a scraper happened to link together (see MediaItemEntity.folderCollectionName's
     * own KDoc). [representative] is whichever member has the earliest [MediaItemEntity.year]
     * (falls back to the first one found if none have a year) - same "earliest first" convention
     * [collapseSeriesToRepresentatives] already uses for a series' own representative card.
     */
    data class CollectionSummary(val name: String, val representative: MediaItemEntity, val itemCount: Int)

    fun observeCollections(): Flow<List<CollectionSummary>> =
        dao.observeAllInFolderCollections().map { items ->
            items.groupBy { it.folderCollectionName!! }
                .map { (name, members) ->
                    val representative = members.minByOrNull { it.year ?: Int.MAX_VALUE } ?: members.first()
                    CollectionSummary(name, representative, members.size)
                }
                .sortedBy { it.name }
        }

    fun search(query: String): Flow<List<MediaItemEntity>> =
        dao.search(query, com.illusion.app.domain.model.russianGenreToEnglish(query))

    suspend fun getById(stableId: String): MediaItemEntity? = dao.getById(stableId)

    suspend fun upsertAll(items: List<MediaItemEntity>) = dao.upsertAll(items)

    /** Removes items whose files are gone from the server - see [MediaItemDao.deleteVanished]. Returns how many went. */
    suspend fun deleteVanished(stableIds: List<String>): Int =
        stableIds.chunked(500).sumOf { dao.deleteVanished(it) }

    /** Other items in the same category sharing at least one genre with [item], for the "Похожие" block. */
    suspend fun getSimilar(item: MediaItemEntity, limit: Int = 12): List<MediaItemEntity> {
        if (item.genres.isEmpty()) return emptyList()
        val minShared = minOf(2, item.genres.size)
        // Widened with every known synonym across both languages (see GenreTranslation.kt) - a
        // genre written in English (this app's own TMDB add-media flow) must still find a
        // Russian-scraped candidate meaning the same genre, and vice versa. Over-fetches
        // (multiple LIKE variants per genre) rather than under-fetches; narrows to "shares at
        // least one genre" at the SQL level before the precise shares->=minShared scoring below -
        // see getByCategoryMatchingAnyGenre's KDoc for why the exact threshold itself still lives
        // in Kotlin.
        val genreVariants = item.genres.flatMap { genreSynonyms(it) }.distinct()
        val genreClauses = genreVariants.joinToString(" OR ") { "genres LIKE ?" }
        val args: Array<Any> = (listOf(item.category.name) + genreVariants.map { "%\"$it\"%" }).toTypedArray()
        val candidates = dao.getByCategoryMatchingAnyGenre(
            SimpleSQLiteQuery(
                "SELECT * FROM media_items WHERE category = ? AND ($genreClauses)" +
                    " AND sourceId IN (SELECT id FROM smb_sources WHERE enabled = 1)",
                args
            )
        )
        val itemGenresCanonical = item.genres.map { canonicalGenre(it) }.toSet()
        return candidates
            .asSequence()
            .filter { it.stableId != item.stableId }
            .filter { item.seriesStableId == null || it.seriesStableId != item.seriesStableId }
            // A candidate sharing the same imdb/tmdb id is the same title under a different file
            // (a re-encode, a copy in another SMB source) - not a recommendation, so it doesn't
            // belong in "Похожие" even if genres overlap.
            .filter { candidate ->
                (item.imdbId == null || candidate.imdbId != item.imdbId) &&
                    (item.tmdbId == null || candidate.tmdbId != item.tmdbId)
            }
            .distinctBy { it.seriesStableId ?: it.stableId }
            .map { candidate -> candidate to candidate.genres.count { genre -> canonicalGenre(genre) in itemGenresCanonical } }
            .filter { (_, shared) -> shared >= minShared }
            .sortedWith(compareByDescending<Pair<MediaItemEntity, Int>> { it.second }.thenByDescending { it.first.rating ?: 0.0 })
            .map { (candidate, _) -> candidate }
            .take(limit)
            .toList()
    }

    /** Everything a person appears in as an actor or director, for the filmography screen. */
    suspend fun getFilmography(personName: String): List<MediaItemEntity> =
        dao.getFilmography(personName)

    /**
     * Manual stand-in for the audio-fingerprint auto-detection that isn't built yet: the user
     * taps "mark end of intro" once, at the position where this episode's intro ends, and it's
     * assumed to start at 0 and be identical across the season (true for the overwhelming
     * majority of shows), so it's written to every episode in [item]'s season at once rather than
     * just this one. Re-marking from a later episode simply overwrites the season's marker.
     */
    suspend fun markIntroEnd(item: MediaItemEntity, endMs: Long) {
        val seriesId = item.seriesStableId
        val season = item.seasonNumber
        if (seriesId != null && season != null) {
            dao.setIntroMarkersForSeason(seriesId, season, 0L, endMs)
        } else {
            dao.setIntroMarkers(item.stableId, 0L, endMs)
        }
    }

    /**
     * Writes a full intro RANGE (not just an end) to ONE episode - what the automatic detector
     * produces. Not the whole season: a show with a cold open starts its theme at a different
     * second every episode, so a detected position is only true for the episode it was found in.
     * [markIntroEnd] stays as the manual path, where the user marks one point for the season.
     */
    suspend fun markIntroRangeForEpisode(item: MediaItemEntity, startMs: Long, endMs: Long) {
        dao.setIntroMarkers(item.stableId, startMs, endMs)
    }

    /** Episodes of one season, once - see [MediaItemDao.getSeasonEpisodes]. */
    suspend fun getSeasonEpisodes(seriesStableId: String, seasonNumber: Int): List<MediaItemEntity> =
        dao.getSeasonEpisodes(seriesStableId, seasonNumber)

    /** The distinct seasons the given items belong to - see [MediaItemDao.getSeasonsOf]. */
    suspend fun getSeasonsOf(stableIds: List<String>): List<com.illusion.app.data.intro.SeasonKey> =
        stableIds.chunked(500).flatMap { dao.getSeasonsOf(it) }.distinct()

    /** See [MediaItemDao.getFilmsWithoutCredits]. */
    suspend fun getFilmsWithoutCredits(stableIds: List<String>): List<String> =
        stableIds.chunked(500).flatMap { dao.getFilmsWithoutCredits(it) }

    /** Every episode of a series, once - see [MediaItemDao.getSeriesEpisodes]. */
    suspend fun getSeriesEpisodes(seriesStableId: String): List<MediaItemEntity> =
        dao.getSeriesEpisodes(seriesStableId)

    /** Undoes [markIntroEnd] - same single-item-vs-whole-season scoping. */
    suspend fun clearIntroMarkers(item: MediaItemEntity) {
        val seriesId = item.seriesStableId
        val season = item.seasonNumber
        if (seriesId != null && season != null) {
            dao.clearIntroMarkersForSeason(seriesId, season)
        } else {
            dao.clearIntroMarkers(item.stableId)
        }
    }

    /** Replaces this one item's post-credits scenes - see [MediaItemEntity.postCreditsScenesMs]. An empty list clears them. */
    suspend fun setPostCreditsScenes(item: MediaItemEntity, scenes: List<com.illusion.app.domain.model.PostCreditsScene>) {
        dao.setPostCreditsScenes(
            item.stableId,
            scenes.minOfOrNull { it.startMs },
            com.illusion.app.domain.model.encodePostCreditsScenes(scenes)
        )
    }

    /**
     * What the automatic search calls instead of [setPostCreditsScenes]: scenes the viewer marked
     * by hand stay. A manual mark has no end ([PostCreditsScene.endMs] is null); one that sits
     * within [MANUAL_SCENE_SAME_MS] of a found scene is that same scene and gives way to the found
     * one, any other is kept next to them. The search used to replace the whole list, so marking
     * the scene it had missed and then running it again threw the correction away.
     */
    suspend fun setDetectedPostCreditsScenes(item: MediaItemEntity, detected: List<com.illusion.app.domain.model.PostCreditsScene>) {
        val current = dao.getById(item.stableId) ?: item
        val manual = com.illusion.app.domain.model.parsePostCreditsScenes(current.postCreditsScenesMs, current.postCreditsStartMs)
            .filter { mark -> mark.endMs == null && detected.none { kotlin.math.abs(it.startMs - mark.startMs) < MANUAL_SCENE_SAME_MS } }
        setPostCreditsScenes(item, (detected + manual).sortedBy { it.startMs })
    }

    /**
     * Credits start for ONE episode only - what the automatic search writes. Episodes differ in
     * length, so a detected position is only true for the episode it was found in; the manual
     * [markCreditsStart] keeps its whole-season scope because one tap can't know better.
     */
    suspend fun markCreditsStartForEpisode(item: MediaItemEntity, startMs: Long) {
        dao.setOutroMarker(item.stableId, startMs)
    }

    /** Same idea as [markIntroEnd] but for the credits at the end of an episode - only a start is needed since credits run to EOF. */
    suspend fun markCreditsStart(item: MediaItemEntity, startMs: Long) {
        val seriesId = item.seriesStableId
        val season = item.seasonNumber
        if (seriesId != null && season != null) {
            dao.setOutroMarkerForSeason(seriesId, season, startMs)
        } else {
            dao.setOutroMarker(item.stableId, startMs)
        }
    }

    /** Undoes [markCreditsStart] - same single-item-vs-whole-season scoping. */
    suspend fun clearOutroMarker(item: MediaItemEntity) {
        val seriesId = item.seriesStableId
        val season = item.seasonNumber
        if (seriesId != null && season != null) {
            dao.clearOutroMarkerForSeason(seriesId, season)
        } else {
            dao.clearOutroMarker(item.stableId)
        }
    }
}

/** Season/episode totals behind one series card. */
data class SeriesCounts(val seasons: Int, val episodes: Int)

/** A hand-made mark this close to a detected scene's start is taken to be that scene. */
private const val MANUAL_SCENE_SAME_MS = 60_000L
