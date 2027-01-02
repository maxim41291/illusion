package com.illusion.app.ui.navigation

import android.content.res.Configuration
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.togetherWith
import androidx.compose.animation.Crossfade
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.SmartDisplay
import androidx.compose.material.icons.filled.Theaters
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import com.illusion.app.ui.common.glassBackdropSource
import com.illusion.app.ui.common.glassSurface
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.illusion.app.R
import com.illusion.app.IllusionApplication
import com.illusion.app.domain.model.Category
import com.illusion.app.domain.model.UiMode
import com.illusion.app.ui.common.LocalNavAnimatedVisibilityScope
import com.illusion.app.ui.common.LocalSharedTransitionScope
import com.illusion.app.ui.common.LocalShimmerProgress
import com.illusion.app.ui.common.LocalUiMode
import com.illusion.app.ui.common.focusHighlight
import com.illusion.app.ui.common.segmentTick
import com.illusion.app.ui.addmedia.AddMediaScreen
import com.illusion.app.ui.collection.CollectionScreen
import com.illusion.app.ui.details.DetailsScreen
import com.illusion.app.ui.downloads.DownloadsScreen
import com.illusion.app.ui.favorites.FavoritesScreen
import com.illusion.app.ui.history.HistoryScreen
import com.illusion.app.ui.home.HomeScreen
import com.illusion.app.ui.home.HomeViewModel
import com.illusion.app.ui.library.LibraryScreen
import com.illusion.app.ui.library.LibraryViewModel
import com.illusion.app.ui.onboarding.OnboardingScreen
import com.illusion.app.ui.person.PersonScreen
import com.illusion.app.ui.player.PlayerScreen
import com.illusion.app.ui.scan.ScanProgressScreen
import com.illusion.app.ui.search.SearchScreen
import com.illusion.app.ui.search.TagsScreen
import com.illusion.app.ui.settings.CacheScreen
import com.illusion.app.ui.settings.SettingsScreen
import com.illusion.app.data.smb.localIpv4Addresses
import com.illusion.app.ui.settings.SettingsViewModel
import com.illusion.app.ui.smbsource.AddSmbSourceScreen
import com.illusion.app.ui.smbsource.EditSmbSourceScreen
import com.illusion.app.work.WorkScheduler
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private data class BottomTab(
    val category: Category?,
    val labelRes: Int,
    val icon: ImageVector
)

// null represents the Home tab - Home isn't a Category, so this list can't be keyed on Category
// alone, and a nullable key is simpler here than inventing a wrapper sealed type for four items.
private val bottomTabs = listOf(
    BottomTab(null, R.string.nav_home, Icons.Default.Home),
    BottomTab(Category.MOVIES, R.string.nav_movies, Icons.Default.Movie),
    BottomTab(Category.TV_SHOWS, R.string.nav_tv_shows, Icons.Default.SmartDisplay),
    BottomTab(Category.CARTOONS, R.string.nav_cartoons, Icons.Default.Theaters)
)

/**
 * Стеклянная панель вкладок: парящая капсула с преломлением у кромки, под которой контент виден
 * и по бокам. Выбранную вкладку отмечает «капля», перетекающая к соседней: её передний край
 * движется быстрее заднего, поэтому по пути она вытягивается и собирается обратно.
 */
