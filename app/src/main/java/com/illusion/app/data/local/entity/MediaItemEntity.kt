package com.illusion.app.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.illusion.app.domain.model.Category

// Indices match MediaItemDao's actual WHERE clauses (observeByCategory, observeSeriesGroupedByCategory,
// observeByCollection, connectionInfoById-adjacent sourceId lookups) - added after the schema had been
// running full-table scans on a 3000+ row table since the first commit (see CLAUDE.md polish backlog).
@Entity(
    tableName = "media_items",
    indices = [
        Index("category"),
        Index("seriesStableId"),
        Index("collectionName"),
        Index("sourceId")
    ]
)
data class MediaItemEntity(
    @PrimaryKey val stableId: String,
    val sourceId: Long,
    val filePath: String,
    val category: Category,
    val title: String,
    val originalTitle: String?,
    val year: Int?,
    val genres: List<String>,
    val rating: Double?,
    val country: String?,
    val runtimeMinutes: Int?,
    val plot: String?,
    val director: List<String>,
    val actors: List<String>,
    val actorRoles: List<String> = emptyList(),
    val collectionName: String?,
    val posterPath: String?,
    val fanartPath: String?,
    val episodeThumbPath: String? = null,
    val seasonNumber: Int?,
    val episodeNumber: Int?,
    val seriesStableId: String?,
    val dateAdded: Long,
    val sizeBytes: Long,
    val subtitlePaths: List<String>,
    /** SMB path of a sibling trailer file ("<video>-trailer.ext" or bare "trailer.ext" in the same folder), if one was found during scanning. */
    val trailerPath: String? = null,
    val trailerSizeBytes: Long? = null,
    /** The video file's own SMB last-write-time, as of the scan that produced this row - lets a later rescan detect "this exact file, unchanged" and skip re-hashing/re-parsing it. */
    val lastModified: Long = 0L,
    /** Same idea as [lastModified] but for the sidecar .nfo (null if none exists) - an nfo edited without touching the video must still trigger a re-parse. */
    val nfoLastModified: Long? = null,
    val introStartMs: Long? = null,
    val introEndMs: Long? = null,
    /**
     * Where a post-credits scene starts, if this title has one (Marvel and friends). Marked by
     * hand per item - unlike an intro, it's a property of the one film, and there's no second
     * episode to compare against, so nothing can detect it automatically. Drives the "к сцене
     * после титров" banner and holds back the skip-credits/autoplay path until the scene is past.
     */
    val postCreditsStartMs: Long? = null,
    /**
     * Every post-credits scene of this title, once there can be more than one - see
     * [com.illusion.app.domain.model.parsePostCreditsScenes] for the format. Written by both the
     * manual marker and the automatic search (data/credits). [postCreditsStartMs] is kept in step
     * with the first scene and stays the fallback for marks made before this column existed.
     */
    val postCreditsScenesMs: String? = null,
    val mpaa: String? = null,
    val tagline: String? = null,
    val studio: String? = null,
    val premiered: String? = null,
    /** Series-level only (tvshow.nfo's <status>, e.g. "Continuing"/"Ended") - see [com.illusion.app.domain.model.statusLabel] for the Russian display mapping, never shown as-is. */
    val status: String? = null,
    val imdbId: String? = null,
    val tmdbId: String? = null,
    /** Kodi's separate freeform <tag> field - distinct from [genres], often left in whatever language the scraper that wrote them used. */
    val tags: List<String> = emptyList(),
    /**
     * True only for a synthetic row created by [com.illusion.app.data.repository.DownloadRepository.recoverOrphanedDownloads] -
     * a video file found sitting in the default downloads folder with no matching library row
     * (app data cleared, or reinstalled, while the downloaded file itself survived). Has no real
     * NAS source (sourceId is a sentinel, filePath is the local content:// Uri) and only enough
     * metadata (title/year guessed from the folder name) to show up in Downloads and be playable -
     * excluded from every ordinary library browse query (see MediaItemDao) so it never shows up
     * in Home/Library/Search looking like a real, fully-scanned title.
     */
    val isOrphanedDownload: Boolean = false,
    /** Real pixel dimensions read from the video container's own header during scanning (LibraryScanner.extractVideoFormat) - null if that read failed (corrupt/unsupported header, dropped connection) or hasn't run yet. Drives the resolution badge on Details ([com.illusion.app.domain.model.videoQualityLabel]). */
    val videoWidth: Int? = null,
    val videoHeight: Int? = null,
    /** Mirrors [introStartMs]/[introEndMs]'s manual-marking approach but for the credits at the END of an episode - runs to EOF so only a start is needed, not a range. Drives the "skip credits / next episode" banner (see PlayerViewModel.isWithinOutro). */
    val outroStartMs: Long? = null,
    /** Raw .nfo <edition> code (e.g. "DIRECTORS_CUT") - see [com.illusion.app.domain.model.editionLabel] for the Russian display mapping, never shown as-is. */
    val edition: String? = null,
    /**
     * A "<Name> (Коллекция)" NAS folder anywhere in this file's path (see LibraryScanner's
     * collectionFolderName) - kept SEPARATE from [collectionName] (which stays .nfo <set>-only
     * again, per feedback) rather than one field with folder winning, since Details wants two
     * distinct rows: "Другие части" for whatever the .nfo scraper linked together, and
     * "Коллекция" for however the files are actually organized on the NAS - these commonly
     * disagree (a reboot's own separate TMDB collection vs. the whole franchise folder), and
     * collapsing them into one value only ever showed one of the two.
     */
    val folderCollectionName: String? = null
)

/** True if any sidecar subtitle file follows the "forced" naming convention (e.g. "Movie.forced.srt") - the file itself isn't parsed, just its name. */
val MediaItemEntity.hasForcedSubtitles: Boolean
    get() = subtitlePaths.any { it.substringAfterLast('\\').contains("forced", ignoreCase = true) }

private val ISO_DATE = Regex("""\d{4}-\d{2}-\d{2}""")

/**
 * Ключ для расстановки по дате выхода: полная дата из .nfo (`yyyy-MM-dd`), а не один год - два
 * фильма одного года иначе вставали как попало (части одной франшизы, вышедшие в один год, шли
 * не по порядку). Если полной даты нет, фильм встаёт в конец своего года; без года - в самый конец.
 */
val MediaItemEntity.releaseSortKey: String
    get() {
        val date = premiered?.trim()?.take(10)?.takeIf { ISO_DATE.matches(it) }
        if (date != null) return date
        val y = year ?: return "9999-99-99"
        return "%04d-99-99".format(y)
    }

/** Порядок по дате выхода, от ранних к поздним; при равенстве - по названию. */
val byReleaseDate: Comparator<MediaItemEntity> = compareBy({ it.releaseSortKey }, { it.title })
