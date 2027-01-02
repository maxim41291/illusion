package com.illusion.app.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.platform.LocalLayoutDirection
import com.illusion.app.domain.model.UiMode
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.illusion.app.ui.common.glassBody
import com.illusion.app.ui.common.glassControl
import com.illusion.app.ui.common.glassScrollPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.illusion.app.R
import com.illusion.app.data.local.entity.MediaItemEntity
import com.illusion.app.ui.common.PerforationStrip
import com.illusion.app.ui.common.PosterCard
import com.illusion.app.ui.common.focusHighlight
import com.illusion.app.ui.common.formatWatchLeft
import com.illusion.app.ui.common.posterCardMinWidth
import com.illusion.app.ui.common.MenuShape

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    continueWatching: List<ContinueWatchingItem>,
    randomPicks: List<MediaItemEntity>,
    collections: List<com.illusion.app.data.repository.LibraryRepository.CollectionSummary>,
    onOpenCollection: (String) -> Unit,
    onRefreshRandomPicks: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenFavorites: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenItem: (String) -> Unit,
    onResumeItem: (String) -> Unit,
    hasNewContent: Boolean = false,
    onRescanNow: () -> Unit = {},
    onDismissNewContentBanner: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    // In landscape a punch-hole camera cutout sits on a side edge, not the top - the TopAppBar
    // below already dodges it via its own `windowInsets` param, but every carousel's title Row and
    // LazyRow contentPadding used a flat 16dp with no idea the cutout existed, so cards could sit
    // right behind (or under) it while the "иллюзион" title above correctly avoided it - reported
    // on-device as the poster cards starting noticeably further left than the title bar, cutout
    // visibly overlapping the leftmost card. TV-only: skip it entirely, same reasoning as
    // LibraryScreen's own identical cutoutPadding - a real TV Box has no physical camera and a real
    // Xiaomi TV Box confirmed reporting a large nonzero displayCutout inset anyway (an OEM quirk).
    val isTv = com.illusion.app.ui.common.LocalUiMode.current == UiMode.TV
    val cutoutPadding = if (isTv) PaddingValues(0.dp) else WindowInsets.displayCutout.asPaddingValues()
    val layoutDirection = LocalLayoutDirection.current
    val contentStartPadding = 16.dp + cutoutPadding.calculateStartPadding(layoutDirection)
    val contentEndPadding = 16.dp + cutoutPadding.calculateEndPadding(layoutDirection)
    val glass = com.illusion.app.ui.common.rememberScreenGlass()
    Scaffold(
        modifier = modifier,
        // Scaffold's own default (WindowInsets.systemBars) would otherwise reserve bottom
        // navigation-bar space a second time on top of what IllusionNavHost's outer Scaffold
        // already reserves for its real NavigationBar (same fix as LibraryScreen - see its own
        // comment on this line for the full explanation), leaving a dead gap between this
        // screen's scrollable content and the visible nav bar underneath it.
        contentWindowInsets = com.illusion.app.ui.common.tvSafeContentWindowInsets(),
        topBar = {
            TopAppBar(
                modifier = with(com.illusion.app.ui.common.GlassBars) { Modifier.top(glass) },
                colors = com.illusion.app.ui.common.glassTopAppBarColors(glass),
                windowInsets = com.illusion.app.ui.common.rememberLatchedStatusBarsInsets(),
                title = {
                    // Framed top/bottom by the same crimson perforated-strip motif as the splash
                    // wordmark (MainActivity.kt's AppSplashOverlay) and the launcher mark itself -
                    // width(IntrinsicSize.Min) makes the Column (and so the strips inside it, which
                    // fillMaxWidth) measure to the text's own width rather than the whole app bar.
                    // TV-only: NOT applied there - it forces the Column to always claim its full
                    // intrinsic width regardless of what TopAppBar actually has left to give it,
                    // which is fine on phone (title slot is always wide enough) but on TV the
                    // left NavigationRail eats real width first, so the title's forced full-size
                    // measurement silently overflowed INTO the 5 action icons instead of shrinking
                    // - confirmed on-device (the search icon overlapping the app name letters).
                    val isTv = com.illusion.app.ui.common.LocalUiMode.current == UiMode.TV
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = if (isTv) Modifier else Modifier.width(IntrinsicSize.Min)
                    ) {
                        PerforationStrip(
                            holeColor = MaterialTheme.colorScheme.surface,
                            modifier = Modifier.fillMaxWidth().height(2.dp)
                        )
                        Text(
                            stringResource(R.string.app_name).uppercase(),
                            modifier = Modifier.padding(vertical = 2.dp),
                            // Same face as the splash wordmark (MainActivity.kt's AppSplashOverlay)
                            // it flies in from - a plain default-style Text here made the landing
                            // read as a font/case swap rather than a clean touchdown. Smaller than
                            // the splash's 20sp and maxLines=1 - at that size, uppercase plus the
                            // same letter-spacing wrapped onto two lines in the TopAppBar's much
                            // narrower title slot (shared with 5 action icons), unlike the splash's
                            // full-width center stage.
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Serif,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                            fontSize = 14.sp,
                            letterSpacing = 0.12.em,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                        )
                        PerforationStrip(
                            holeColor = MaterialTheme.colorScheme.surface,
                            modifier = Modifier.fillMaxWidth().height(2.dp)
                        )
                    }
                },
                actions = {
                    // Explicit spacing (TopAppBar's own actions slot has none by default) - on TV
                    // mode specifically the 5 icons rendered edge-to-edge, touching the app name
                    // text next to them (confirmed on-device from photos) - tv-material's
                    // IconButton sizing/focus-scale reads as noticeably tighter than plain
                    // Material3 IconButton, which had enough of its own built-in padding to look
                    // fine on phone without this.
                    // Было пять одинаково заметных иконок - они спорили и с логотипом, и между
                    // собой. Снаружи остались два частых действия, остальное ушло в меню «Ещё».
                    // Со стеклом кнопки собраны в парящую капсулу с линзой у кромки, как панель
                    // вкладок внизу: сама верхняя панель остаётся мягкой дымкой, а стекло - это
                    // именно элементы управления поверх неё.
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.glassControl(glass, end = 10.dp)
                    ) {
                        com.illusion.app.ui.common.TooltipIconButton(stringResource(R.string.nav_search), Icons.Default.Search, onOpenSearch)
                        com.illusion.app.ui.common.TooltipIconButton(stringResource(R.string.favorites_title), Icons.Default.Favorite, onOpenFavorites)
                        var moreExpanded by remember { mutableStateOf(false) }
                        Box {
                            com.illusion.app.ui.common.TooltipIconButton(
                                stringResource(R.string.home_more_actions),
                                Icons.Default.MoreVert,
                                onClick = { moreExpanded = true }
                            )
                            DropdownMenu(expanded = moreExpanded, onDismissRequest = { moreExpanded = false }, shape = MenuShape) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.history_title)) },
                                    leadingIcon = { Icon(Icons.Default.History, contentDescription = null) },
                                    onClick = { moreExpanded = false; onOpenHistory() }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.downloads_title)) },
                                    leadingIcon = { Icon(Icons.Default.Download, contentDescription = null) },
                                    onClick = { moreExpanded = false; onOpenDownloads() }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.settings_title)) },
                                    leadingIcon = { Icon(Icons.Default.Settings, contentDescription = null) },
                                    onClick = { moreExpanded = false; onOpenSettings() }
                                )
                            }
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .glassBody(glass, innerPadding)
                .verticalScroll(rememberScrollState())
                .glassScrollPadding(glass, innerPadding)
                .padding(start = contentStartPadding, top = 16.dp, end = contentEndPadding, bottom = 16.dp + com.illusion.app.ui.common.LocalBottomBarOverlap.current),
            verticalArrangement = Arrangement.spacedBy(24.dp)
        ) {
            if (hasNewContent) {
                NewContentBanner(
                    onRescanNow = onRescanNow,
                    onDismiss = onDismissNewContentBanner
                )
            }
            if (continueWatching.isNotEmpty()) {
                // Год и жанр здесь ничего не решают - фильм уже выбран и начат. Полезно другое:
                // сколько пройдено и сколько осталось. Полоска прогресса на постере остаётся.
                val continueSubtitles = continueWatching.mapNotNull { entry ->
                    val fraction = entry.progressFraction ?: return@mapNotNull null
                    val remaining = entry.remainingMs ?: return@mapNotNull null
                    entry.item.stableId to stringResource(
                        R.string.home_continue_progress,
                        (fraction * 100).toInt(),
                        formatWatchLeft(remaining)
                    )
                }.toMap()
                MediaCarousel(
                    title = stringResource(R.string.home_continue_watching),
                    items = continueWatching.map { it.item },
                    // Карточка сама продолжает просмотр: отдельная широкая кнопка под каждым
                    // постером дублировала действие и почти вдвое увеличивала высоту ряда.
                    onOpenItem = onResumeItem,
                    progressByStableId = remember(continueWatching) {
                        continueWatching.mapNotNull { entry -> entry.progressFraction?.let { entry.item.stableId to it } }.toMap()
                    },
                    subtitleByStableId = continueSubtitles
                )
            }
            // Рейтинг показываем только здесь: в подборке попадаются незнакомые фильмы, и он
            // помогает выбрать. В «Продолжить просмотр» и коллекциях выбор уже сделан.
            MediaCarousel(
                title = stringResource(R.string.home_random_picks),
                items = remember(randomPicks, continueWatching) {
                    val continuedIds = continueWatching.mapTo(HashSet()) { it.item.stableId }
                    randomPicks.filterNot { it.stableId in continuedIds }
                },
                onOpenItem = onOpenItem,
                onRefresh = onRefreshRandomPicks,
                showRatingBadge = true
            )
            if (collections.isNotEmpty()) {
                CollectionCarousel(collections = collections, onOpenCollection = onOpenCollection)
            }
        }
    }
}