@Composable
private fun GlassTabBar(
    glass: com.illusion.app.ui.common.GlassBackdropState,
    selectedIndex: Int,
    onSelect: (Int) -> Unit
) {
    val capsule = androidx.compose.foundation.shape.RoundedCornerShape(50)
    val economical = com.illusion.app.ui.common.LocalEconomicalMode.current
    // Подписи и значки берут цвет от тона стекла (он следует за яркостью того, что под панелью),
    // а не от темы: над светлым постером стекло светлеет, и подписи становятся тёмными.
    val tone = com.illusion.app.ui.common.rememberGlassTone(glass)
    androidx.compose.runtime.DisposableEffect(tone) {
        com.illusion.app.ui.common.GlassDock.tone = tone
        onDispose {
            com.illusion.app.ui.common.GlassDock.bounds = androidx.compose.ui.geometry.Rect.Zero
            com.illusion.app.ui.common.GlassDock.tone = null
        }
    }
    // Капля кнопки «наверх» в пути - линза капсулы считается от общей с ней формы.
    val bud = com.illusion.app.ui.common.GlassDock.bud
    val dockBounds = com.illusion.app.ui.common.GlassDock.bounds
    val budBlob = if (bud != null && dockBounds.width > 0f) {
        com.illusion.app.ui.common.GlassBlob(
            cx = bud.cx - dockBounds.left,
            cy = bud.cy - dockBounds.top,
            r = bud.r,
            bar = androidx.compose.ui.geometry.Rect(0f, 0f, dockBounds.width, dockBounds.height),
            k = bud.k
        )
    } else {
        null
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 10.dp)
    ) {
        // Кнопка-капля рисуется здесь, под капсулой и вне слоя, который капсула размывает.
        com.illusion.app.ui.common.GlassBudVisual(glass)
        androidx.compose.foundation.layout.BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .onGloballyPositioned { com.illusion.app.ui.common.GlassDock.bounds = it.boundsInRoot() }
                .glassSurface(
                    glass,
                    shape = capsule,
                    blurRadiusPx = 22f,
                    refractionStrength = 0.42f,
                    tint = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = com.illusion.app.ui.common.glassLiquidTintAlpha()),
                    tone = tone,
                    blob = budBlob
                )
        ) {
            val inset = 6.dp
            val itemWidth = (maxWidth - inset * 2) / bottomTabs.size
            // [0] - последняя выбранная вкладка, [1] - направление последнего перехода (1 - вправо).
            val motion = remember { intArrayOf(selectedIndex, 1) }
            if (motion[0] != selectedIndex) {
                motion[1] = if (selectedIndex > motion[0]) 1 else 0
                motion[0] = selectedIndex
            }
            // Реакция на палец: под касанием капля подрастает и светлеет, а если палец повести
            // вбок - тянется за ним (передний край по-прежнему быстрее заднего) и, когда палец
            // отпущен, садится на ближайшую вкладку.
            val density = androidx.compose.ui.platform.LocalDensity.current
            val insetPx = with(density) { inset.toPx() }
            val itemPx = with(density) { itemWidth.toPx() }
            var dragX by remember { androidx.compose.runtime.mutableStateOf<Float?>(null) }
            var pressed by remember { androidx.compose.runtime.mutableStateOf(false) }
            val dragCenter = dragX?.coerceIn(insetPx + itemPx / 2f, insetPx + itemPx * (bottomTabs.size - 0.5f))
            val movingRight = motion[1] == 1
            val fast = if (dragCenter != null) 1100f else 520f
            val slow = if (dragCenter != null) 420f else 210f
            val dropScale by androidx.compose.animation.core.animateFloatAsState(
                targetValue = if (pressed && !economical) 1.1f else 1f,
                animationSpec = androidx.compose.animation.core.spring(0.5f, 520f),
                label = "tabDropScale"
            )
            val dropGlow by androidx.compose.animation.core.animateFloatAsState(
                targetValue = if (pressed) 0.34f else 0.22f,
                animationSpec = tween(if (economical) 0 else 160),
                label = "tabDropGlow"
            )
            val left by androidx.compose.animation.core.animateDpAsState(
                targetValue = if (dragCenter != null) with(density) { (dragCenter - itemPx / 2f).toDp() } else inset + itemWidth * selectedIndex,
                animationSpec = androidx.compose.animation.core.spring(0.72f, if (movingRight) slow else fast),
                label = "tabDropLeft"
            )
            val right by androidx.compose.animation.core.animateDpAsState(
                targetValue = if (dragCenter != null) with(density) { (dragCenter + itemPx / 2f).toDp() } else inset + itemWidth * (selectedIndex + 1),
                animationSpec = androidx.compose.animation.core.spring(0.72f, if (movingRight) fast else slow),
                label = "tabDropRight"
            )
            Box(
                modifier = Modifier
                    .padding(vertical = 6.dp)
                    .offset(x = left)
                    .width((right - left).coerceAtLeast(0.dp))
                    .fillMaxHeight()
                    .graphicsLayer {
                        scaleX = dropScale
                        scaleY = dropScale
                    }
                    .clip(capsule)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = dropGlow))
                    .border(
                        1.dp,
                        androidx.compose.ui.graphics.Brush.verticalGradient(
                            listOf(Color.White.copy(alpha = 0.32f), Color.White.copy(alpha = 0.04f))
                        ),
                        capsule
                    )
            )
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    // Нажатие отслеживается на первом проходе и ничего не поглощает: вкладки ниже
                    // получают свои нажатия как раньше.
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false, pass = androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                            pressed = true
                            try {
                                do {
                                    val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                                } while (event.changes.any { it.pressed })
                            } finally {
                                pressed = false
                            }
                        }
                    }
                    .pointerInput(insetPx, itemPx) {
                        detectHorizontalDragGestures(
                            onDragStart = { start -> dragX = start.x },
                            onDragCancel = { dragX = null },
                            onDragEnd = {
                                val x = dragX
                                dragX = null
                                if (x != null) {
                                    onSelect(((x - insetPx) / itemPx).toInt().coerceIn(0, bottomTabs.lastIndex))
                                }
                            }
                        ) { change, delta ->
                            change.consume()
                            if (delta != 0f) motion[1] = if (delta > 0f) 1 else 0
                            dragX = change.position.x
                        }
                    }
                    .padding(horizontal = inset)
            ) {
                bottomTabs.forEachIndexed { index, tab ->
                    val selected = if (dragCenter != null) {
                        index == ((dragCenter - insetPx) / itemPx).toInt().coerceIn(0, bottomTabs.lastIndex)
                    } else {
                        index == selectedIndex
                    }
                    val tintColor by androidx.compose.animation.animateColorAsState(
                        if (selected) {
                            tone?.accent(MaterialTheme.colorScheme.primary) ?: MaterialTheme.colorScheme.primary
                        } else {
                            (tone?.onGlass() ?: MaterialTheme.colorScheme.onSurface).copy(alpha = 0.82f)
                        },
                        animationSpec = tween(if (economical) 0 else 220),
                        label = "tabTint"
                    )
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .selectable(
                                selected = selected,
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                role = androidx.compose.ui.semantics.Role.Tab,
                                onClick = { onSelect(index) }
                            )
                    ) {
                        Icon(tab.icon, contentDescription = null, tint = tintColor, modifier = Modifier.size(24.dp))
                        Text(
                            stringResource(tab.labelRes),
                            color = tintColor,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun IllusionNavHost(
    app: IllusionApplication,
    modifier: Modifier = Modifier
) = SharedTransitionLayout(modifier = modifier) {
    // null (not chosen yet) reads as PHONE here - Splash routes a fresh install to Onboarding
    // before any real content renders, so this default is never actually shown to a user who
    // hasn't answered the onboarding prompt yet; it only matters for the brief pre-onboarding
    // frame and for pre-existing installs from before this feature (see SettingsRepository.uiMode).
    val uiMode by app.settingsRepository.uiMode.collectAsState(initial = UiMode.PHONE)
    val tvOverscanMarginPercent by app.settingsRepository.tvOverscanMarginPercent.collectAsState(initial = 0)
    // Wraps the real LocalHapticFeedback so every existing call site (6 files, .toggle()/
    // .reject()/.segmentTick()/.tick()) respects the Settings switch without being touched
    // individually - overriding the same CompositionLocal androidx itself provides.
    val hapticsEnabled by app.settingsRepository.hapticsEnabled.collectAsState(initial = true)
    val realHapticFeedback = LocalHapticFeedback.current
    // Resolves once per (mode, process) rather than on every recomposition - AUTO's device check
    // is cheap but there's no reason to repeat it. Explicit MAXIMUM/ECONOMICAL always win over the
    // AUTO guess. See PerformanceMode's own KDoc for the full list of what LocalEconomicalMode ends
    // up gating.
    val performanceModeContext = LocalContext.current
    val performanceMode by app.settingsRepository.performanceMode.collectAsState(
        initial = com.illusion.app.domain.model.PerformanceMode.AUTO
    )
    val economicalMode = remember(performanceMode) {
        when (performanceMode) {
            com.illusion.app.domain.model.PerformanceMode.MAXIMUM -> false
            com.illusion.app.domain.model.PerformanceMode.ECONOMICAL -> true
            com.illusion.app.domain.model.PerformanceMode.AUTO ->
                com.illusion.app.data.settings.DevicePerformance.isLowEndDevice(performanceModeContext)
        }
    }
    // Economical mode force-disables haptics regardless of the user's own hapticsEnabled switch -
    // one of the several things that setting bundles together (see PerformanceMode's own KDoc).
    val gatedHapticFeedback = remember(hapticsEnabled, economicalMode, realHapticFeedback) {
        object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                if (hapticsEnabled && !economicalMode) realHapticFeedback.performHapticFeedback(hapticFeedbackType)
            }
        }
    }
    val glassEffectEnabled by app.settingsRepository.glassEffectEnabled.collectAsState(initial = false)
    // Украшения интерфейса - каждое своим переключателем (Настройки → Графика). Значения по
    // умолчанию здесь совпадают с дефолтами репозитория, чтобы до первой эмиссии ничего не мигало.
    val posterAccentEnabled by app.settingsRepository.posterAccentEnabled.collectAsState(initial = true)
    val parallaxEnabled by app.settingsRepository.parallaxEnabled.collectAsState(initial = true)
    val visualEffects = remember(posterAccentEnabled, parallaxEnabled) {
        com.illusion.app.ui.common.VisualEffects(
            posterAccent = posterAccentEnabled,
            parallax = parallaxEnabled
        )
    }
    // Deliberately NOT unwrapped with `by` here - reading .value in this composable's own body
    // would make this whole scope (everything CompositionLocalProvider wraps, all the way down
    // to every screen) re-execute on every animation frame instead of just the leaf shimmer()
    // modifier that actually needs the live value. That storm of full-tree recomposition ~90-120
    // times/sec was confirmed with logcat timestamps during a tab switch. Passing the State object
    // through untouched keeps IllusionNavHost's own scope stable; only Modifier.shimmer()'s `.value`
    // read recomposes per frame.
    //
    // A plain state written by ShimmerClock (below, inside the provider) rather than a
    // rememberInfiniteTransition right here: that one asked for a frame callback on every frame
    // for the whole life of the app - during video playback and in the economical profile too,
    // where nothing reads the value.
    val shimmerProgressState = remember { mutableFloatStateOf(0f) }
        // Player is deliberately exempt from the overscan margin below - it's a fullscreen
        // immersive video surface with its own gesture zones/controls math built around actually
        // filling the screen, not general UI chrome. Squeezing it into an 84%-size box broke
        // playback outright on-device (reported: "ни один фильм нельзя посмотреть, сломана
        // верстка") rather than just looking letterboxed - video content also tolerates a sliver
        // of physical overscan cropping at the true edge far better than text/icons do, which is
        // the entire reason the margin exists for the rest of the UI in the first place.
        //
        // Computed as real WindowInsets (see TvSafeInsets.kt's own KDoc) rather than the old
        // "wrap the whole nav graph in Modifier.padding()" approach - that shrank the entire UI
        // (background included) into a smaller centered box instead of just nudging edge-adjacent
        // content in from the true screen edge, confirmed as a real bug per feedback.
        val configuration = LocalConfiguration.current
        val density = LocalDensity.current
        val tvMarginActive = (uiMode ?: UiMode.PHONE) == UiMode.TV && tvOverscanMarginPercent > 0
        val tvSafeInsets = if (tvMarginActive) {
            com.illusion.app.ui.common.tvOverscanWindowInsets(
                tvOverscanMarginPercent,
                configuration.screenWidthDp.dp,
                configuration.screenHeightDp.dp,
                density
            )
        } else {
            WindowInsets(0, 0, 0, 0)
        }
        val tvSafeMarginDp = if (tvMarginActive) {
            (minOf(configuration.screenWidthDp, configuration.screenHeightDp) * tvOverscanMarginPercent / 100f).dp
        } else {
            0.dp
        }
    CompositionLocalProvider(
        LocalSharedTransitionScope provides this,
        LocalUiMode provides (uiMode ?: UiMode.PHONE),
        LocalShimmerProgress provides shimmerProgressState,
        LocalHapticFeedback provides gatedHapticFeedback,
        com.illusion.app.ui.common.LocalEconomicalMode provides economicalMode,
        com.illusion.app.ui.common.LocalGlassEffectEnabled provides glassEffectEnabled,
        com.illusion.app.ui.common.LocalVisualEffects provides visualEffects,
        com.illusion.app.ui.common.LocalTvSafeMarginInsets provides tvSafeInsets,
        com.illusion.app.ui.common.LocalTvSafeMarginDp provides tvSafeMarginDp
    ) {
        val navController = rememberNavController()
        ShimmerClock(navController, economicalMode, shimmerProgressState)
        // Destinations with no Scaffold of their own (Details, Person, ...) render straight onto
        // whatever is behind them and rely on LocalContentColor for their default (unspecified)
        // Text colors - previously an outer Scaffold (removed when tab-switching moved off
        // NavController) supplied both via its default containerColor. A plain
        // Modifier.background() only paints pixels, it doesn't set LocalContentColor, so swapping
        // to that instead of Scaffold silently turned every color-less Text on those screens black
        // (Compose's fallback) even though the background itself looked right. Surface sets both,
        // same as Scaffold did.
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            // Overscan-safe margin (if any) is now threaded through as real WindowInsets (see
            // LocalTvSafeMarginInsets/tvSafeInsets above) - always fillMaxSize here, no outer
            // padding shrinking the whole graph/background into a smaller box.
            IllusionNavGraph(app, navController, modifier = Modifier.fillMaxSize())
        }
    }
}

