package com.illusion.app.ui.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.illusion.app.data.local.entity.MediaItemEntity
import com.illusion.app.data.local.entity.WatchProgressEntity
import com.illusion.app.data.repository.LibraryRepository
import com.illusion.app.data.repository.WatchProgressRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class HistoryEntry(val item: MediaItemEntity, val progress: WatchProgressEntity)

class HistoryViewModel(
    libraryRepository: LibraryRepository,
    private val watchProgressRepository: WatchProgressRepository
) : ViewModel() {
    // One JOIN instead of a getVisibleById() per history row on every change of the table - with
    // a few hundred rows that was a few hundred queries each time playback saved its position.
    val entries: StateFlow<List<HistoryEntry>> = watchProgressRepository.observeVisibleHistory()
        .map { rows ->
            rows.map { row ->
                HistoryEntry(
                    row.item,
                    WatchProgressEntity(
                        mediaItemStableId = row.item.stableId,
                        positionMs = row.progressPositionMs,
                        durationMs = row.progressDurationMs,
                        watched = row.progressWatched,
                        updatedAt = row.progressUpdatedAt
                    )
                )
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun deleteEntry(stableId: String) {
        viewModelScope.launch { watchProgressRepository.deleteHistoryEntry(stableId) }
    }

    fun clearAll() {
        viewModelScope.launch { watchProgressRepository.clearHistory() }
    }

    companion object {
        fun factory(libraryRepository: LibraryRepository, watchProgressRepository: WatchProgressRepository) =
            viewModelFactory {
                initializer { HistoryViewModel(libraryRepository, watchProgressRepository) }
            }
    }
}