/**
 * Nudges the user to rescan when [com.illusion.app.data.scan.LibraryScanner.hasNewContent]'s cheap
 * NAS-listing check (run once on app launch, see the Splash destination in IllusionNavHost) found
 * a video file not yet in the library index - without this, the only way to notice new content
 * added outside the app (or via the developer-only add-media flow) is to remember to check
 * Settings by hand. Dismissible on its own, and also cleared automatically once any rescan
 * completes by any means (see NewContentNotifier's own KDoc).
 */
@Composable
private fun NewContentBanner(onRescanNow: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    androidx.compose.material3.Card(
        modifier = modifier.fillMaxWidth(),
        colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp)
        ) {
            Text(
                stringResource(R.string.home_new_content_banner),
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.weight(1f)
            )
            com.illusion.app.ui.common.TvAwareButton(onClick = onRescanNow) {
                Text(stringResource(R.string.home_new_content_banner_action))
            }
            com.illusion.app.ui.common.TvAwareIconButton(onClick = onDismiss) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = stringResource(R.string.home_new_content_banner_dismiss)
                )
            }
        }
    }
}

/**
 * One card per franchise (see LibraryRepository.observeCollections' own KDoc for why this row
 * exists) - tapping jumps straight to the representative item's own Details screen, which already
 * renders every member of the same collection in its own "Коллекция" row (see DetailsScreen), so
 * this deliberately doesn't need a dedicated collection-browsing screen of its own to be useful.
 */