private const val SHIMMER_PERIOD_MS = 1100L

/**
 * Drives [LocalShimmerProgress]: 0 -> 1 linearly every [SHIMMER_PERIOD_MS], then again from 0 -
 * the same sweep the infinite transition it replaces produced. Does not tick at all in the
 * economical profile (Modifier.shimmer() draws a flat color there and never reads the value) or
 * while the player is on top (no placeholder is visible under a full-screen video, and a per-frame
 * callback is the last thing a weak TV box needs during playback). Its own composable so that
 * following the current destination recomposes only this function, not the whole nav host.
 */
@Composable
private fun ShimmerClock(navController: NavHostController, economicalMode: Boolean, progress: MutableFloatState) {
    val currentEntry by navController.currentBackStackEntryAsState()
    val playerOnTop = currentEntry?.destination?.hasRoute<Destination.Player>() == true
    if (!economicalMode && !playerOnTop) {
        LaunchedEffect(Unit) {
            // The system "animator duration scale", which the infinite transition honoured too:
            // with animations switched off the placeholder simply stays flat.
            val scale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
            if (scale <= 0f) return@LaunchedEffect
            val periodNanos = (SHIMMER_PERIOD_MS * 1_000_000L * scale).toLong().coerceAtLeast(1L)
            val startNanos = withFrameNanos { it }
            while (true) {
                withFrameNanos { now ->
                    progress.floatValue = ((now - startNanos) % periodNanos).toFloat() / periodNanos
                }
            }
        }
    }
}

private const val NAV_TRANSITION_MS = 350

// Details' own fade (see the enterTransition/exitTransition KDoc below for why it's a plain fade,
// not a slide) used to share NAV_TRANSITION_MS with the slide-based transitions elsewhere on this
// screen - per feedback, that felt too abrupt paired with the shared-element poster/fanart motion
// happening at the same time. Slower and gentler on its own, independent of the slide transitions.
private const val DETAILS_FADE_MS = 500

