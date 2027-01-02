package com.illusion.app.ui.details

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.illusion.app.data.local.entity.DownloadEntity
import com.illusion.app.data.local.entity.DownloadStatus
import com.illusion.app.data.local.entity.MediaItemEntity
import com.illusion.app.data.local.entity.WatchProgressEntity
import com.illusion.app.data.player.AudioTrackProber
import com.illusion.app.data.repository.AudioTrackRepository
import com.illusion.app.data.repository.DownloadRepository
import com.illusion.app.data.repository.LibraryRepository
import com.illusion.app.data.repository.WatchProgressRepository
import com.illusion.app.work.WorkScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class DetailsUiState(
    val item: MediaItemEntity? = null,
    val similar: List<MediaItemEntity> = emptyList(),
    /** .nfo <set>-based - "Другие части". */
    val collection: List<MediaItemEntity> = emptyList(),
    /** "<Name> (Коллекция)" NAS-folder-based - "Коллекция", deliberately separate from [collection] above (see MediaItemEntity.folderCollectionName's own KDoc). */
    val folderCollection: List<MediaItemEntity> = emptyList(),
    val episodes: List<MediaItemEntity> = emptyList(),
    /** Director/actor names with more than one title in the library - only these are worth opening a filmography for. */
    val clickablePersons: Set<String> = emptySet(),
    val isLoading: Boolean = true,
    /** null = not probed yet (or probe failed/timed out); empty = probed, container had none. */
    val audioTracks: List<String>? = null
) {
    /** The show's own name, e.g. "Больница Питт (2025)" - the show folder, not this representative episode's own NFO title. */
    val seriesTitle: String?
        get() = item?.seriesStableId?.substringAfterLast('\\')
}

