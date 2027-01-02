package com.illusion.app.ui.collection

import com.illusion.app.ui.common.glassBackdropSource
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.illusion.app.R
import com.illusion.app.data.repository.LibraryRepository
import com.illusion.app.ui.common.PosterCard
import com.illusion.app.ui.common.focusHighlight
import com.illusion.app.ui.common.posterGridColumns

/**
 * Плиточный список одной коллекции («Мстители», «Гарри Поттер», ...).
 *
 * Раньше карточка коллекции на главной открывала карточку своего представителя - первого фильма
 * франшизы, - и чтобы увидеть остальные части, приходилось листать ряд «Коллекция» внутри неё.
 * Теперь тап открывает саму коллекцию целиком, той же сеткой постеров, что и разделы библиотеки.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CollectionScreen(
    name: String,
    libraryRepository: LibraryRepository,
    onOpenItem: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    // Все коллекции в том же порядке, что и ряд «Коллекции» на главной: по ним листают свайпом,
    // не выходя назад. Пока список не прочитан (несколько миллисекунд), сетки нет вовсе - иначе
    // при возврате из карточки на миг показалась бы та коллекция, с которой входили.
    val summaries by remember(libraryRepository) { libraryRepository.observeCollections() }
        .collectAsState(initial = null)
    val names = summaries?.map { it.name }
    val startIndex = names?.indexOf(name) ?: -1
    // Коллекции нет в списке (источник отключён) - показываем её одну, без листания.
    val pages = if (names == null) null else if (startIndex >= 0) names else listOf(name)
    var currentPage by rememberSaveable { mutableIntStateOf(-1) }
    val shownName = pages?.getOrNull(currentPage) ?: name
    val shownCount = summaries?.firstOrNull { it.name == shownName }?.itemCount ?: 0

    val glass = com.illusion.app.ui.common.rememberScreenGlass()
    Scaffold(
        modifier = modifier,
        contentWindowInsets = com.illusion.app.ui.common.tvSafeContentWindowInsets(WindowInsets.safeDrawing),
        topBar = {
            TopAppBar(
                modifier = with(com.illusion.app.ui.common.GlassBars) { Modifier.top(glass) },
                colors = com.illusion.app.ui.common.glassTopAppBarColors(glass),
                windowInsets = com.illusion.app.ui.common.rememberLatchedStatusBarsInsets(),
                title = {
                    Column {
                        Text(shownName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (shownCount > 0) {
                            val count = stringResource(R.string.collection_movie_count, shownCount)
                            Text(
                                if (pages != null && pages.size > 1 && currentPage >= 0) {
                                    count + " · " + stringResource(R.string.collection_position, currentPage + 1, pages.size)
                                } else {
                                    count
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                navigationIcon = {
                    val backSource = remember { MutableInteractionSource() }
                    androidx.compose.foundation.layout.Box(modifier = with(com.illusion.app.ui.common.GlassBars) { Modifier.control(glass, start = 8.dp, end = 4.dp) }) {
                        IconButton(
                            onClick = onBack,
                            interactionSource = backSource,
                            modifier = Modifier.focusHighlight(backSource)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.details_back)
                            )
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        // Со стеклом сетка заходит под верхнюю панель: отступ под неё - внутри прокрутки.
        val topUnderBar = if (glass != null) innerPadding.calculateTopPadding() else 0.dp
        Box(
            modifier = Modifier.fillMaxSize().padding(
                if (glass == null) innerPadding else PaddingValues(bottom = innerPadding.calculateBottomPadding())
            )
        ) {
            if (pages != null) {
                val pagerState = rememberPagerState(
                    initialPage = (if (currentPage >= 0) currentPage else startIndex).coerceIn(0, pages.size - 1)
                ) { pages.size }
                LaunchedEffect(pagerState) {
                    snapshotFlow { pagerState.currentPage }.collect { currentPage = it }
                }
                HorizontalPager(
                    state = pagerState,
                    key = { pages[it] },
                    modifier = Modifier.fillMaxSize().let { if (glass != null) it.glassBackdropSource(glass) else it }
                ) { page ->
                    CollectionPage(
                        name = pages[page],
                        libraryRepository = libraryRepository,
                        topPadding = topUnderBar,
                        onOpenItem = onOpenItem
                    )
                }
            }
        }
    }
}

@Composable
private fun CollectionPage(
    name: String,
    libraryRepository: LibraryRepository,
    topPadding: Dp,
    onOpenItem: (String) -> Unit
) {
    val viewModel: CollectionViewModel = viewModel(
        key = name,
        factory = CollectionViewModel.factory(name, libraryRepository)
    )
    val items by viewModel.items.collectAsState()
    Box(Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            columns = posterGridColumns(),
            modifier = Modifier.fillMaxSize().focusGroup(),
            contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = topPadding, bottom = 88.dp)
        ) {
            items(items, key = { it.stableId }) { item ->
                PosterCard(
                    item = item,
                    onClick = { onOpenItem(item.stableId) },
                    modifier = Modifier.padding(4.dp)
                )
            }
        }
    }
}