@Composable
private fun IllusionNavGraph(app: IllusionApplication, navController: NavHostController, modifier: Modifier = Modifier) {
        val predictiveBackEnabled by app.settingsRepository.predictiveBackEnabled.collectAsState(initial = true)
        // Lives here (IllusionNavGraph's own scope, never disposed by internal route changes -
        // unlike the composable<Destination.Tabs> block below, which Details pushes right over)
        // so it can tell a genuine tab switch (Movies -> Series) apart from merely returning from
        // Details to the SAME tab - both look identical from inside that disposed/recomposed
        // block (Details push tears the whole Tabs composition down, so its own LaunchedEffect(category)
        // couldn't distinguish "fresh tab" from "back from Details" - confirmed bug: sort order
        // silently reset to default every time you opened a card and came back).
        var lastVisitedLibraryCategory by remember { mutableStateOf<Category?>(null) }
        // Outlives every destination (this scope is never disposed by route changes) - see its
        // one use in the Splash destination below.
        val newContentCheckScope = rememberCoroutineScope()
        NavHost(
            navController = navController,
            startDestination = Destination.Splash,
            modifier = modifier,
            // Material "shared axis X": the incoming screen slides in from the edge being
            // revealed while the outgoing one drifts a little the other way and fades - this is
            // also what gets scrubbed live by the predictive-back gesture (NavHost drives these
            // same transitions frame-by-frame off the swipe progress), instead of the library's
            // default flat 700ms crossfade.
            //
            // Destination.Details is the exception: its poster/fanart already animates via a
            // sharedElement bounds transform (see PosterCard/DetailsScreen), which is its own
            // independent motion from wherever the poster card sat in the grid to where it lands
            // in Details. Also sliding the *whole* Details screen sideways on top of that stacked
            // two motions together - the poster visibly "flew in from offscreen" on top of its own
            // bounds animation, which read as jank rather than one clean transform. A plain fade
            // leaves the shared element's own motion as the only motion, matching how Material's
            // container-transform pattern is meant to pair with a fade, not a second slide.
            enterTransition = {
                if (targetState.destination.hasRoute<Destination.Details>()) {
                    fadeIn(tween(DETAILS_FADE_MS))
                } else {
                    slideInHorizontally(tween(NAV_TRANSITION_MS, easing = FastOutSlowInEasing)) { it / 3 } +
                        fadeIn(tween(NAV_TRANSITION_MS))
                }
            },
            exitTransition = {
                if (targetState.destination.hasRoute<Destination.Details>()) {
                    fadeOut(tween(DETAILS_FADE_MS))
                } else {
                    slideOutHorizontally(tween(NAV_TRANSITION_MS, easing = FastOutSlowInEasing)) { -it / 6 } +
                        fadeOut(tween(NAV_TRANSITION_MS))
                }
            },
            popEnterTransition = {
                if (!predictiveBackEnabled) {
                    EnterTransition.None
                } else if (initialState.destination.hasRoute<Destination.Details>()) {
                    // Popping back FROM Details (initialState, the screen being left) - the
                    // returning screen should fade in too, matching the shared element animating
                    // back down onto its poster card rather than sliding underneath that motion.
                    fadeIn(tween(DETAILS_FADE_MS))
                } else {
                    // Every other pop (Settings/Favorites/Search/... back to Tabs, or any nested
                    // screen back to its parent) uses the same fade+scale-in Details already did -
                    // matches Android's own predictive-back convention (the destination is already
                    // sitting slightly behind/smaller and settles to full size as it's revealed)
                    // instead of a slide-in-from-the-edge, which used to only read correctly for a
                    // full system-driven swipe and looked like a plain re-entrance for a tap-back.
                    fadeIn(tween(NAV_TRANSITION_MS)) +
                        scaleIn(tween(NAV_TRANSITION_MS, easing = FastOutSlowInEasing), initialScale = 0.95f)
                }
            },
            popExitTransition = {
                if (!predictiveBackEnabled) {
                    ExitTransition.None
                } else if (initialState.destination.hasRoute<Destination.Details>()) {
                    // A plain fadeOut alone cross-dissolves in place - held partway through a
                    // predictive-back swipe, Details' poster/fanart and the Tabs grid underneath
                    // sit at the same overlapping alpha, reading as the destination "bleeding
                    // through" rather than Details visibly leaving. Pairing the fade with a slight
                    // scale-down (Material's own predictive-back convention) makes Details read as
                    // shrinking away even when the gesture is paused mid-swipe, not just at 60fps.
                    fadeOut(tween(DETAILS_FADE_MS)) + scaleOut(tween(DETAILS_FADE_MS), targetScale = 0.92f)
                } else {
                    // Same shrink-away treatment as Details, generalized - see popEnterTransition's
                    // comment above for why this replaced the old slide-out.
                    fadeOut(tween(NAV_TRANSITION_MS)) +
                        scaleOut(tween(NAV_TRANSITION_MS, easing = FastOutSlowInEasing), targetScale = 0.92f)
                }
            }
        ) {
            composable<Destination.Splash> {
                LaunchedEffect(Unit) {
                    // A manual "rescan now" still running (or not yet started) reattaches its own
                    // ScanProgress screen here instead of falling through to the tabs - the work
                    // itself survives a killed process fine (WorkManager, its own foreground
                    // service), but the *screen* showing its progress was only ever reachable via
                    // this nav graph's own transient back stack, which MIUI backgrounding this app
                    // long enough to kill the process (a real, reported occurrence) throws away -
                    // the user came back to what looked like the scan silently having been dropped.
                    val runningScanWorkId = WorkScheduler.runningOneTimeScanWorkId(app)
                    if (runningScanWorkId != null) {
                        navController.navigate(Destination.ScanProgress(runningScanWorkId.toString())) {
                            popUpTo(Destination.Splash) { inclusive = true }
                        }
                        return@LaunchedEffect
                    }
                    val hasSources = app.smbSourceRepository.observeSources().first().isNotEmpty()
                    if (hasSources) {
                        // Fire-and-forget (launch, not awaited) - a real SMB directory walk, even
                        // a "cheap" one, is still real network latency and must never delay
                        // opening the app itself. See NewContentNotifier's own KDoc.
                        // On the nav graph's scope, not this LaunchedEffect's: the navigate()
                        // just below pops Splash, its composition goes away with the exit
                        // transition (~350 ms) and a child of this effect was cancelled with it -
                        // long before a directory walk of the NAS finishes, so the "new files"
                        // banner on Home practically never appeared.
                        newContentCheckScope.launch { com.illusion.app.data.scan.NewContentNotifier.check(app.libraryScanner) }
                    }
                    val target = if (hasSources) Destination.Tabs else Destination.Onboarding
                    navController.navigate(target) {
                        popUpTo(Destination.Splash) { inclusive = true }
                    }
                }
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
            }

            composable<Destination.Onboarding> {
                OnboardingScreen(
                    smbSourceRepository = app.smbSourceRepository,
                    settingsRepository = app.settingsRepository,
                    onFinished = { workId ->
                        navController.navigate(Destination.ScanProgress(workId, allowDismiss = false)) {
                            popUpTo(Destination.Onboarding) { inclusive = true }
                        }
                    }
                )
            }

            composable<Destination.ScanProgress> { entry ->
                val route = entry.toRoute<Destination.ScanProgress>()
                ScanProgressScreen(
                    workId = route.workId,
                    libraryRepository = app.libraryRepository,
                    allowDismiss = route.allowDismiss,
                    onComplete = {
                        navController.navigate(Destination.Tabs) {
                            popUpTo(Destination.Tabs) { inclusive = true }
                        }
                    },
                    onDismiss = {
                        navController.navigate(Destination.Tabs) {
                            popUpTo(Destination.Tabs) { inclusive = true }
                        }
                    },
                    onOpenItem = { stableId -> navController.navigate(Destination.Details(stableId)) }
                )
            }

            composable<Destination.Tabs> {
                CompositionLocalProvider(LocalNavAnimatedVisibilityScope provides this) {
                    TabsHost(
                        app,
                        navController,
                        lastVisitedLibraryCategory = lastVisitedLibraryCategory,
                        onLibraryCategoryVisited = { lastVisitedLibraryCategory = it }
                    )
                }
            }
            composable<Destination.Downloads> {
                DownloadsScreen(
                    downloadRepository = app.downloadRepository,
                    libraryRepository = app.libraryRepository,
                    settingsRepository = app.settingsRepository,
                    onOpenItem = { stableId -> navController.navigate(Destination.Details(stableId)) },
                    onBack = { navController.popBackStack() }
                )
            }
            composable<Destination.Favorites> {
                CompositionLocalProvider(LocalNavAnimatedVisibilityScope provides this) {
                    FavoritesScreen(
                        libraryRepository = app.libraryRepository,
                        watchProgressRepository = app.watchProgressRepository,
                        onOpenItem = { stableId -> navController.navigate(Destination.Details(stableId)) },
                        onBack = { navController.popBackStack() }
                    )
                }
            }
            composable<Destination.History> {
                HistoryScreen(
                    libraryRepository = app.libraryRepository,
                    watchProgressRepository = app.watchProgressRepository,
                    onOpenItem = { stableId -> navController.navigate(Destination.Details(stableId)) },
                    onBack = { navController.popBackStack() }
                )
            }
            composable<Destination.Search> { entry ->
                CompositionLocalProvider(LocalNavAnimatedVisibilityScope provides this) {
                    val search = entry.toRoute<Destination.Search>()
                    SearchScreen(
                        libraryRepository = app.libraryRepository,
                        settingsRepository = app.settingsRepository,
                        initialQuery = search.initialQuery,
                        initialDisplayQuery = search.initialDisplayQuery,
                        onOpenItem = { stableId -> navController.navigate(Destination.Details(stableId)) },
                        onOpenSettings = { navController.navigate(Destination.Settings) },
                        onOpenFavorites = { navController.navigate(Destination.Favorites) },
                        onOpenHistory = { navController.navigate(Destination.History) },
                        onOpenDownloads = { navController.navigate(Destination.Downloads) },
                        onOpenTags = { navController.navigate(Destination.Tags) }
                    )
                }
            }
            composable<Destination.Tags> {
                CompositionLocalProvider(LocalNavAnimatedVisibilityScope provides this) {
                    TagsScreen(
                        libraryRepository = app.libraryRepository,
                        onSelectTag = { tag, label ->
                            navController.navigate(Destination.Search(initialQuery = tag, initialDisplayQuery = label)) {
                                popUpTo(Destination.Search()) { inclusive = true }
                            }
                        },
                        onBack = { navController.popBackStack() }
                    )
                }
            }
            composable<Destination.Details> { entry ->
                CompositionLocalProvider(LocalNavAnimatedVisibilityScope provides this) {
                    val details = entry.toRoute<Destination.Details>()
                    DetailsScreen(
                        stableId = details.stableId,
                        libraryRepository = app.libraryRepository,
                        watchProgressRepository = app.watchProgressRepository,
                        downloadRepository = app.downloadRepository,
                        audioTrackRepository = app.audioTrackRepository,
                        audioTrackProber = app.audioTrackProber,
                        onPlay = { stableId ->
                            navController.navigate(Destination.Player(stableId)) { launchSingleTop = true }
                        },
                        onPlayTrailer = { stableId ->
                            navController.navigate(Destination.Player(stableId, trailer = true)) { launchSingleTop = true }
                        },
                        onOpenPerson = { name -> navController.navigate(Destination.Person(name)) },
                        onOpenItem = { stableId -> navController.navigate(Destination.Details(stableId)) },
                        onBack = { navController.popBackStack() },
                        // Drilling through several Similar/series hops grows the back stack one
                        // card at a time (by design - a normal "back" from a deep card should land
                        // on the card the user actually came from, not skip straight home). This is
                        // the escape hatch for "I've gone deep and just want out" without breaking
                        // that per-card back behavior: clears everything above Tabs in one shot.
                        onGoHome = {
                            navController.navigate(Destination.Tabs) {
                                popUpTo<Destination.Tabs> { inclusive = false }
                                launchSingleTop = true
                            }
                        }
                    )
                }
            }
            composable<Destination.Collection> { entry ->
                val collection = entry.toRoute<Destination.Collection>()
                CollectionScreen(
                    name = collection.name,
                    libraryRepository = app.libraryRepository,
                    onOpenItem = { stableId -> navController.navigate(Destination.Details(stableId)) },
                    onBack = { navController.popBackStack() }
                )
            }

            composable<Destination.Person> { entry ->
                CompositionLocalProvider(LocalNavAnimatedVisibilityScope provides this) {
                    val person = entry.toRoute<Destination.Person>()
                    PersonScreen(
                        name = person.name,
                        libraryRepository = app.libraryRepository,
                        onOpenItem = { stableId -> navController.navigate(Destination.Details(stableId)) }
                    )
                }
            }
            composable<Destination.Player> { entry ->
                val player = entry.toRoute<Destination.Player>()
                PlayerScreen(
                    stableId = player.stableId,
                    isTrailer = player.trailer,
                    libraryRepository = app.libraryRepository,
                    watchProgressRepository = app.watchProgressRepository,
                    thumbnailRepository = app.thumbnailRepository,
                    generateThumbnailIfMissing = app::generateThumbnailIfMissing,
                    persistFinalWatchProgress = app::persistFinalWatchProgress,
                    settingsRepository = app.settingsRepository,
                    smbDataSourceFactory = app.smbDataSourceFactory,
                    downloadRepository = app.downloadRepository,
                    smbSourceRepository = app.smbSourceRepository,
                    credentialStore = app.credentialStore,
                    onBack = { navController.popBackStack() }
                )
            }
            composable<Destination.Settings> {
                SettingsRoute(app, navController, category = null)
            }
            composable<Destination.SettingsCategory> { entry ->
                SettingsRoute(app, navController, category = entry.toRoute<Destination.SettingsCategory>().key)
            }
            composable<Destination.Cache> {
                val context = LocalContext.current
                val settingsViewModel: SettingsViewModel = viewModel(
                    factory = SettingsViewModel.factory(app.smbSourceRepository, app.settingsRepository, app.thumbnailRepository, app.downloadRepository, app.backupManager, app.devAccessStore, app.libraryRepository, app.watchProgressRepository) { localIpv4Addresses(app) }
                )
                val cacheSizeBytes by settingsViewModel.cacheSizeBytes.collectAsState()
                val posterCacheSizeBytes by settingsViewModel.posterCacheSizeBytes.collectAsState()
                val fanartCacheSizeBytes by settingsViewModel.fanartCacheSizeBytes.collectAsState()
                CacheScreen(
                    cacheSizeBytes = cacheSizeBytes,
                    onRefreshCacheSize = { settingsViewModel.refreshCacheSize(context) },
                    onClearCache = { settingsViewModel.clearCache(context) },
                    posterCacheSizeBytes = posterCacheSizeBytes,
                    onClearPosterCache = { settingsViewModel.clearPosterCache(context) },
                    fanartCacheSizeBytes = fanartCacheSizeBytes,
                    onClearFanartCache = { settingsViewModel.clearFanartCache(context) },
                    imageCacheLimitMb = settingsViewModel.imageCacheLimitMb,
                    onSetImageCacheLimitMb = settingsViewModel::setImageCacheLimitMb,
                    onBack = { navController.popBackStack() }
                )
            }
            composable<Destination.AddMedia> {
                val context = LocalContext.current
                AddMediaScreen(
                    sourceRepository = app.smbSourceRepository,
                    smbClient = app.smbClient,
                    tmdbClient = app.tmdbClient,
                    nfoWriter = app.nfoWriter,
                    devAccessStore = app.devAccessStore,
                    onRescanNow = {
                        val workId = WorkScheduler.enqueueOneTimeScan(context)
                        navController.navigate(Destination.ScanProgress(workId.toString()))
                    },
                    onBack = { navController.popBackStack() }
                )
            }
            composable<Destination.AddSmbSource> {
                AddSmbSourceScreen(
                    smbSourceRepository = app.smbSourceRepository,
                    onSaved = { navController.popBackStack() }
                )
            }
            composable<Destination.EditSmbSource> { entry ->
                val route = entry.toRoute<Destination.EditSmbSource>()
                EditSmbSourceScreen(
                    sourceId = route.sourceId,
                    smbSourceRepository = app.smbSourceRepository,
                    onSaved = { navController.popBackStack() },
                    onBack = { navController.popBackStack() }
                )
            }
        }

        // Setting popEnterTransition/popExitTransition above to EnterTransition.None/
        // ExitTransition.None when predictiveBackEnabled is off does NOT stop the OS from doing a
        // live predictive-back swipe preview - it only removes our animation's alpha/scale, so
        // under a *held*, seekable gesture the destination screen still gets composed at once at
        // whatever partial progress and just snaps to fully visible with no fade to mask it,
        // reading as an even worse "bleed-through" than with the animation on. The only real way to
        // suppress the system preview is to make sure the ACTIVE back callback isn't
        // predictive-aware at all: androidx.activity.compose.BackHandler registers a plain
        // (non-animated) OnBackPressedCallback, and per the OnBackInvokedCallback contract, if
        // that's the topmost enabled callback the system skips the live-scrub preview entirely and
        // just waits for gesture completion. Composed after NavHost (and thus registered after, so
        // higher LIFO priority than NavHost's own internal predictive-back callback) - but gated on
        // canPop so it doesn't shadow TabsHost's own always-on exit-confirmation BackHandler when
        // sitting on the root Tabs destination with nothing left to pop.
        val currentBackStackEntry by navController.currentBackStackEntryAsState()
        val canPop = navController.previousBackStackEntry != null
        BackHandler(enabled = !predictiveBackEnabled && canPop) {
            navController.popBackStack()
        }
}

