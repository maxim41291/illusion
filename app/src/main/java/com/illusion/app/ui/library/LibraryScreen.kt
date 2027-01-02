package com.illusion.app.ui.library

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import com.illusion.app.ui.common.glassBackdropSource
import com.illusion.app.ui.common.glassSurface
import com.illusion.app.ui.common.rememberGlassBackdropState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.illusion.app.R
import com.illusion.app.data.local.entity.MediaItemEntity
import com.illusion.app.domain.model.Category
import com.illusion.app.domain.model.SortOrder
import com.illusion.app.domain.model.defaultAscending
import com.illusion.app.ui.common.PosterCard
import com.illusion.app.ui.common.TvAwareAssistChip
import com.illusion.app.ui.common.focusHighlight
import com.illusion.app.ui.common.posterGridColumns
import com.illusion.app.ui.common.segmentTick
import com.illusion.app.ui.common.tick
import kotlinx.coroutines.launch
import com.illusion.app.ui.common.MenuShape

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    category: Category,
    items: List<MediaItemEntity>,
    /** Season/episode totals behind each series card, keyed by its stableId - empty for film categories. */
    seriesCounts: Map<String, com.illusion.app.data.repository.SeriesCounts> = emptyMap(),
    /** Сколько всего в разделе до фильтров - для подписи «Найдено N из M». */
    totalCount: Int = items.size,
    isLoading: Boolean,
    sortOrder: SortOrder,
    onSortOrderChange: (SortOrder) -> Unit,
    sortAscending: Boolean,
    onSortAscendingChange: (Boolean) -> Unit,
    genreFilter: String?,
    onGenreFilterChange: (String?) -> Unit,
    availableGenres: List<String>,
    yearFilter: Int?,
    onYearFilterChange: (Int?) -> Unit,
    availableYears: List<Int>,
    countryFilter: String?,
    onCountryFilterChange: (String?) -> Unit,
    availableCountries: List<String>,
    gridState: LazyGridState,
    onOpenItem: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenFavorites: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenSearch: () -> Unit,
    onCategoryChange: (Category) -> Unit = {},
    modifier: Modifier = Modifier
) {
    // gridState is hoisted by the caller (one per category, kept alive across tab switches via a
    // local Crossfade instead of Navigation Compose's saveState/restoreState) so scroll position
    // survives switching away and back.
    // Only jump to the top when the user actively changes a filter/sort/category - never on
    // recomposition from returning via back navigation, which should restore where they were.
    // Scrolling immediately on click would race the new sort order's items arriving from Room
    // (async query) - LazyVerticalGrid's key-based item tracking then keeps whatever was on
    // screen in view instead of honoring the scroll, so the list silently stayed where the user
    // was. Deferring the actual scroll to a LaunchedEffect keyed on `items` guarantees it only
    // runs once the newly-sorted/filtered list has actually landed.
    // Real root cause (explained to the user, this isn't a tuning tweak): a Scaffold topBar +
    // TopAppBarDefaults.*ScrollBehavior collapses the bar via nested scroll, which consumes part
    // of each drag's DELTA to shrink the bar - but the fling VELOCITY the grid receives at release
    // is computed from raw pointer motion regardless of how much delta the bar ate, so a fling that
    // started while the bar was mid-collapse could land the grid moving faster than the drag itself
    // ever visibly moved. No amount of picking a different *ScrollBehavior fixed this - it's how
    // Compose splits delta vs. velocity across nested scroll, full stop. Fix: the header is no
    // longer a separate nested-scroll-connected component at all - it's now the grid's own first
    // item (see the `item(span = ...)` below), so it scrolls at the exact same 1:1 rate as every
    // card underneath it and rides off the top exactly like the rest of the content does. No
    // separate collapse state, no delta/velocity split, nothing left to desync.
    var pendingScrollToTop by remember { mutableStateOf(false) }
    val scrollToTop: () -> Unit = { pendingScrollToTop = true }
    LaunchedEffect(items) {
        if (pendingScrollToTop) {
            pendingScrollToTop = false
            gridState.scrollToItem(0)
        }
    }

    val isTv = com.illusion.app.ui.common.LocalUiMode.current == com.illusion.app.domain.model.UiMode.TV
    // Wrap controls so every filter remains visible on narrow screens and at large font sizes.
    val sortFilterRow: @Composable () -> Unit = {
        val filters: @Composable () -> Unit = {
            if (availableGenres.isNotEmpty()) {
                FilterMenu(
                    label = stringResource(R.string.library_genre),
                    allLabel = stringResource(R.string.library_filter_all_genres),
                    selected = genreFilter,
                    options = availableGenres,
                    onSelected = { scrollToTop(); onGenreFilterChange(it) }
                )
            }
            if (availableYears.isNotEmpty()) {
                FilterMenu(
                    label = stringResource(R.string.library_year),
                    allLabel = stringResource(R.string.library_filter_all_years),
                    selected = yearFilter?.toString(),
                    options = availableYears.map { it.toString() },
                    onSelected = { scrollToTop(); onYearFilterChange(it?.toIntOrNull()) }
                )
            }
            if (availableCountries.isNotEmpty()) {
                FilterMenu(
                    label = stringResource(R.string.library_country),
                    allLabel = stringResource(R.string.library_filter_all_countries),
                    selected = countryFilter,
                    options = availableCountries,
                    onSelected = { scrollToTop(); onCountryFilterChange(it) }
                )
            }
        }
        // Sorting and filtering used to sit in one undifferentiated wrap of identical chips, where
        // the long "Рейтинг: сначала высокий" pushed the filters onto a ragged second line and
        // read as just another filter. Own row for the sort, own row for the filters.
        val sort: @Composable () -> Unit = {
            SortMenu(
                sortOrder,
                onSortOrderChange = { scrollToTop(); onSortOrderChange(it) },
                ascending = sortAscending,
                onAscendingChange = { scrollToTop(); onSortAscendingChange(it) }
            )
        }
        if (isTv) {
            // TV Box - всего 540dp в высоту: два отдельных ряда вместе с заголовком и
            // переключателем занимали полэкрана, и первая карточка начиналась только с середины.
            // В ширину места хватает - сортировка и фильтры в одну строку.
            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) { sort(); filters() }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                sort()
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) { filters() }
            }
        }
    }

    // No longer read by a TopAppBar's `windowInsets` param (there's no TopAppBar here anymore) -
    // applied directly as windowInsetsPadding() on the header content below instead.
    val topBarInsets = com.illusion.app.ui.common.rememberLatchedStatusBarsInsets()

    // In landscape a punch-hole camera cutout sits on a *side* edge, not the top - the header
    // above already dodges it (topBarInsets unions in displayCutout), but that's the grid's own
    // first item, which scrolls away with everything else. Every ordinary poster card below it
    // used a flat 8dp start/end contentPadding with no idea the cutout existed, so once scrolled
    // past the header, cards could sit directly behind the hole - there was always room to shift
    // them clear of it (this device's TV-mode NavigationRail already claims the true left edge,
    // leaving slack between it and the cutout), the grid just never accounted for it.
    //
    // TV-only: skip it entirely - a real TV Box has no physical camera to cut a hole for, and a
    // real Xiaomi TV Box confirmed reporting a large nonzero displayCutout inset anyway (an OEM
    // quirk, not a real notch) - trusting it there pushed the whole grid away from the true screen
    // edge, leaving a big dead gap before the NavigationRail ("сериалы уехали от края экрана").
    val cutoutPadding = if (isTv) PaddingValues(0.dp) else WindowInsets.displayCutout.asPaddingValues()
    val layoutDirection = LocalLayoutDirection.current
    val gridStartPadding = 8.dp + cutoutPadding.calculateStartPadding(layoutDirection)
    val gridEndPadding = 8.dp + cutoutPadding.calculateEndPadding(layoutDirection)

    // Scroll-to-top FAB: appears once the user has scrolled a few rows down, so they can jump
    // straight back to the top of a long library instead of flinging repeatedly - per feedback,
    // getting back to the start (or catching the sort/filter row again, which now scrolls away
    // with everything else as ordinary grid content) had no shortcut before this.
    val coroutineScope = rememberCoroutineScope()
    val showScrollToTop by remember {
        derivedStateOf { gridState.firstVisibleItemIndex > 6 }
    }
    // Small "glass" touch on the scroll-to-top FAB (not the video player - see GlassBackdrop.kt's
    // own KDoc for why that's off the table) - a frosted/refracted replay of the grid content
    // directly behind the button, not just a flat tinted circle. Opt-in (Settings > Интерфейс >
    // "Эффект стекла"), off by default - still creates the backdrop capture state either way since
    // that itself is cheap and this composable can't cheaply "undo" already having called
    // rememberGlassBackdropState, but the actually expensive per-frame recording/shader work only
    // runs once something below applies glassBackdropSource/glassSurface, which are gated on the
    // setting instead.
    val glassBackdropState = rememberGlassBackdropState()
    val glassEffectEnabled = com.illusion.app.ui.common.isGlassActive()
    val bottomBarOverlap = com.illusion.app.ui.common.LocalBottomBarOverlap.current

    // The former TopAppBar's content, manually laid out (no TopAppBar composable - see this
    // function's own top comment for why) - rendered as the grid's own first item so it's
    // ordinary scrolling content, not a separately nested-scroll-driven component. Also reused
    // (called directly, not as a grid item) above the loading spinner/empty state below, so it's
    // still visible - just non-scrolling, same as before - while there's no grid to be part of.
    // Top-inset only (status bar), NOT topBarInsets directly - that also unions in the RAW
    // WindowInsets.displayCutout regardless of TV mode, unlike cutoutPadding above (which the grid
    // already correctly zeroes out on TV - see that fix's own KDoc on the real Xiaomi TV Box that
    // falsely reports a nonzero cutout). Using topBarInsets' own horizontal contribution here meant
    // the header could get pushed away from the true edge by a fake TV cutout while the grid right
    // below it, on the SAME side, correctly didn't move at all - confirmed on-device as the header
    // and the first poster card only lining up in ONE of the two rail-left/rail-right rotations
    // (whichever one happened to put the fake cutout on the rail's own side instead of the
    // content's). Every horizontal padding below now shares cutoutPadding with the grid instead of
    // reading the cutout a second, TV-unaware way.
    val topOnlyInsets = WindowInsets(top = topBarInsets.getTop(LocalDensity.current))
    val header: @Composable () -> Unit = {
        // Flat padding only below - NOT cutout-aware, unlike a first glance at "the header should
        // dodge the cutout too" would suggest. header() is composed as this grid's own first item
        // (see the `item(span = ...) { header() }` below), so the grid's shared `contentPadding`
        // (gridStartPadding/gridEndPadding, which IS cutout-aware) already shifts the header over
        // by the correct amount, exactly like it does for every PosterCard item - PosterCard's own
        // modifier is a plain `Modifier.padding(4.dp)` with no cutout term of its own for the same
        // reason. Two earlier versions of this both added a SECOND cutout-based padding here (first
        // via windowInsetsPadding(topBarInsets)'s own horizontal contribution, then via an explicit
        // gridStartPadding/gridEndPadding copy meant to "match" the grid) - both double-counted the
        // cutout on top of what contentPadding already applied, pushing the title/sort row further
        // from the edge than the cards below them (confirmed on-device with screenshots in both
        // landscape rotations - the gap was smaller but still present in one, bigger in the other,
        // never zero, exactly what doubling a smaller-vs-larger real cutout value in each rotation
        // would produce).
        Column(modifier = Modifier.fillMaxWidth().windowInsetsPadding(topOnlyInsets)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().height(64.dp).padding(start = 4.dp, end = 4.dp)
            ) {
                // Голое число рядом с заголовком не говорило, что оно значит, и висело не по высоте
                // относительно названия. Теперь это подпись под заголовком: «Всего 1005», а при
                // выбранном фильтре - «Найдено 239 из 1005».
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        categoryTitle(category),
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!isLoading) {
                        val filtered = genreFilter != null || yearFilter != null || countryFilter != null
                        Text(
                            // Название раздела в самой подписи («Фильмы: 1005»): без него число не
                            // говорит, что именно считается.
                            if (filtered) {
                                stringResource(R.string.library_count_filtered, categoryTitle(category), items.size, totalCount)
                            } else {
                                stringResource(R.string.library_count_total, categoryTitle(category), items.size)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (filtered) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1
                        )
                    }
                }
                // Same split the Home header already uses: two frequent actions stay out, the rest
                // move into "Ещё". Five equal-weight icons competed with each other and with the
                // category title, and left the two screens looking like different apps.
                //
                // Spacing and the offset both exist to line these up with Home's own TopAppBar
                // actions, which sit in a Row with spacedBy(4.dp) at the true window edge. This
                // header is the grid's first item, so the grid's horizontal contentPadding pulls it
                // inward - measured on-device as the icons landing 13px and 26px left of where the
                // same icons sit on Home, which is visible as them jumping when switching tabs.
                // Shifting only this trailing group back out by that padding leaves the title
                // aligned with the poster cards below it (deliberate - see the comment above).
                // Cancels the grid's own end contentPadding for this trailing group only, so the
                // icons land at the same place Home's TopAppBar actions do (W - cutout) in every
                // orientation - a flat 8.dp would leave the landscape cutout term uncancelled and
                // put them somewhere else than on Home. The title keeps the padding on purpose: it
                // stays aligned with the poster cards below it.
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.offset(x = gridEndPadding)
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
            if (category == Category.CARTOONS || category == Category.CARTOON_SERIES) {
                CartoonCategoryToggle(
                    category = category,
                    onCategoryChange = { scrollToTop(); onCategoryChange(it) },
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
            Box(modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                sortFilterRow()
            }
        }
    }

    Scaffold(
        modifier = modifier,
        // Without this, Scaffold's own default (WindowInsets.systemBars) reserves bottom
        // navigation-bar space AGAIN on top of what the outer Scaffold in IllusionNavHost already
        // reserves for its real NavigationBar - the ambient WindowInsets aren't consumed by that
        // outer Scaffold (its own contentWindowInsets = WindowInsets(0,0,0,0) only affects ITS
        // content's local padding value, not the ambient insets every descendant Scaffold reads
        // fresh), so this screen's grid stopped scrolling short of the visible nav bar, leaving a
        // dead unpainted gap between the last row and the real bar underneath it.
        contentWindowInsets = com.illusion.app.ui.common.tvSafeContentWindowInsets(),
        floatingActionButton = {
            if (glassEffectEnabled && bottomBarOverlap > 0.dp) { // без капсулы вкладок (альбомная) - обычная кнопка ниже
                // Со стеклом кнопка вытекает каплей из капсулы вкладок под ней и втекает обратно.
                val haptics = LocalHapticFeedback.current
                com.illusion.app.ui.common.GlassBudAnchor(
                    visible = showScrollToTop,
                    onClick = {
                        haptics.tick()
                        coroutineScope.launch { gridState.animateScrollToItem(0) }
                    },
                    // 4.dp - правый край кнопки на одной линии с правым краем капсулы.
                    modifier = Modifier.padding(bottom = bottomBarOverlap, end = 4.dp)
                ) {
                    Icon(Icons.Default.KeyboardArrowUp, contentDescription = stringResource(R.string.library_scroll_to_top))
                }
            } else
            AnimatedVisibility(
                visible = showScrollToTop,
                enter = fadeIn() + scaleIn(),
                exit = fadeOut() + scaleOut(),
                // Стеклянная панель вкладок лежит поверх экрана - кнопку поднимаем над ней.
                modifier = Modifier.padding(bottom = bottomBarOverlap)
            ) {
                val haptics = LocalHapticFeedback.current
                // Circular, not the default M3 rounded-square FAB shape - matches every other
                // floating icon control already in the app (Details' back/home/favorite circles,
                // the fanart zoom close button), which read as the app's own convention rather
                // than a stock Material control dropped in unchanged.
                FloatingActionButton(
                    onClick = {
                        haptics.tick()
                        coroutineScope.launch { gridState.animateScrollToItem(0) }
                    },
                    shape = androidx.compose.foundation.shape.CircleShape,
                    // Default FAB colors (primaryContainer/onPrimaryContainer) don't track a
                    // user-picked accent color - IllusionTheme only overrides primary/secondary/
                    // tertiary, leaving the *Container roles at Material3's own baseline
                    // derivation, so this FAB stayed the same purple-ish gray no matter which
                    // accent was selected. Using primary/onPrimary directly makes it react.
                    // Semi-transparent (was fully opaque) only when the glass effect is actually on
                    // - a solid containerColor would just paint over glassSurface's blurred/
                    // refracted backdrop and hide it entirely, so the low alpha only makes sense
                    // paired with the modifier below. With the effect off (default), stay fully
                    // opaque like a normal FAB - a half-see-through button with nothing blurred
                    // behind it just looks washed out, not "glass".
                    // Со стеклом кнопка - то же стекло, что и капсула вкладок под ней: та же
                    // тонировка, размытие и преломление. Цветная стеклянная
                    // кнопка рядом с нейтральной капсулой выглядела чужой.
                    containerColor = if (glassEffectEnabled) {
                        androidx.compose.ui.graphics.Color.Transparent
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                    // Стрелка - цветом акцента, как выбранная вкладка на капсуле.
                    contentColor = if (glassEffectEnabled) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onPrimary
                    },
                    elevation = if (glassEffectEnabled) {
                        // Zero elevation only needed for the glass look - Material3's default FAB
                        // shadow on this device rasterizes as a visible faceted octagon rather than
                        // a smooth circle (confirmed on-device, reproduces even with zero custom
                        // modifiers - a pre-existing platform/OEM rendering quirk, not this effect's
                        // own bug), and that artifact is far more noticeable through a translucent
                        // glass surface than through a normal opaque FAB.
                        androidx.compose.material3.FloatingActionButtonDefaults.elevation(
                            defaultElevation = 0.dp,
                            pressedElevation = 0.dp,
                            focusedElevation = 0.dp,
                            hoveredElevation = 0.dp
                        )
                    } else {
                        androidx.compose.material3.FloatingActionButtonDefaults.elevation()
                    },
                    modifier = if (glassEffectEnabled) {
                        // 4.dp - правый край кнопки на одной линии с правым краем капсулы.
                        with(com.illusion.app.ui.common.GlassBars) { Modifier.padding(end = 8.dp).press() }.glassSurface(
                            glassBackdropState,
                            blurRadiusPx = 22f,
                            refractionStrength = 0.42f,
                            tint = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = com.illusion.app.ui.common.glassLiquidTintAlpha())
                        )
                    } else {
                        Modifier
                    }
                ) {
                    Icon(Icons.Default.KeyboardArrowUp, contentDescription = stringResource(R.string.library_scroll_to_top))
                }
            }
        }
    ) { innerPadding ->
        // Crossfades only the loading/empty/grid branch itself (keyed on that 3-way state, not
        // on `items`) - Room's query is async even when fast, so switching to this tab a beat
        // before the first emission lands would otherwise hard-cut from spinner to grid with no
        // animation of its own once the (separately animated) tab-switch transition has already
        // finished playing.
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
        Box(
            modifier = Modifier.fillMaxSize().let {
                if (glassEffectEnabled) it.glassBackdropSource(glassBackdropState) else it
            }
        ) {
        Crossfade(
            targetState = if (isLoading) 0 else if (items.isEmpty()) 1 else 2,
            modifier = Modifier.fillMaxSize()
        ) { state ->
            // Both non-grid states wrap header() in the SAME horizontal padding the grid applies to
            // it via contentPadding. Without that, the first switch to a tab showed the header at
            // the screen edge while the list was still loading, then shifted it inward by 8dp the
            // moment rows arrived - measured frame by frame at 60fps as the title moving 23px right
            // and the icons 26px left, which reads as the header spreading out and snapping back.
            // Only the first visit to a tab hits it, because after that the rows are already cached
            // and this branch never renders.
            val headerRowPadding = PaddingValues(start = gridStartPadding, end = gridEndPadding)
            when (state) {
                0 -> Column(modifier = Modifier.fillMaxSize()) {
                    Box(modifier = Modifier.padding(headerRowPadding)) { header() }
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
                1 -> Column(modifier = Modifier.fillMaxSize()) {
                    Box(modifier = Modifier.padding(headerRowPadding)) { header() }
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            stringResource(
                                if (genreFilter != null || yearFilter != null || countryFilter != null) {
                                    R.string.library_empty_filtered
                                } else {
                                    R.string.library_empty
                                }
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                else -> LazyVerticalGrid(
                    columns = posterGridColumns(),
                    state = gridState,
                    // Only the header item (first in this grid) carries the status-bar/cutout
                    // inset padding - a fast upward fling past the top triggers Compose's default
                    // stretch-overscroll effect, which visually scales the whole grid (header
                    // included) during the stretch, briefly shrinking that padding below the real
                    // inset and exposing the second row's card top edge under the transparent
                    // status bar/cutout for a frame before it springs back. Disabling overscroll
                    // just for this grid removes the stretch instead of trying to make the inset
                    // padding itself survive being scaled.
                    overscrollEffect = null,
                    // Was a custom FlingBehavior damping initial velocity to ~70% (meant to
                    // feel "softer") - reverted per feedback: damping velocity roughly
                    // squares the lost distance (spline decay), so a fling that used to
                    // carry across a couple rows now died almost immediately, reading as
                    // "the grid got heavy, I have to swipe hard to get anywhere" rather
                    // than smoother. Platform default fling is the correct baseline here.
                    modifier = Modifier.fillMaxSize().focusGroup(),
                    // 8.dp снизу прижимали последний ряд вплотную к панели навигации, а кнопка
                    // «наверх» лежала прямо на его подписях.
                    contentPadding = PaddingValues(bottom = 88.dp + bottomBarOverlap, start = gridStartPadding, end = gridEndPadding)
                ) {
                    // The header rides away with the rest of the scroll (see this function's
                    // top comment) - full-width span so it doesn't get squeezed into one column.
                    item(span = { GridItemSpan(maxLineSpan) }) { header() }
                    items(items, key = { it.stableId }) { item ->
                        // No animateItem() here (unlike Favorites/History/Downloads) -
                        // sorting/filtering this grid reorders/reshuffles most or all of
                        // its items at once, and animating every card's move across a
                        // multi-column grid simultaneously produced visible dark bar
                        // artifacts sweeping across rows mid-transition, not a clean
                        // reflow. A plain instant re-layout has no such glitch.
                        // For a show, "год · жанр" repeats what the title already says (folder
                        // names carry the year) and says nothing about the thing that actually
                        // distinguishes one show card from another - how much of it there is.
                        val counts = seriesCounts[item.stableId]
                        PosterCard(
                            item = item,
                            onClick = { onOpenItem(item.stableId) },
                            modifier = Modifier.padding(4.dp),
                            showRatingBadge = sortOrder == SortOrder.RATING,
                            subtitleOverride = counts?.let {
                                seriesCountsLabel(it.seasons, it.episodes)
                            }
                        )
                    }
                }
            }
        }
        }
        // The header carries the status-bar/cutout inset (see its own comment above) but only
        // while it's actually the topmost visible content - it's the grid's own first item, so
        // scrolling past it rides it away like everything else, and the poster cards that take
        // its place have nothing of their own painting that same top strip. Without this, cards
        // scrolled up under the transparent status bar sat directly behind the system icons with
        // no scrim, unreadable either way. A plain opaque strip pinned above the grid, sized to
        // the same inset, covers it regardless of scroll position.
        // Со стеклом - не глухая, а матовая: карточки, уезжающие под строку состояния, видны
        // размытыми. Полоса стоит вне записываемого слоя - иначе она размывала бы саму себя.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsTopHeight(topBarInsets)
                .let {
                    if (glassEffectEnabled) {
                        with(com.illusion.app.ui.common.GlassBars) { it.top(glassBackdropState) }
                    } else {
                        it.background(MaterialTheme.colorScheme.background)
                    }
                }
                .align(Alignment.TopCenter)
        )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CartoonCategoryToggle(
    category: Category,
    onCategoryChange: (Category) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptics = LocalHapticFeedback.current
    val options = listOf(Category.CARTOONS, Category.CARTOON_SERIES)
    SingleChoiceSegmentedButtonRow(modifier = modifier) {
        options.forEachIndexed { index, option ->
            val segmentSource = remember { MutableInteractionSource() }
            SegmentedButton(
                selected = category == option,
                onClick = {
                    haptics.segmentTick()
                    onCategoryChange(option)
                },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
                interactionSource = segmentSource,
                modifier = Modifier.focusHighlight(segmentSource)
            ) {
                Text(categoryTitle(option), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun SortMenu(
    sortOrder: SortOrder,
    onSortOrderChange: (SortOrder) -> Unit,
    ascending: Boolean,
    onAscendingChange: (Boolean) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    Box {
        // The direction is spelled out right in the chip's own text - a bare arrow icon means
        // nothing until you've already learned what it does, but "Рейтинг: сначала высокий" is
        // legible on first look, and this text is always visible (unlike a tooltip, which
        // touch/D-pad users have no reliable way to trigger before tapping).
        TvAwareAssistChip(
            onClick = { expanded = true },
            label = { Text(sortDirectionLabel(sortOrder, ascending)) }
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }, shape = MenuShape) {
            SortOrder.entries.forEach { order ->
                val itemSource = remember { MutableInteractionSource() }
                val isCurrent = order == sortOrder
                // The currently active row shows which direction it's sorted in and tapping it
                // again flips that direction in place (menu stays open - a quick toggle you might
                // want to hit more than once shouldn't require reopening the menu every time).
                // Other rows preview the direction switching to them would land on (each order's
                // own natural default, per SortOrder.defaultAscending) and tapping switches to it,
                // closing the menu same as before this feature existed.
                val rowAscending = if (isCurrent) ascending else order.defaultAscending
                DropdownMenuItem(
                    text = {
                        Text(
                            sortLabel(order),
                            color = if (isCurrent) MaterialTheme.colorScheme.primary else LocalContentColor.current
                        )
                    },
                    trailingIcon = {
                        Icon(
                            if (rowAscending) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
                            contentDescription = stringResource(
                                if (rowAscending) R.string.library_sort_ascending else R.string.library_sort_descending
                            ),
                            tint = if (isCurrent) MaterialTheme.colorScheme.primary else LocalContentColor.current
                        )
                    },
                    onClick = {
                        haptics.segmentTick()
                        if (isCurrent) {
                            onAscendingChange(!ascending)
                        } else {
                            onSortOrderChange(order)
                            expanded = false
                        }
                    },
                    interactionSource = itemSource,
                    modifier = Modifier.focusHighlight(itemSource)
                )
            }
        }
    }
}

@Composable
internal fun sortLabel(order: SortOrder): String = when (order) {
    SortOrder.YEAR -> stringResource(R.string.sort_year)
    SortOrder.TITLE -> stringResource(R.string.sort_title)
    SortOrder.RATING -> stringResource(R.string.sort_rating)
    SortOrder.DATE_ADDED -> stringResource(R.string.sort_date_added)
}

/** Spells out what the current direction actually means for this sort order, e.g. "Год: сначала новые" - see the SortMenu chip's own comment for why this can't just be a bare arrow icon. */
@Composable
private fun sortDirectionLabel(order: SortOrder, ascending: Boolean): String {
    val resId = when (order) {
        SortOrder.YEAR -> if (ascending) R.string.sort_year_asc else R.string.sort_year_desc
        SortOrder.RATING -> if (ascending) R.string.sort_rating_asc else R.string.sort_rating_desc
        SortOrder.TITLE -> if (ascending) R.string.sort_title_asc else R.string.sort_title_desc
        SortOrder.DATE_ADDED -> if (ascending) R.string.sort_date_added_asc else R.string.sort_date_added_desc
    }
    return stringResource(resId)
}

@Composable
private fun FilterMenu(
    label: String,
    allLabel: String,
    selected: String?,
    options: List<String>,
    onSelected: (String?) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    Box {
        TvAwareAssistChip(
            onClick = { expanded = true },
            // Значение без названия параметра неоднозначно: «2017» ещё угадывается, а «США»
            // рядом с другими чипами уже выглядит самостоятельным тегом, не фильтром страны.
            label = { Text(selected?.let { "$label: $it" } ?: label) },
            selected = selected != null,
            // Сбросить фильтр можно было только через пункт «Все» внутри списка - крестик
            // на самом чипе делает это в одно касание.
            trailingIcon = if (selected != null) {
                {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = allLabel,
                        modifier = Modifier
                            .size(18.dp)
                            .clickable {
                                haptics.segmentTick()
                                onSelected(null)
                            }
                    )
                }
            } else {
                null
            }
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }, shape = MenuShape) {
            val allSource = remember { MutableInteractionSource() }
            DropdownMenuItem(
                text = { Text(allLabel) },
                // В списке не было видно, что выбрано сейчас - галочка показывает текущее значение.
                trailingIcon = if (selected == null) {
                    { Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                } else {
                    null
                },
                onClick = {
                    haptics.segmentTick()
                    onSelected(null)
                    expanded = false
                },
                interactionSource = allSource,
                modifier = Modifier.focusHighlight(allSource)
            )
            options.forEach { option ->
                val itemSource = remember { MutableInteractionSource() }
                val isSelected = option == selected
                DropdownMenuItem(
                    text = {
                        Text(
                            option,
                            color = if (isSelected) MaterialTheme.colorScheme.primary else LocalContentColor.current
                        )
                    },
                    trailingIcon = if (isSelected) {
                        { Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                    } else {
                        null
                    },
                    onClick = {
                        haptics.segmentTick()
                        onSelected(option)
                        expanded = false
                    },
                    interactionSource = itemSource,
                    modifier = Modifier.focusHighlight(itemSource)
                )
            }
        }
    }
}

@Composable
private fun categoryTitle(category: Category): String = when (category) {
    Category.MOVIES -> stringResource(R.string.category_movies)
    Category.TV_SHOWS -> stringResource(R.string.category_tv_shows)
    Category.CARTOONS -> stringResource(R.string.category_cartoons)
    Category.CARTOON_SERIES -> stringResource(R.string.category_cartoon_series)
}

// Preview-only fake data - no Room/ViewModel needed. Open this file in Android Studio's Split or
// Design view (or Compose Preview panel) to see these render, and use Live Edit to tweak spacing/
// padding/sizes in the composables above and watch them update without a full rebuild.
private fun previewMediaItem(index: Int, title: String, category: Category = Category.MOVIES): MediaItemEntity =
    MediaItemEntity(
        stableId = "preview-$index",
        sourceId = 1L,
        filePath = "/preview/$index.mkv",
        category = category,
        title = title,
        originalTitle = null,
        year = 2020 + (index % 5),
        genres = listOf("Драма", "Фантастика"),
        rating = 6.0 + (index % 4) * 0.7,
        country = "США",
        runtimeMinutes = 120,
        plot = null,
        director = listOf("Режиссёр"),
        actors = listOf("Актёр Один", "Актёр Два"),
        collectionName = null,
        posterPath = null,
        fanartPath = null,
        seasonNumber = null,
        episodeNumber = null,
        seriesStableId = null,
        dateAdded = System.currentTimeMillis(),
        sizeBytes = 4_000_000_000L,
        subtitlePaths = emptyList()
    )

private val previewItems: List<MediaItemEntity> =
    (1..18).map { previewMediaItem(it, "Пример фильма $it") }

@Preview(name = "Library - Phone", showBackground = true, widthDp = 400, heightDp = 800)
@Composable
private fun LibraryScreenPhonePreview() {
    com.illusion.app.ui.theme.IllusionTheme {
        LibraryScreen(
            category = Category.MOVIES,
            items = previewItems,
            isLoading = false,
            sortOrder = SortOrder.YEAR,
            onSortOrderChange = {},
            sortAscending = false,
            onSortAscendingChange = {},
            genreFilter = null,
            onGenreFilterChange = {},
            availableGenres = listOf("Драма", "Фантастика", "Комедия"),
            yearFilter = null,
            onYearFilterChange = {},
            availableYears = listOf(2020, 2021, 2022, 2023, 2024),
            countryFilter = null,
            onCountryFilterChange = {},
            availableCountries = listOf("США", "Россия"),
            gridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState(),
            onOpenItem = {},
            onOpenSettings = {},
            onOpenFavorites = {},
            onOpenHistory = {},
            onOpenDownloads = {},
            onOpenSearch = {}
        )
    }
}

@Preview(name = "Library - Empty", showBackground = true, widthDp = 400, heightDp = 800)
@Composable
private fun LibraryScreenEmptyPreview() {
    com.illusion.app.ui.theme.IllusionTheme {
        LibraryScreen(
            category = Category.MOVIES,
            items = emptyList(),
            isLoading = false,
            sortOrder = SortOrder.YEAR,
            onSortOrderChange = {},
            sortAscending = false,
            onSortAscendingChange = {},
            genreFilter = null,
            onGenreFilterChange = {},
            availableGenres = emptyList(),
            yearFilter = null,
            onYearFilterChange = {},
            availableYears = emptyList(),
            countryFilter = null,
            onCountryFilterChange = {},
            availableCountries = emptyList(),
            gridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState(),
            onOpenItem = {},
            onOpenSettings = {},
            onOpenFavorites = {},
            onOpenHistory = {},
            onOpenDownloads = {},
            onOpenSearch = {}
        )
    }
}

@Preview(name = "Library - Loading", showBackground = true, widthDp = 400, heightDp = 800)
@Composable
private fun LibraryScreenLoadingPreview() {
    com.illusion.app.ui.theme.IllusionTheme {
        LibraryScreen(
            category = Category.MOVIES,
            items = emptyList(),
            isLoading = true,
            sortOrder = SortOrder.YEAR,
            onSortOrderChange = {},
            sortAscending = false,
            onSortAscendingChange = {},
            genreFilter = null,
            onGenreFilterChange = {},
            availableGenres = emptyList(),
            yearFilter = null,
            onYearFilterChange = {},
            availableYears = emptyList(),
            countryFilter = null,
            onCountryFilterChange = {},
            availableCountries = emptyList(),
            gridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState(),
            onOpenItem = {},
            onOpenSettings = {},
            onOpenFavorites = {},
            onOpenHistory = {},
            onOpenDownloads = {},
            onOpenSearch = {}
        )
    }
}

@Preview(
    name = "Library - TV",
    showBackground = true,
    widthDp = 960,
    heightDp = 540
)
@Composable
private fun LibraryScreenTvPreview() {
    com.illusion.app.ui.theme.IllusionTheme {
        androidx.compose.runtime.CompositionLocalProvider(
            com.illusion.app.ui.common.LocalUiMode provides com.illusion.app.domain.model.UiMode.TV
        ) {
            LibraryScreen(
                category = Category.TV_SHOWS,
                items = previewItems.map { it.copy(category = Category.TV_SHOWS) },
                isLoading = false,
                sortOrder = SortOrder.YEAR,
                onSortOrderChange = {},
                sortAscending = false,
                onSortAscendingChange = {},
                genreFilter = null,
                onGenreFilterChange = {},
                availableGenres = listOf("Драма", "Фантастика", "Комедия"),
                yearFilter = null,
                onYearFilterChange = {},
                availableYears = listOf(2020, 2021, 2022, 2023, 2024),
                countryFilter = null,
                onCountryFilterChange = {},
                availableCountries = listOf("США", "Россия"),
                gridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState(),
                onOpenItem = {},
                onOpenSettings = {},
                onOpenFavorites = {},
                onOpenHistory = {},
                onOpenDownloads = {},
                onOpenSearch = {}
            )
        }
    }
}

private fun russianPlural(count: Int, one: String, few: String, many: String): String {
    val mod100 = count % 100
    val mod10 = count % 10
    return when {
        mod100 in 11..14 -> many
        mod10 == 1 -> one
        mod10 in 2..4 -> few
        else -> many
    }
}

/** "6 сезонов · 168 эпизодов" - a series card's caption. */
internal fun seriesCountsLabel(seasons: Int, episodes: Int): String {
    val seasonsPart = if (seasons > 0) "$seasons ${russianPlural(seasons, "сезон", "сезона", "сезонов")}" else null
    val episodesPart = "$episodes ${russianPlural(episodes, "эпизод", "эпизода", "эпизодов")}"
    return listOfNotNull(seasonsPart, episodesPart).joinToString(" · ")
}