class DetailsViewModel(
    private val stableId: String,
    private val libraryRepository: LibraryRepository,
    private val watchProgressRepository: WatchProgressRepository,
    private val downloadRepository: DownloadRepository,
    private val audioTrackRepository: AudioTrackRepository,
    private val audioTrackProber: AudioTrackProber
) : ViewModel() {
    private val _state = MutableStateFlow(DetailsUiState())
    val state: StateFlow<DetailsUiState> = _state.asStateFlow()

    val isFavorite: StateFlow<Boolean> = watchProgressRepository.observeIsFavorite(stableId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val download: StateFlow<DownloadEntity?> = downloadRepository.observeForItem(stableId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** Every download in the app, keyed by item - used to show per-episode/season download state without a separate query per episode row. */
    val downloads: StateFlow<Map<String, DownloadEntity>> = downloadRepository.observeAll()
        .map { list -> list.associateBy { it.stableId } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    /** Which series this screen shows - known only once the item has loaded (see init); null for a film. */
    private val progressSeriesId = MutableStateFlow<String?>(null)

    /** Progress of this series' episodes by id - the episode list marks watched/started episodes from it, and a
     *  series' play button picks the episode to continue with (it used to always offer S1E1).
     *  Only the episodes of this series, and nothing at all for a film: it used to be the whole
     *  watch_progress table, re-read and re-mapped on the main thread by every open Details
     *  screen each time playback saved a position. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val allProgress: StateFlow<Map<String, WatchProgressEntity>> = progressSeriesId
        .flatMapLatest { seriesId ->
            if (seriesId == null) {
                flowOf(emptyMap<String, WatchProgressEntity>())
            } else {
                watchProgressRepository.observeSeriesProgress(seriesId)
                    .map { list: List<WatchProgressEntity> -> list.associateBy { entry -> entry.mediaItemStableId } }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap<String, WatchProgressEntity>())

    val watchProgress: StateFlow<WatchProgressEntity?> = watchProgressRepository.observeProgress(stableId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    init {
        viewModelScope.launch {
            val item = libraryRepository.getById(stableId)
            if (item == null) {
                _state.value = DetailsUiState(isLoading = false)
                return@launch
            }
            // Publish the item alone first, before the similar/collection/episodes queries below -
            // those were previously all awaited before the first state update, which kept `item`
            // null (and DetailsContent, so the poster's shared element, unmounted) for several
            // frames into the nav transition. Compose attaching the shared element mid-flight, once
            // that first update finally landed, read as the poster's entry animation running
            // smoothly and then visibly hitching partway through as its bounds got recalculated.
            _state.value = DetailsUiState(item = item, isLoading = false)
            progressSeriesId.value = item.seriesStableId
            val similar = libraryRepository.getSimilar(item)
            // Includes the current item itself now (not filtered out) - per feedback, seeing where
            // this one sits chronologically among the others is the whole point of the row.
            // MediaRow/PosterCard dim it and label it "Смотрите сейчас" instead of hiding it.
            val collection = item.collectionName
                ?.let { libraryRepository.observeByCollection(it).first() }
                ?.sortedWith(com.illusion.app.data.local.entity.byReleaseDate)
                ?: emptyList()
            val folderCollection = item.folderCollectionName
                ?.let { libraryRepository.observeByFolderCollection(it).first() }
                ?.sortedWith(com.illusion.app.data.local.entity.byReleaseDate)
                ?: emptyList()
            val episodes = item.seriesStableId
                ?.let { libraryRepository.observeEpisodes(it).first() }
                ?: emptyList()
            _state.update { it.copy(similar = similar, collection = collection, folderCollection = folderCollection, episodes = episodes) }
            // Independent launches (not sequential suspend calls in this same coroutine) - loadAudioTracks
            // can involve a real SMB round trip (audioTrackProber.probe), and clickable names were
            // waiting on that to finish first before their own (unrelated) library scan even started,
            // reported as "actors/director stopped being clickable right away like they used to".
            launch { loadAudioTracks(item) }
            launch { loadClickablePersons(item) }
        }
    }

    /** Which actors/directors have more than one title in the library - only these are worth opening a filmography for. A full-library scan, so it runs after the screen is already showing rather than gating [DetailsUiState.isLoading]. */
    private suspend fun loadClickablePersons(item: MediaItemEntity) {
        // One scan shared across every person on this item, rather than a separate
        // getFilmography() library scan per name - and only the two credit columns, not whole
        // rows, since the JSON decoding of every other TEXT column was the real cost. The
        // scan+count below is still real CPU work over the whole library (thousands of items) -
        // left on the caller's dispatcher (viewModelScope defaults to Main.immediate) it ran right
        // as the Details nav transition was still animating and dropped frames, reading as the
        // shared-element poster animation stuttering.
        val clickablePersons = withContext(Dispatchers.Default) {
            val credits = libraryRepository.getAllCredits()
            (item.director + item.actors).distinct()
                .filter { name -> credits.count { name in it.actors || name in it.director } > 1 }
                .toSet()
        }
        _state.update { it.copy(clickablePersons = clickablePersons) }
    }

    private suspend fun loadAudioTracks(item: MediaItemEntity) {
        val cached = audioTrackRepository.getForItem(item.stableId)
        if (cached != null) {
            _state.update { it.copy(audioTracks = cached.tracks) }
            return
        }
        val probed = audioTrackProber.probe(item.sourceId, item.filePath) ?: return
        audioTrackRepository.save(item.stableId, probed, System.currentTimeMillis())
        _state.update { it.copy(audioTracks = probed) }
    }

    /** Progress (0..1) of each automatic marker search on this title; null while it isn't queued or running. */
    private val _postCreditsScanProgress = MutableStateFlow<Float?>(null)
    val postCreditsScanProgress: StateFlow<Float?> = _postCreditsScanProgress.asStateFlow()
    private val _introScanProgress = MutableStateFlow<Float?>(null)
    val introScanProgress: StateFlow<Float?> = _introScanProgress.asStateFlow()
    private val _creditsScanProgress = MutableStateFlow<Float?>(null)
    val creditsScanProgress: StateFlow<Float?> = _creditsScanProgress.asStateFlow()
    private var markerScansObserved = false

    /**
     * Follows this title's automatic marker searches (IntroDetectWorker for a series,
     * PostCreditsDetectWorker for a film) - ones started here now, or still running from an earlier
     * visit. When one finishes, the item and its episodes are re-read so the result shows up
     * without leaving the screen. Needs the item loaded first: which searches exist depends on
     * whether this is a series.
     */
    fun observeMarkerScans(context: Context) {
        val item = _state.value.item ?: return
        if (markerScansObserved) return
        markerScansObserved = true
        val appContext = context.applicationContext
        val seriesId = item.seriesStableId
        if (seriesId == null) {
            follow(
                WorkScheduler.postCreditsDetectWorkInfo(appContext, stableId),
                _postCreditsScanProgress,
                com.illusion.app.work.PostCreditsDetectWorker.KEY_PROGRESS
            )
        } else {
            follow(
                WorkScheduler.seriesMarkerDetectWorkInfo(appContext, seriesId, credits = false),
                _introScanProgress,
                com.illusion.app.work.IntroDetectWorker.KEY_PROGRESS
            )
            follow(
                WorkScheduler.seriesMarkerDetectWorkInfo(appContext, seriesId, credits = true),
                _creditsScanProgress,
                com.illusion.app.work.IntroDetectWorker.KEY_PROGRESS
            )
        }
    }

    private fun follow(
        workInfo: kotlinx.coroutines.flow.Flow<androidx.work.WorkInfo?>,
        progress: MutableStateFlow<Float?>,
        progressKey: String
    ) {
        viewModelScope.launch {
            var wasActive = false
            workInfo.collect { info ->
                val active = info != null && !info.state.isFinished
                progress.value = if (active) info?.progress?.getFloat(progressKey, 0f) else null
                if (wasActive && !active) reloadMarkers()
                wasActive = active
            }
        }
    }

    private suspend fun reloadMarkers() {
        val fresh = libraryRepository.getById(stableId) ?: return
        val episodes = fresh.seriesStableId?.let { libraryRepository.observeEpisodes(it).first() }
        _state.update { it.copy(item = fresh, episodes = episodes ?: it.episodes) }
    }

    fun startPostCreditsScan(context: Context) {
        WorkScheduler.enqueuePostCreditsDetect(context.applicationContext, stableId)
    }

    /** Intro ([credits] = false) or credits (true) search over the whole series this screen shows. */
    fun startSeriesMarkerScan(context: Context, credits: Boolean) {
        val seriesId = _state.value.item?.seriesStableId ?: return
        WorkScheduler.enqueueSeriesMarkerDetect(context.applicationContext, seriesId, credits)
    }

    fun cancelSeriesMarkerScan(context: Context, credits: Boolean) {
        val seriesId = _state.value.item?.seriesStableId ?: return
        WorkScheduler.cancelSeriesMarkerDetect(context.applicationContext, seriesId, credits)
    }

    fun toggleFavorite() {
        viewModelScope.launch {
            watchProgressRepository.setFavorite(stableId, !isFavorite.value, System.currentTimeMillis())
        }
    }

    fun toggleWatched() {
        viewModelScope.launch {
            val item = _state.value.item ?: return@launch
            val alreadyWatched = watchProgress.value?.watched == true
            val durationMs = watchProgress.value?.durationMs?.takeIf { it > 0 }
                ?: (item.runtimeMinutes?.toLong()?.times(60_000L) ?: 0L)
            watchProgressRepository.setWatched(stableId, !alreadyWatched, durationMs, System.currentTimeMillis())
        }
    }

    fun startDownload(context: Context) {
        WorkScheduler.enqueueDownload(context, stableId)
    }

    /** Same as [startDownload] but for a different item (an episode row in this show's list, not the item this screen was opened for). */
    fun startDownload(context: Context, targetStableId: String) {
        WorkScheduler.enqueueDownload(context, targetStableId)
    }

    /** Downloads every episode in [episodeStableIds] that isn't already downloaded/downloading - re-enqueuing a completed download would otherwise restart it from scratch (`enqueueDownload` always replaces). */
    fun startSeasonDownload(context: Context, episodeStableIds: List<String>) {
        val current = downloads.value
        episodeStableIds
            .filter { id -> current[id]?.status.let { it == null || it == DownloadStatus.FAILED } }
            .forEach { id -> WorkScheduler.enqueueDownload(context, id) }
    }

    /** Cancels an in-progress download, or deletes a finished/failed one - either way the row and any partial file are gone. */
    fun removeDownload(context: Context) {
        removeDownload(context, stableId)
    }

    /** Same as [removeDownload] but for a different item (an episode row in this show's list, not the item this screen was opened for). */
    fun removeDownload(context: Context, targetStableId: String) {
        WorkScheduler.cancelDownload(context, targetStableId)
        viewModelScope.launch { downloadRepository.remove(targetStableId) }
    }

    /**
     * Deletes every completed download among [episodeStableIds] - the season-list counterpart to
     * [removeDownload]. Runs as one sequential batch in a single coroutine (not N detached
     * `launch` calls, one per episode) - a dozen concurrent Room writes racing each other proved
     * unreliable in practice (silently dropped a few rows under load), and a `runCatching` per
     * item means one failure can't derail the rest of the batch.
     */
    fun removeSeasonDownloads(context: Context, episodeStableIds: List<String>) {
        val current = downloads.value
        val idsToRemove = episodeStableIds.filter { id -> current[id]?.status == DownloadStatus.COMPLETED }
        viewModelScope.launch {
            idsToRemove.forEach { id ->
                WorkScheduler.cancelDownload(context, id)
                runCatching { downloadRepository.remove(id) }
            }
        }
    }

    companion object {
        fun factory(
            stableId: String,
            libraryRepository: LibraryRepository,
            watchProgressRepository: WatchProgressRepository,
            downloadRepository: DownloadRepository,
            audioTrackRepository: AudioTrackRepository,
            audioTrackProber: AudioTrackProber
        ) = viewModelFactory {
            initializer {
                DetailsViewModel(
                    stableId,
                    libraryRepository,
                    watchProgressRepository,
                    downloadRepository,
                    audioTrackRepository,
                    audioTrackProber
                )
            }
        }
    }
}