/**
 * Home + the three Library categories, all living in one NavBackStackEntry (Destination.Tabs).
 * Switching between them is a local Crossfade over [selectedCategory], not a NavController
 * navigation - see the KDoc on Destination.Tabs for the bug this sidesteps. Each category's
 * [androidx.compose.foundation.lazy.grid.LazyGridState] is hoisted here too, above the Crossfade,
 * so scroll position survives switching away and back without needing saveState/restoreState.
 */
@Composable
private fun TabsHost(
    app: IllusionApplication,
    navController: NavHostController,
    lastVisitedLibraryCategory: Category?,
    onLibraryCategoryVisited: (Category) -> Unit
) {
    val uiMode = LocalUiMode.current
    val haptics = LocalHapticFeedback.current

    // Destination.Tabs is the app's root screen (Splash pops itself off the back stack on
    // arrival) - a back gesture/press here would otherwise exit the Activity outright with no
    // confirmation, which is easy to trigger by accident with Android's edge swipe-back gesture.
    // A snackbar + a second back press within the window below is the same pattern most apps use
    // instead of a click-through confirm dialog, which would be far more intrusive for something
    // this frequent.
    val exitSnackbarHostState = remember { SnackbarHostState() }
    val backScope = rememberCoroutineScope()
    var awaitingExitConfirmation by remember { mutableStateOf(false) }
    val activity = androidx.activity.compose.LocalActivity.current
    BackHandler(enabled = true) {
        if (awaitingExitConfirmation) {
            activity?.finish()
        } else {
            awaitingExitConfirmation = true
            backScope.launch { exitSnackbarHostState.showSnackbar(app.getString(R.string.exit_confirm_message)) }
            backScope.launch {
                delay(2000)
                awaitingExitConfirmation = false
            }
        }
    }

    var selectedCategory by rememberSaveable { mutableStateOf<Category?>(null) }

    val movieGridState = rememberLazyGridState()
    val tvGridState = rememberLazyGridState()
    val cartoonGridState = rememberLazyGridState()
    val cartoonSeriesGridState = rememberLazyGridState()
    fun gridStateFor(category: Category) = when (category) {
        Category.MOVIES -> movieGridState
        Category.TV_SHOWS -> tvGridState
        Category.CARTOONS -> cartoonGridState
        Category.CARTOON_SERIES -> cartoonSeriesGridState
    }

    fun isTabSelected(tabCategory: Category?): Boolean = if (tabCategory == Category.CARTOONS) {
        selectedCategory == Category.CARTOONS || selectedCategory == Category.CARTOON_SERIES
    } else {
        selectedCategory == tabCategory
    }

    fun selectTab(tabCategory: Category?) {
        if (isTabSelected(tabCategory)) return
        haptics.segmentTick()
        selectedCategory = tabCategory
    }

    val tabContent: @Composable (Category?) -> Unit = { category ->
        if (category == null) {
            val homeViewModel: HomeViewModel = viewModel(
                factory = HomeViewModel.factory(app.libraryRepository, app.watchProgressRepository)
            )
            val continueWatching by homeViewModel.continueWatching.collectAsState()
            val randomPicks by homeViewModel.randomPicks.collectAsState()
            val collections by homeViewModel.collections.collectAsState()
            val hasNewContent by homeViewModel.hasNewContent.collectAsState()
            val homeContext = LocalContext.current
            val homeScope = rememberCoroutineScope()
            val resumeOfflineWarning = stringResource(R.string.details_offline_warning)
            HomeScreen(
                continueWatching = continueWatching,
                randomPicks = randomPicks,
                collections = collections,
                onRefreshRandomPicks = homeViewModel::refreshRandomPicks,
                onOpenSettings = { navController.navigate(Destination.Settings) },
                onOpenFavorites = { navController.navigate(Destination.Favorites) },
                onOpenHistory = { navController.navigate(Destination.History) },
                onOpenDownloads = { navController.navigate(Destination.Downloads) },
                onOpenSearch = { navController.navigate(Destination.Search()) },
                onOpenCollection = { name -> navController.navigate(Destination.Collection(name)) },
                onOpenItem = { stableId -> navController.navigate(Destination.Details(stableId)) },
                // Same rule as the Details screen's play button: away from the home network only
                // a finished download may open the player - anything else would land on the
                // player's own SMB error, which reads as a broken player rather than "no Wi-Fi".
                onResumeItem = { stableId ->
                    homeScope.launch {
                        val playable = com.illusion.app.ui.common.isOnLocalNetwork(homeContext) ||
                            app.downloadRepository.getForItem(stableId)?.status == com.illusion.app.data.local.entity.DownloadStatus.COMPLETED
                        if (playable) {
                            navController.navigate(Destination.Player(stableId)) { launchSingleTop = true }
                        } else {
                            android.widget.Toast.makeText(homeContext, resumeOfflineWarning, android.widget.Toast.LENGTH_LONG).show()
                        }
                    }
                },
                hasNewContent = hasNewContent,
                onRescanNow = {
                    homeViewModel.dismissNewContentBanner()
                    val workId = WorkScheduler.enqueueOneTimeScan(homeContext)
                    navController.navigate(Destination.ScanProgress(workId.toString()))
                },
                onDismissNewContentBanner = homeViewModel::dismissNewContentBanner
            )
        } else {
            val libraryViewModel: LibraryViewModel = viewModel(
                key = category.name,
                factory = LibraryViewModel.factory(app.libraryRepository, app.settingsRepository, category)
            )
            // This branch is only composed while `category` is the active tab (Crossfade disposes
            // it on switch, recomposing fresh on return) - LaunchedEffect(category) firing on every
            // fresh entry into composition was meant to be "reset sort/filters each time this tab
            // is navigated to" (per feedback), but that fresh-entry event ALSO fires when merely
            // returning from Details (which disposes this whole branch too, same as a real tab
            // switch does) - confirmed bug: sort order silently reset every time a card was opened
            // and backed out of. Guarding on lastVisitedLibraryCategory (hoisted above Details'
            // own disposal boundary, in IllusionNavGraph) restricts the reset to when `category`
            // actually differs from the last tab shown - a genuine switch, not a Details round trip.
            LaunchedEffect(category) {
                if (lastVisitedLibraryCategory != category) {
                    libraryViewModel.resetFilters()
                    onLibraryCategoryVisited(category)
                }
            }
            val items by libraryViewModel.items.collectAsState()
            val isLoading by libraryViewModel.isLoading.collectAsState()
            val sortOrder by libraryViewModel.sortOrder.collectAsState()
            val sortAscending by libraryViewModel.sortAscending.collectAsState()
            val genreFilter by libraryViewModel.genreFilter.collectAsState()
            val availableGenres by libraryViewModel.availableGenres.collectAsState()
            val yearFilter by libraryViewModel.yearFilter.collectAsState()
            val availableYears by libraryViewModel.availableYears.collectAsState()
            val countryFilter by libraryViewModel.countryFilter.collectAsState()
            val availableCountries by libraryViewModel.availableCountries.collectAsState()
            val seriesCounts by libraryViewModel.seriesCounts.collectAsState()
            val totalCount by libraryViewModel.totalCount.collectAsState()
            LibraryScreen(
                category = category,
                items = items,
                seriesCounts = seriesCounts,
                totalCount = totalCount,
                isLoading = isLoading,
                sortOrder = sortOrder,
                onSortOrderChange = libraryViewModel::setSortOrder,
                sortAscending = sortAscending,
                onSortAscendingChange = libraryViewModel::setSortAscending,
                genreFilter = genreFilter,
                onGenreFilterChange = libraryViewModel::setGenreFilter,
                availableGenres = availableGenres,
                yearFilter = yearFilter,
                onYearFilterChange = libraryViewModel::setYearFilter,
                availableYears = availableYears,
                countryFilter = countryFilter,
                onCountryFilterChange = libraryViewModel::setCountryFilter,
                availableCountries = availableCountries,
                gridState = gridStateFor(category),
                onOpenItem = { stableId -> navController.navigate(Destination.Details(stableId)) },
                onOpenSettings = { navController.navigate(Destination.Settings) },
                onOpenFavorites = { navController.navigate(Destination.Favorites) },
                onOpenHistory = { navController.navigate(Destination.History) },
                onOpenDownloads = { navController.navigate(Destination.Downloads) },
                onOpenSearch = { navController.navigate(Destination.Search()) },
                onCategoryChange = { newCategory -> selectedCategory = newCategory }
            )
        }
    }

    val isPortraitPhone = uiMode != UiMode.TV &&
        LocalConfiguration.current.orientation != Configuration.ORIENTATION_LANDSCAPE
    val tabsGlassState = com.illusion.app.ui.common.rememberGlassBackdropState()
    val tabsGlass = if (com.illusion.app.ui.common.isGlassActive() && isPortraitPhone) tabsGlassState else null

    val content: @Composable (PaddingValues) -> Unit = { innerPadding ->
        // Was a plain Crossfade, whose outgoing and incoming content overlap at the midpoint of the
        // transition: two different screen titles ("ИЛЛЮЗИОН" over "Фильмы") and two copies of the
        // header icons were drawn on top of each other for ~100ms, which reads as the title
        // twitching in the top-left corner rather than as a fade. Verified frame-by-frame from a
        // screen recording - the title's own position never moves, the letters are just doubled.
        // Sequencing the two halves (old fades out, then new fades in) removes the overlap without
        // making the switch feel slower - each half is half the previous total duration.
        // The header "spreading apart and snapping back" on the first switch to a tab turned out
        // not to be this transition at all - LibraryScreen drew its header without the grid's
        // horizontal contentPadding while the list was still loading (fixed there). This fade is
        // the original behaviour and stays.
        // Стеклянная панель вкладок лежит ПОВЕРХ контента: вкладка занимает всю высоту, а высоту
        // панели получает через LocalBottomBarOverlap и сама прибавляет к нижнему отступу своей
        // прокрутки. Тот же слой контента записывается для размытия под панелью.
        val glassBar = tabsGlass != null
        androidx.compose.runtime.CompositionLocalProvider(
            com.illusion.app.ui.common.LocalBottomBarOverlap provides
                if (glassBar) innerPadding.calculateBottomPadding() else 0.dp
        ) {
            Crossfade(
                targetState = selectedCategory,
                animationSpec = tween(com.illusion.app.ui.common.economicalDurationMs(200)),
                modifier = if (tabsGlass != null) {
                    Modifier.glassBackdropSource(tabsGlass)
                } else {
                    Modifier.padding(innerPadding)
                },
                label = "tabs"
            ) { category -> tabContent(category) }
        }
    }

    val railItems: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit = {
        bottomTabs.forEach { tab ->
            val selected = isTabSelected(tab.category)
            val interactionSource = remember { MutableInteractionSource() }
            NavigationRailItem(
                            colors = androidx.compose.material3.NavigationRailItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                            ),
                selected = selected,
                onClick = { selectTab(tab.category) },
                icon = { Icon(tab.icon, contentDescription = stringResource(tab.labelRes)) },
                label = { Text(stringResource(tab.labelRes)) },
                interactionSource = interactionSource,
                modifier = Modifier.focusHighlight(interactionSource)
            )
        }
    }

    val isPhoneLandscape = uiMode != UiMode.TV &&
        LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    // Rotating a phone between the two landscape orientations physically swaps which edge the
    // front camera's display cutout sits on - docking the rail to a fixed side (or guessing from
    // Surface.rotation, tried first and wrong on this device) put it right on top of the cutout
    // for one of the two rotations. Read the real cutout inset instead (same source of truth
    // DetailsScreen already uses to mirror its own safe-area padding) and dock the rail to
    // whichever side does NOT have it.
    val cutoutInsets = WindowInsets.displayCutout
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    // TV-only: always left, ignoring the cutout reading entirely - a real TV Box has no physical
    // camera to dodge, and a real Xiaomi TV Box confirmed reporting a large nonzero displayCutout
    // inset anyway (an OEM quirk, not a real notch), which flipped the rail to the right AND (via
    // LibraryScreen's own cutout-avoidance padding) pushed the whole grid away from the true left
    // edge, leaving a big dead gap between content and the rail ("сериалы уехали от края экрана").
    // Phone landscape keeps the real cutout-based side detection - that one's a genuine notch.
    val railOnLeft = uiMode == UiMode.TV ||
        cutoutInsets.getLeft(density, layoutDirection) <= cutoutInsets.getRight(density, layoutDirection)

    // The TV Box target has no touchscreen, so the bottom NavigationBar used on phones in
    // portrait is a D-pad dead end: it lives in a separate Scaffold slot below the scrollable
    // screen content, and DPAD_DOWN from the last focusable item on screen never reaches it
    // (verified on-device - Compose's scrollable modifier absorbs the key event once the
    // direction matches the scroll axis, rather than handing it to directional focus search once
    // there's nothing left to scroll). A left-edge NavigationRail is reachable via DPAD_LEFT from
    // any point in the content column instead, which isn't the axis vertical carousels/lists
    // scroll on. Phone landscape uses the same side-rail layout (not because of D-pad, but because
    // a bottom bar wastes too much of the little vertical room landscape already has) - side
    // instead of bottom also matches the phone's own wider-than-tall shape in that orientation.
    if (uiMode == UiMode.TV || isPhoneLandscape) {
        // Real safe-area margin now (see TvSafeInsets.kt) - the rail only gets pushed off the
        // TRUE outer screen edge it actually sits against (plus top/bottom), not both horizontal
        // sides, since its inner edge already borders real content rather than a cropped edge.
        // Tab content (Home/Library/...) is NOT wrapped in outer padding here - each of those
        // screens has its own Scaffold with its own background, and wrapping THAT in outer
        // padding would shrink its background into a smaller box, the exact bug this rework was
        // for. They pick up the same margin themselves via tvSafeContentWindowInsets() on their
        // own Scaffold's contentWindowInsets instead - see HomeScreen.kt/LibraryScreen.kt.
        val tvSafeMarginDp = com.illusion.app.ui.common.LocalTvSafeMarginDp.current
        // Стрелка из меню в сторону контента: обычный поиск фокуса брал ближайший по высоте
        // элемент - с «Главной» это была иконка «Поиск» в шапке, через весь экран. Теперь фокус
        // входит в контент как в группу - на ближайший к меню элемент.
        val contentFocus = remember { androidx.compose.ui.focus.FocusRequester() }
        val railScope = androidx.compose.runtime.rememberCoroutineScope()
        val railExitToContent = Modifier.focusProperties {
            onExit = {
                val towardContent = if (railOnLeft) androidx.compose.ui.focus.FocusDirection.Right else androidx.compose.ui.focus.FocusDirection.Left
                if (requestedFocusDirection == towardContent) {
                    // Запрос прямо здесь, внутри текущего перехода фокуса, отменялся вместе с
                    // ним - первое нажатие пропадало (проверено на TV Box). Поэтому - после.
                    cancelFocusChange()
                    railScope.launch { contentFocus.requestFocus(towardContent) }
                }
            }
        }
        // Начальный фокус на TV: без него первое нажатие пульта после запуска уходило лишь на то,
        // чтобы фокус вообще появился, и терялось. Ставим сразу на первую карточку контента.
        if (uiMode == UiMode.TV) {
            androidx.compose.runtime.LaunchedEffect(Unit) {
                kotlinx.coroutines.delay(500)
                contentFocus.requestFocus(if (railOnLeft) androidx.compose.ui.focus.FocusDirection.Right else androidx.compose.ui.focus.FocusDirection.Left)
            }
        }
        Row(modifier = Modifier.fillMaxSize()) {
            if (railOnLeft) {
                NavigationRail(content = railItems, modifier = railExitToContent.padding(start = tvSafeMarginDp, top = tvSafeMarginDp, bottom = tvSafeMarginDp))
            }
            Box(modifier = Modifier.weight(1f).focusRequester(contentFocus).focusGroup()) {
                content(PaddingValues())
            }
            if (!railOnLeft) {
                NavigationRail(content = railItems, modifier = railExitToContent.padding(end = tvSafeMarginDp, top = tvSafeMarginDp, bottom = tvSafeMarginDp))
            }
        }
    } else {
        Scaffold(
            // See the matching comment that used to live on the outer Scaffold in
            // IllusionNavHostContent - every screen in NavHost handles its own insets, this Scaffold
            // only needs to reserve space for its own bottom bar.
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = { SnackbarHost(exitSnackbarHostState) },
            bottomBar = {
                // Was rememberLatchedNavigationBarsInsets() (same monotonic-max-of-real-and-
                // ambient-inset workaround as the status bar fix) - on this device it latched onto
                // an inset taller than the real gesture-nav bar and never came back down (the latch
                // only ever grows), leaving a permanent dark gap above the visible bar that the
                // user could see instantly disappear/reappear as the ambient and real readings
                // briefly disagreed during a heavy relayout (e.g. a Library sort switch). The
                // status-bar bleed-through bug this pattern was built for doesn't apply here -
                // plain default insets render correctly.
                if (tabsGlass != null) {
                    GlassTabBar(
                        glass = tabsGlass,
                        selectedIndex = bottomTabs.indexOfFirst { isTabSelected(it.category) }.coerceAtLeast(0),
                        onSelect = { index -> selectTab(bottomTabs[index].category) }
                    )
                } else NavigationBar {
                    bottomTabs.forEach { tab ->
                        val selected = isTabSelected(tab.category)
                        val interactionSource = remember { MutableInteractionSource() }
                        NavigationBarItem(
                            colors = androidx.compose.material3.NavigationBarItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                            ),
                            selected = selected,
                            onClick = { selectTab(tab.category) },
                            icon = { Icon(tab.icon, contentDescription = stringResource(tab.labelRes)) },
                            label = { Text(stringResource(tab.labelRes)) },
                            interactionSource = interactionSource,
                            modifier = Modifier.focusHighlight(interactionSource)
                        )
                    }
                }
            }
        ) { innerPadding ->
            content(innerPadding)
        }
    }
}

