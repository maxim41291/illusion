package com.illusion.app.work

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.illusion.app.R
import com.illusion.app.data.credits.CreditsDetector
import com.illusion.app.data.intro.AutoIntroQueue
import com.illusion.app.data.intro.Fingerprint
import com.illusion.app.data.intro.IntroDetector
import com.illusion.app.data.intro.TailFingerprint
import com.illusion.app.data.intro.findSharedIntro
import com.illusion.app.data.local.entity.MediaItemEntity
import com.illusion.app.data.repository.LibraryRepository
import com.illusion.app.data.repository.SmbSourceRepository
import com.illusion.app.data.smb.SmbClient

/**
 * Finds a series' title sequences or its credits (and the scenes after them) and writes the markers - the automatic
 * counterpart to the player's manual marking (see [IntroDetector] for how). Started from the
 * series' Details screen and always covers the whole series, season by season - or, after a
 * library scan, run unattended over the seasons that got new episodes ([drainQueue]).
 *
 * A worker rather than a view-model coroutine because it runs for minutes (episodes' opening or
 * closing minutes are pulled off the SMB share) and has to survive the screen closing or the user
 * switching apps mid-search. It reports only progress: what got marked is read back from Room by
 * whoever is showing it.
 */
class IntroDetectWorker(
    context: Context,
    params: WorkerParameters,
    private val libraryRepository: LibraryRepository,
    private val sourceRepository: SmbSourceRepository,
    private val smbClient: SmbClient
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (inputData.getBoolean(KEY_AUTO_QUEUE, false)) return drainQueue()
        val seriesId = inputData.getString(KEY_SERIES_ID) ?: return Result.failure()
        val bySeason = libraryRepository.getSeriesEpisodes(seriesId)
            .filter { it.seasonNumber != null && it.sizeBytes > 0 }
            .groupBy { it.seasonNumber!! }
            .toSortedMap()
            .mapValues { (_, episodes) -> episodes.sortedBy { it.episodeNumber ?: Int.MAX_VALUE } }
        if (bySeason.isEmpty()) return Result.failure()

        setProgress(workDataOf(KEY_PROGRESS to 0f))
        // Every episode is read now, not two per season - a long series runs past the ten minutes
        // a plain background job gets. Best effort: refused (app in the background), it just runs
        // as before.
        runCatching {
            setForeground(
                ScanNotifications.progressForegroundInfo(
                    applicationContext,
                    applicationContext.getString(R.string.marker_search_notification_text),
                    applicationContext.getString(R.string.marker_search_notification_title),
                    ScanNotifications.MARKER_SEARCH_NOTIFICATION_ID
                )
            )
        }
        val detector = IntroDetector(sourceRepository, smbClient)
        val found = if (inputData.getBoolean(KEY_CREDITS, false)) {
            detectCredits(detector, bySeason)
        } else {
            detectIntros(detector, bySeason)
        }
        return if (found == null || found == 0) Result.failure() else Result.success()
    }

    /**
     * The unattended run after a library scan: works through [AutoIntroQueue] one season at a
     * time - the intro if the season has none yet (it needs two episodes; the second one arriving
     * later queues the season again), then the credits of whichever episodes have no marker.
     * Always "succeeds" - nothing is waiting on the outcome, and a failure would cancel runs
     * appended behind this one; stopped mid-season, it asks to be retried and the season stays
     * queued.
     */
    private suspend fun drainQueue(): Result {
        val queue = AutoIntroQueue(applicationContext)
        val detector = IntroDetector(sourceRepository, smbClient)
        val pictureDetector = CreditsDetector(sourceRepository, smbClient)
        while (true) {
            if (isStopped) return Result.retry()
            val season = queue.peek() ?: return Result.success()
            // Away from home nothing can be read, and that would pass for "no intro, no credits" -
            // the season would leave the queue unsearched. Same check as the film half.
            if (!com.illusion.app.ui.common.isOnLocalNetwork(applicationContext)) return Result.retry()
            val episodes = libraryRepository.getSeasonEpisodes(season.seriesStableId, season.seasonNumber)
                .filter { it.sizeBytes > 0 }
                .sortedBy { it.episodeNumber ?: Int.MAX_VALUE }
            // Only the episodes that have no intro yet (a season of one finds nothing - its second
            // episode arriving later queues the season again).
            val intros = detectSeasonIntros(detector, season.seasonNumber, episodes, onlyUnmarked = true)
                ?: return Result.retry()
            Log.i(TAG, "auto intro S${season.seasonNumber} of ${season.seriesStableId}: $intros new markers")
            val credits = detectSeasonCredits(detector, pictureDetector, season.seasonNumber, episodes, onlyUnmarked = true)
                ?: return Result.retry()
            Log.i(TAG, "auto credits S${season.seasonNumber} of ${season.seriesStableId}: $credits new markers")
            queue.remove(season)
        }
    }

    /**
     * The intro search: fingerprints the opening minutes of EVERY episode, then matches each one
     * against a neighbour in its own season (intros change between seasons, so there's nothing to
     * share across them) and writes that episode's own range. It used to be one detection per
     * season, copied to every episode - wrong for any show with a cold open, where the theme
     * starts at a different second each time (Rick and Morty: every episode but the first got a
     * "skip intro" button in the middle of a scene). A run from the Details screen searches every
     * episode again and overwrites what it finds; an episode that matches neither neighbour keeps
     * whatever marker it had. Returns how many episodes got a marker, or null if stopped.
     */
    private suspend fun detectIntros(detector: IntroDetector, bySeason: Map<Int, List<MediaItemEntity>>): Int? {
        val total = bySeason.values.sumOf { it.size }
        var done = 0
        var found = 0
        for ((season, episodes) in bySeason) {
            found += detectSeasonIntros(detector, season, episodes, onlyUnmarked = false) {
                setProgressBlocking(++done / total.toFloat())
            } ?: return null
        }
        return found
    }

    /**
     * One season of [detectIntros]. With [onlyUnmarked] (the run after a library scan) only the
     * episodes without an intro marker are searched, and only they and their neighbours are
     * fingerprinted. Null if the work was stopped.
     */
    private suspend fun detectSeasonIntros(
        detector: IntroDetector,
        season: Int,
        episodes: List<MediaItemEntity>,
        onlyUnmarked: Boolean,
        onEpisodeDone: () -> Unit = {}
    ): Int? {
        val wanted = episodes.indices.filter { !onlyUnmarked || episodes[it].introEndMs == null }
        val needed = wanted.flatMap { listOf(it - 1, it, it + 1) }.toSet()
        val heads = arrayOfNulls<Fingerprint>(episodes.size)
        for (index in episodes.indices) {
            if (isStopped) return null
            if (index in needed) heads[index] = detector.headFingerprintOf(episodes[index]) { isStopped }
            onEpisodeDone()
        }
        if (isStopped) return null
        var found = 0
        for (index in wanted) {
            val own = heads[index] ?: continue
            val episode = episodes[index]
            // Next episode first, previous one as the fallback - same reasoning as the credits.
            val match = listOfNotNull(heads.getOrNull(index + 1), heads.getOrNull(index - 1)).firstNotNullOfOrNull { other ->
                findSharedIntro(own, other, diagnostics = { Log.i(TAG, "intro S${season}E${episode.episodeNumber}: $it") })
            } ?: continue
            libraryRepository.markIntroRangeForEpisode(episode, match.startMs, match.endMs)
            found++
        }
        return found
    }

    /**
     * The credits search: fingerprints the closing minutes of EVERY episode, then matches each one
     * against a neighbour in its own season and writes that episode's own credits start. Per
     * episode rather than one value for the season (the intro's scoping) because episodes differ
     * in length - a position found in one is wrong for the rest. An episode whose tail matches
     * neither neighbour (different closing music, an undecodable track) gets a second chance by
     * picture - a black roll running to the end of the file - and is left unmarked if that finds
     * nothing either. Returns how many episodes got a marker, or null if the work was stopped.
     */
    private suspend fun detectCredits(detector: IntroDetector, bySeason: Map<Int, List<MediaItemEntity>>): Int? {
        val pictureDetector = CreditsDetector(sourceRepository, smbClient)
        val total = bySeason.values.sumOf { it.size }
        var done = 0
        var found = 0
        for ((season, episodes) in bySeason) {
            found += detectSeasonCredits(detector, pictureDetector, season, episodes, onlyUnmarked = false) {
                setProgressBlocking(++done / total.toFloat())
            } ?: return null
        }
        return found
    }

    /**
     * One season of [detectCredits]. With [onlyUnmarked] (the run after a library scan) only the
     * episodes that have no credits marker yet are searched, and only their tails and their
     * neighbours' are fingerprinted - a season that gets one new episode a week shouldn't have all
     * of its episodes pulled off the share again each time. [onEpisodeDone] is called once per
     * episode of the season either way, for progress. Null if the work was stopped.
     */
    private suspend fun detectSeasonCredits(
        detector: IntroDetector,
        pictureDetector: CreditsDetector,
        season: Int,
        episodes: List<MediaItemEntity>,
        onlyUnmarked: Boolean,
        onEpisodeDone: () -> Unit = {}
    ): Int? {
        val wanted = episodes.indices.filter { !onlyUnmarked || episodes[it].outroStartMs == null }
        val needed = wanted.flatMap { listOf(it - 1, it, it + 1) }.toSet()
        val tails = arrayOfNulls<TailFingerprint>(episodes.size)
        for (index in episodes.indices) {
            if (isStopped) return null
            if (index in needed) tails[index] = detector.tailFingerprintOf(episodes[index]) { isStopped }
            onEpisodeDone()
        }
        if (isStopped) return null
        var found = 0
        for (index in wanted) {
            if (isStopped) return null
            val episode = episodes[index]
            val own = tails[index]
            // Nearest episodes first, then the rest of the season: a show uses a different
            // closing track now and then (a third of Rick and Morty matched neither neighbour),
            // and such an episode's neighbours still share theirs with someone further away.
            val byAudio = own?.let {
                tails.indices.filter { it != index && tails[it] != null }.sortedBy { kotlin.math.abs(it - index) }
                    .firstNotNullOfOrNull { otherIndex ->
                    val other = tails[otherIndex]!!
                    findSharedIntro(
                        own.fingerprint,
                        other.fingerprint,
                        maxDurationMs = IntroDetector.ANALYSIS_WINDOW_MS,
                        diagnostics = { Log.i(TAG, "credits S${season}E${episode.episodeNumber}: $it") }
                    )
                }?.let { match -> own.startMs + match.startMs }
            }
            // No shared closing music (whole seasons of the first real series this ran on use a
            // different track every episode), or no decodable audio at all: look for the black
            // roll itself instead. Skipped while something is playing - it needs the decoder.
            val startMs = byAudio
                ?: pictureDetector.detectEpisodeCreditsStart(episode) { isStopped }
                    ?.also { Log.i(TAG, "credits S${season}E${episode.episodeNumber}: by picture at $it ms") }
                ?: continue
            libraryRepository.markCreditsStartForEpisode(episode, startMs)
            found++
            // The credits don't have to run to the end of the file: what follows the roll may be
            // a scene (Rick and Morty has one in nearly every episode), and without a marker for
            // it "next episode" skips straight past it.
            val scenes = pictureDetector.detectEpisodeScenes(episode, startMs) { isStopped }
            if (!scenes.isNullOrEmpty()) {
                libraryRepository.setDetectedPostCreditsScenes(episode, scenes)
                Log.i(TAG, "credits S${season}E${episode.episodeNumber}: scenes $scenes")
            }
        }
        return found
    }

    // setProgress is suspending and the detector's callback isn't - progress here is a nicety on a
    // multi-minute job, so a dropped update is harmless and blocking the (background) worker thread
    // for it is not worth threading a coroutine scope through the detector.
    private fun setProgressBlocking(progress: Float) {
        runCatching { setProgressAsync(workDataOf(KEY_PROGRESS to progress)).get() }
    }

    companion object {
        const val KEY_SERIES_ID = "series_id"
        const val KEY_CREDITS = "credits"
        const val KEY_AUTO_QUEUE = "auto_queue"
        const val KEY_PROGRESS = "progress"
        private const val TAG = "IntroDetectWorker"
    }
}