@Composable
private fun CollectionCarousel(
    collections: List<com.illusion.app.data.repository.LibraryRepository.CollectionSummary>,
    onOpenCollection: (String) -> Unit
) {
    val cardWidth = homePosterWidth()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(stringResource(R.string.home_collections), modifier = Modifier.fillMaxWidth())
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = if (com.illusion.app.ui.common.LocalUiMode.current == com.illusion.app.domain.model.UiMode.TV) 12.dp else 0.dp),
            modifier = Modifier.focusGroup()
        ) {
            items(collections, key = { it.name }) { collection ->
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.width(cardWidth)
                ) {
                    androidx.compose.foundation.layout.Box {
                        // showCaption = false: внутри карточки печатались название, год и жанр
                        // одного конкретного фильма коллекции, а под ней ещё раз - название самой
                        // коллекции. Для коллекции достаточно постера, счётчика и подписи снизу.
                        // Тап открывает саму коллекцию плитками, а не карточку её первого фильма:
                        // раньше, чтобы увидеть остальные части, надо было листать ряд «Коллекция» внутри неё.
                        PosterCard(
                            item = collection.representative,
                            onClick = { onOpenCollection(collection.name) },
                            modifier = Modifier.width(cardWidth),
                            showCaption = false
                        )
                        Text(
                            stringResource(R.string.home_collection_item_count, collection.itemCount),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(6.dp)
                                .background(
                                    MaterialTheme.colorScheme.primary,
                                    androidx.compose.foundation.shape.RoundedCornerShape(50)
                                )
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                    Text(
                        collection.name,
                        style = MaterialTheme.typography.bodySmall,
                        minLines = 2,
                        maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun MediaCarousel(
    title: String,
    items: List<MediaItemEntity>,
    onOpenItem: (String) -> Unit,
    onRefresh: (() -> Unit)? = null,
    progressByStableId: Map<String, Float> = emptyMap(),
    subtitleByStableId: Map<String, String> = emptyMap(),
    showRatingBadge: Boolean = false
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            SectionTitle(title, modifier = Modifier.weight(1f))
            if (onRefresh != null) {
                // Голая иконка висела рядом с заголовком сама по себе и не читалась как кнопка.
                // Тональный круглый фон даёт ей границу и вес, не перетягивая внимание с постеров.
                com.illusion.app.ui.common.TooltipIconButton(
                    stringResource(R.string.home_random_picks_refresh),
                    Icons.Default.Shuffle,
                    onRefresh,
                    tonal = true
                )
            }
        }
        // A LazyRow keeps its scroll position across recomposition by default - fine for
        // continueWatching/collections (their content only ever grows/shrinks in place), but for
        // a refreshable row (onRefresh != null, i.e. random picks) a scrolled-to-the-end position
        // stayed scrolled to the end after "Обновить" swapped in a whole new shuffled list, which
        // read as "nothing happened" since the visible cards were now just whatever landed at
        // that same index in the new list. Per feedback, only refreshable rows reset to the start
        // on every new list.
        val listState = rememberLazyListState()
        val cardWidth = homePosterWidth()
        if (onRefresh != null) {
            LaunchedEffect(items) { listState.scrollToItem(0) }
        }
        LazyRow(
            state = listState,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            // На TV элемент в фокусе увеличивается - у крайнего в ряду увеличенный край обрезался
            // границей ряда (кнопка «Продолжить» подрезана с боков). Запас по краям под это.
            contentPadding = PaddingValues(horizontal = if (com.illusion.app.ui.common.LocalUiMode.current == com.illusion.app.domain.model.UiMode.TV) 12.dp else 0.dp),
            modifier = Modifier.focusGroup()
        ) {
            items(items, key = { it.stableId }) { item ->
                Column(
                    modifier = Modifier.width(cardWidth),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    PosterCard(
                        item = item,
                        onClick = { onOpenItem(item.stableId) },
                        modifier = Modifier.fillMaxWidth(),
                        progressFraction = progressByStableId[item.stableId],
                        subtitleOverride = subtitleByStableId[item.stableId],
                        showRatingBadge = showRatingBadge
                    )
                }
            }
        }
    }
}

@Composable
private fun homePosterWidth() =
    if (com.illusion.app.ui.common.LocalUiMode.current == UiMode.TV) posterCardMinWidth() else 144.dp

/**
 * Заголовок ряда на главной. Отдельный composable, чтобы «Продолжить просмотр», «Случайная
 * подборка» и «Коллекции» набирались одинаково: раньше это был просто Text со шрифтом по
 * умолчанию, и разделы плохо отделялись друг от друга взглядом. Размер и интервалы прежние,
 * добавлен только вес.
 */
@Composable
private fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
        modifier = modifier
    )
}