@Composable
private fun SettingsRoute(
    app: IllusionApplication,
    navController: NavHostController,
    category: String?
) {
    val context = LocalContext.current
    val settingsViewModel: SettingsViewModel = viewModel(
        factory = SettingsViewModel.factory(app.smbSourceRepository, app.settingsRepository, app.thumbnailRepository, app.downloadRepository, app.backupManager, app.devAccessStore, app.libraryRepository, app.watchProgressRepository) { localIpv4Addresses(app) }
    )
    val sources by settingsViewModel.sources.collectAsState()
    val sourcesMissingPassword by settingsViewModel.sourcesMissingPassword.collectAsState()
    val sourcesInWrongSubnet by settingsViewModel.sourcesInWrongSubnet.collectAsState()
    val mergePlan by settingsViewModel.mergePlan.collectAsState()
    val sourceItemCounts by settingsViewModel.sourceItemCounts.collectAsState()
    val cacheSizeBytes by settingsViewModel.cacheSizeBytes.collectAsState()
    val downloadsSizeBytes by settingsViewModel.downloadsSizeBytes.collectAsState()
    val recoveredDownloadsCount by settingsViewModel.recoveredDownloadsCount.collectAsState()
    val pendingImportSources by settingsViewModel.pendingImportSources.collectAsState()
    val backupMessage by settingsViewModel.backupMessage.collectAsState()
    val isScanRunning by remember(context) { WorkScheduler.isOneTimeScanRunning(context) }.collectAsState(initial = false)
    val scanCoroutineScope = rememberCoroutineScope()
    // Explicitly scoped to the Activity (not this NavBackStackEntry) so it resolves to
    // the exact same instance MainActivity's top-level UpdatePrompt observes - the
    // manual "Проверить обновления" button here needs to trigger the same dialog that
    // lives above the whole NavHost, not a second independent ViewModel/dialog nobody
    // ever sees rendered.
    val updateViewModel: com.illusion.app.ui.update.UpdateViewModel = viewModel(
        viewModelStoreOwner = context as androidx.activity.ComponentActivity,
        factory = com.illusion.app.ui.update.UpdateViewModel.factory(app, app.updateChecker, app.localUpdateChecker, app.settingsRepository)
    )
    val upToDateMessage by updateViewModel.upToDateMessage.collectAsState()
    val isCheckingForUpdates by updateViewModel.isChecking.collectAsState()
    SettingsScreen(
        category = category,
        onOpenCategory = { key -> navController.navigate(Destination.SettingsCategory(key)) },
        sources = sources,
        sourcesMissingPassword = sourcesMissingPassword,
        sourcesInWrongSubnet = sourcesInWrongSubnet,
        mergePlan = mergePlan,
        onMergeSources = { keep, remove -> settingsViewModel.previewMerge(from = remove, into = keep) },
        onApplyMerge = { settingsViewModel.applyMerge(it) },
        onDismissMerge = { settingsViewModel.dismissMerge() },
        sourceItemCounts = sourceItemCounts,
        playerMode = settingsViewModel.playerMode,
        onPlayerModeChange = settingsViewModel::setPlayerMode,
        externalPlayerPackage = settingsViewModel.externalPlayerPackage,
        onExternalPlayerPackageChange = settingsViewModel::setExternalPlayerPackage,
        playerBufferSize = settingsViewModel.playerBufferSize,
        onPlayerBufferSizeChange = settingsViewModel::setPlayerBufferSize,
        performanceMode = settingsViewModel.performanceMode,
        onPerformanceModeChange = settingsViewModel::setPerformanceMode,
        cacheSizeBytes = cacheSizeBytes,
        onRefreshCacheSize = { settingsViewModel.refreshCacheSize(context) },
        onOpenCache = { navController.navigate(Destination.Cache) },
        uiMode = settingsViewModel.uiMode,
        onUiModeChange = { mode -> settingsViewModel.setUiMode(mode) },
        tvOverscanMarginPercent = settingsViewModel.tvOverscanMarginPercent,
        onTvOverscanMarginPercentChange = { percent -> settingsViewModel.setTvOverscanMarginPercent(percent) },
        defaultSortOrder = settingsViewModel.defaultSortOrder,
        onDefaultSortOrderChange = settingsViewModel::setDefaultSortOrder,
        hapticsEnabled = settingsViewModel.hapticsEnabled,
        onHapticsEnabledChange = settingsViewModel::setHapticsEnabled,
        predictiveBackEnabled = settingsViewModel.predictiveBackEnabled,
        onPredictiveBackEnabledChange = settingsViewModel::setPredictiveBackEnabled,
        glassEffectEnabled = settingsViewModel.glassEffectEnabled,
        onGlassEffectEnabledChange = settingsViewModel::setGlassEffectEnabled,
        posterAccentEnabled = settingsViewModel.posterAccentEnabled,
        onPosterAccentEnabledChange = settingsViewModel::setPosterAccentEnabled,
        parallaxEnabled = settingsViewModel.parallaxEnabled,
        onParallaxEnabledChange = settingsViewModel::setParallaxEnabled,
        accentColor = settingsViewModel.accentColor,
        onAccentColorChange = settingsViewModel::setAccentColor,
        themeMode = settingsViewModel.themeMode,
        onThemeModeChange = settingsViewModel::setThemeMode,
        onRescanNow = {
            val workId = WorkScheduler.enqueueOneTimeScan(context)
            navController.navigate(Destination.ScanProgress(workId.toString()))
        },
        onRescanForceNow = {
            val workId = WorkScheduler.enqueueOneTimeScan(context, force = true)
            navController.navigate(Destination.ScanProgress(workId.toString()))
        },
        isScanRunning = isScanRunning,
        onOpenRunningScan = {
            scanCoroutineScope.launch {
                val workId = WorkScheduler.runningOneTimeScanWorkId(context)
                if (workId != null) {
                    navController.navigate(Destination.ScanProgress(workId.toString()))
                }
            }
        },
        downloadsFolderUri = settingsViewModel.downloadsFolderUri,
        onPickDownloadsFolder = { uri -> settingsViewModel.setDownloadsFolderUri(context, uri) },
        downloadsSizeBytes = downloadsSizeBytes,
        onRefreshDownloadsSize = { settingsViewModel.refreshDownloadsSize() },
        onClearDownloads = { settingsViewModel.clearAllDownloads() },
        onRecoverDownloads = { uri -> settingsViewModel.recoverDownloads(uri) },
        recoveredDownloadsCount = recoveredDownloadsCount,
        onDismissRecoveredDownloadsMessage = { settingsViewModel.dismissRecoveredDownloadsMessage() },
        onExportBackup = { uri -> settingsViewModel.exportBackup(context, uri) },
        onImportBackup = { uri -> settingsViewModel.importBackup(context, uri) },
        pendingImportSources = pendingImportSources,
        onConfirmImportSource = { password -> settingsViewModel.confirmImportSource(context, password) },
        onSkipImportSource = { settingsViewModel.skipImportSource(context) },
        backupMessage = backupMessage,
        onDismissBackupMessage = { settingsViewModel.dismissBackupMessage() },
        onAddSource = { navController.navigate(Destination.AddSmbSource) },
        onEditSource = { source -> navController.navigate(Destination.EditSmbSource(source.id)) },
        onDeleteSource = { source -> settingsViewModel.deleteSource(source) },
        onSourceEnabledChange = { source, enabled -> settingsViewModel.setSourceEnabled(source, enabled) },
        onResetToDefaults = { settingsViewModel.resetToDefaults() },
        onFactoryReset = { settingsViewModel.factoryReset(context) },
        hasDevPassword = settingsViewModel::hasDevPassword,
        onGenerateDevPassword = settingsViewModel::generateDevPassword,
        onVerifyDevPassword = settingsViewModel::verifyDevPassword,
        isDevAccessRemembered = settingsViewModel::isDevAccessRemembered,
        onRememberDevAccess = settingsViewModel::rememberDevAccess,
        onForgetDevAccess = settingsViewModel::forgetDevAccess,
        onDevAccessGranted = { navController.navigate(Destination.AddMedia) },
        onCheckForUpdates = { updateViewModel.checkForUpdate(force = true) },
        upToDateMessage = upToDateMessage,
        isCheckingForUpdates = isCheckingForUpdates,
        onDismissUpToDateMessage = { updateViewModel.dismissUpToDateMessage() },
        updateCheckIntervalHours = updateViewModel.updateCheckIntervalHours,
        onUpdateCheckIntervalChange = { hours -> updateViewModel.setUpdateCheckIntervalHours(hours) },
        updateSource = updateViewModel.updateSource,
        onUpdateSourceChange = { source -> updateViewModel.setUpdateSource(source) },
        localUpdateSourceId = updateViewModel.localUpdateSourceId,
        onLocalUpdateSourceIdChange = { sourceId -> updateViewModel.setLocalUpdateSourceId(sourceId) },
        onBack = { navController.popBackStack() }
    )

}

