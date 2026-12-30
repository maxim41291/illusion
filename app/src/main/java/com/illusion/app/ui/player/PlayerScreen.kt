@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.illusion.app.ui.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioManager
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import android.util.Rational
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import androidx.compose.ui.graphics.toArgb
import com.illusion.app.R
import com.illusion.app.data.player.SmbDataSourceFactory
import com.illusion.app.data.repository.DownloadRepository
import com.illusion.app.data.repository.LibraryRepository
import com.illusion.app.data.repository.ThumbnailRepository
import com.illusion.app.data.repository.WatchProgressRepository
import com.illusion.app.ui.common.focusHighlight
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class DragMode { NONE, SEEK, BRIGHTNESS, VOLUME }

/** Brightness/volume drags only trigger within this fraction of the screen width from each edge -
 * the middle stays neutral so it doesn't fight with taps/drags meant for the center controls. */
private const val EDGE_ZONE_FRACTION = 0.3f

/** Brightness/volume drags reach their full 0-100% swing over this fraction of the screen height,
 * not the full height - dividing by the whole screen height (tried first) meant covering the full
 * range required dragging your thumb literally up to the physical top/bottom edge of the display,
 * which is awkward to reach and easy to have swallowed by system gesture areas up there. Scaling
 * against a shorter effective range makes the same 0-100% swing reachable from a comfortable
 * middle stretch of the screen instead. */
private const val VERTICAL_GESTURE_RANGE_FRACTION = 0.55f

/** No tap/double-tap/hold/drag gesture starts within this distance of either screen edge - matches
 * the same reasoning as Details' fanart hit-region fix (a touch that close to the bezel is an easy
 * accidental hit, and it's also where the OS's own edge-swipe-back gesture lives). */
private val EDGE_DEAD_ZONE = 32.dp

/** How often a held press re-fires the seek step while holdToSeek is active. */
private const val HOLD_SEEK_INTERVAL_MS = 400L

/** How long a press must be held before hold-to-seek arms and starts stepping - the platform's
 * own [androidx.compose.ui.platform.ViewConfiguration.longPressTimeoutMillis] (~500ms) was used
 * before, but that's tuned for a generic long-press, not specifically for "the user actually
 * wants to hold-seek rather than just pausing their tap a beat longer than usual" - per feedback,
 * a longer, more deliberate hold reads as more intentional and cuts down on accidental triggers. */
private const val HOLD_SEEK_ARM_DELAY_MS = 900L

@Composable
fun PlayerScreen(
    stableId: String,
    isTrailer: Boolean = false,
    libraryRepository: LibraryRepository,
    watchProgressRepository: WatchProgressRepository,
    thumbnailRepository: ThumbnailRepository,
    generateThumbnailIfMissing: (com.illusion.app.data.local.entity.MediaItemEntity) -> Unit,
    persistFinalWatchProgress: (stableId: String, positionMs: Long, durationMs: Long, watched: Boolean, updatedAtMs: Long) -> Unit,
    settingsRepository: com.illusion.app.data.settings.SettingsRepository,
    smbDataSourceFactory: SmbDataSourceFactory,
    downloadRepository: DownloadRepository,
    smbSourceRepository: com.illusion.app.data.repository.SmbSourceRepository,
    credentialStore: com.illusion.app.data.smb.SmbCredentialStore,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val viewModel: PlayerViewModel = viewModel(
        factory = PlayerViewModel.factory(
            libraryRepository,
            watchProgressRepository,
            thumbnailRepository,
            generateThumbnailIfMissing,
            persistFinalWatchProgress,
            settingsRepository,
            smbDataSourceFactory,
            downloadRepository,
            smbSourceRepository,
            credentialStore,
            context
        )
    )
    LaunchedEffect(stableId, isTrailer) { viewModel.load(stableId, playTrailer = isTrailer) }
    val uiState by viewModel.state.collectAsState()
    val oldVideoEnhanceCartoon by viewModel.oldVideoEnhanceCartoon.collectAsState()
    // Collected (not read as a plain viewModel.player property access) so this composition
    // actually recomposes when reloadPlayer() swaps in a fresh ExoPlayer instance - a plain
    // property read wouldn't be observed by Compose's snapshot system.
    val currentPlayer by viewModel.playerState.collectAsState()
    val videoSurfaceGeneration by viewModel.videoSurfaceGeneration.collectAsState()
    val castState by viewModel.castState.collectAsState()
    val castPermissionGate = com.illusion.app.ui.smbsource.rememberLocalNetworkPermissionGate {
        android.widget.Toast.makeText(context, R.string.player_cast_permission_required, android.widget.Toast.LENGTH_LONG).show()
    }
    val noExternalAppMessage = stringResource(R.string.player_open_external_no_app)

    // Settings' "external player" choice (see SettingsRepository.playerMode) is applied once by
    // PlayerViewModel.load() itself - this screen's only job when that fires is to hand the OS the
    // intent and get out of the way, since there's no internal playback to show for this session.
    LaunchedEffect(Unit) {
        viewModel.launchExternalPlayer.collect { intent ->
            runCatching { context.startActivity(intent) }.onFailure {
                android.widget.Toast.makeText(context, noExternalAppMessage, android.widget.Toast.LENGTH_SHORT).show()
            }
            onBack()
        }
    }

    KeepImmersiveFullscreen()
    KeepScreenOn()

    // GestureLayer's own drag-seek toast ("1:15:34  +0:13") and this screen's buffering spinner
    // both render centered at the exact same point (see centerToastOffsetPx's own KDoc at the
    // GestureLayer call site) but are otherwise two fully independent composables with no
    // awareness of each other - swiping to seek again before the PREVIOUS committed seek's
    // buffering has finished (or a swipe overlapping a hold-to-seek tick) showed both stacked on
    // top of each other: the spinner's bare arc and "Буферизация" text bleeding through the seek
    // toast's own rounded background, reported by the user with screenshots of exactly this.
    // Threaded up from GestureLayer via onCenterToastVisibleChange so the spinner can yield to it.
    var centerSeekToastVisible by remember { mutableStateOf(false) }

    // The scrub thumbnail/time preview shown while dragging the actual seek bar (not GestureLayer's
    // swipe-anywhere toast above) is rendered here at the screen level, not inside BottomGradientBar
    // itself - see BottomGradientBar's own KDoc on onSeekDragPositionChange for the two separate
    // real bugs that came from trying to keep it self-contained inside that bar's own layout.
    var seekDragPositionMs by remember { mutableStateOf<Long?>(null) }

    var controlsVisible by remember { mutableStateOf(true) }
    // TV D-pad had no way to bring the controls back once they auto-hid: everything here
    // (GestureLayer's onSingleTap toggle included) was wired purely for touch, so on a real
    // remote - once focus fell off whatever button last had it as the controls disappeared -
    // there was nothing left focused for DPAD_CENTER/Enter to land on at all (confirmed:
    // "повторное нажатие на центр пульта не открывает интерфейс плеера"). This dedicated
    // full-screen focus target sits underneath everything else, stays focusable even with no
    // controls on screen, and re-claims focus itself the moment controlsVisible goes false so a
    // remote press always has somewhere to be delivered.
    val rootFocusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { rootFocusRequester.requestFocus() }
    LaunchedEffect(controlsVisible) {
        if (!controlsVisible) rootFocusRequester.requestFocus()
    }
    // Revealing the controls put focus back on the root above, not on any of the actual buttons -
    // the root spans the whole screen and geometrically overlaps every button inside it, so
    // Compose's directional (D-pad arrow) focus search from it had no sane "nearest neighbor" to
    // land on and just stayed put (confirmed on-device: "кнопки в плеере нельзя выбрать, только
    // плеер по нажатию появляется"). Explicitly moving focus onto the play/pause button - the
    // most central, always-reachable control - the moment the controls become visible fixes this;
    // from there D-pad arrows can navigate normally between real sibling buttons instead of never
    // leaving the oversized root.
    val controlsFocusRequester = remember { FocusRequester() }
    LaunchedEffect(controlsVisible, uiState.isLoading) {
        if (controlsVisible && !uiState.isLoading) {
            runCatching { controlsFocusRequester.requestFocus() }
        }
    }
    var isLocked by remember { mutableStateOf(false) }
    var showAudioDialog by remember { mutableStateOf(false) }
    var showSubtitleDialog by remember { mutableStateOf(false) }
    var showSpeedDialog by remember { mutableStateOf(false) }
    // There was no BackHandler here at all - the system/remote Back button always fell straight
    // through to onBack() (exiting the player entirely) regardless of what was open on top,
    // confirmed on-device: pressing Back to close the settings panel or just hide the controls
    // instead kicked all the way out to the Details screen. Closes whichever's open first (panel/
    // dialog takes priority over merely hiding the controls); only when NOTHING is showing does
    // Back fall through to the natural nav-pop below.
    androidx.activity.compose.BackHandler(
        enabled = showSpeedDialog || showSubtitleDialog || showAudioDialog || controlsVisible
    ) {
        when {
            showSpeedDialog -> showSpeedDialog = false
            showSubtitleDialog -> showSubtitleDialog = false
            showAudioDialog -> showAudioDialog = false
            controlsVisible -> controlsVisible = false
        }
    }
    var resizeMode by remember { mutableIntStateOf(AspectRatioFrameLayout.RESIZE_MODE_FIT) }
    var resizeModeLabel by remember { mutableStateOf<String?>(null) }
    var sharpenToggleLabel by remember { mutableStateOf<String?>(null) }
    var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }
    // Which PlayerView the subtitle style was last applied to, and with which settings - see the
    // AndroidView update block. Plain holder, not state: nothing has to recompose when it changes.
    val appliedSubtitleStyle = remember { arrayOfNulls<Any>(2) }
    // Height of the bottom bar - the scrub preview is positioned off it. Latched (only ever
    // grows): the first frames come before the bar's own onSizeChanged has fired.
    var bottomBarHeightPx by remember { mutableIntStateOf(0) }
    // The skip-intro / next-episode / to-the-scene banners sit in the bottom corner - exactly where
    // the seek row is while the controls are up (user screenshot: the white "next episode" pill
    // lying across the seek bar and the duration). Lifted above the bar for as long as it shows.
    val bannerLiftPx by androidx.compose.animation.core.animateIntAsState(
        targetValue = if (controlsVisible && !isLocked) bottomBarHeightPx else 0,
        label = "bannerLift"
    )

    // PlayerView sets its content frame's aspect ratio from onVideoSizeChanged, which the GL
    // effects pipeline never fires (see PlayerViewModel.updateAspectRatioFromTracks). Applying the
    // Format-derived ratio has to happen from the AndroidView update block rather than once from a
    // LaunchedEffect: rotating re-binds the player (see the orientation effect below), and that
    // re-bind resets the content frame's ratio back to "unknown" with no callback to restore it -
    // which is exactly why resize modes looked dead in landscape.
    // Free-form pinch zoom on top of whatever resize mode is active. Applied as a plain View
    // scale on PlayerView's content frame - it never touches the decoder, the effects pipeline or
    // the surface itself, so it composes with sharpen/HDR exactly like the resize modes do.
    var videoZoom by remember { mutableFloatStateOf(1f) }
    var pinchZoomLabel by remember { mutableStateOf<String?>(null) }
    var pinchZoomLabelJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val pinchZoomScope = rememberCoroutineScope()

    fun findContentFrame(view: PlayerView): AspectRatioFrameLayout? {
        fun find(v: android.view.View): AspectRatioFrameLayout? = when {
            v is AspectRatioFrameLayout -> v
            v is android.view.ViewGroup -> (0 until v.childCount)
                .asSequence()
                .mapNotNull { find(v.getChildAt(it)) }
                .firstOrNull()
            else -> null
        }
        return find(view)
    }

    fun applyZoom(view: PlayerView, zoom: Float) {
        findContentFrame(view)?.let { frame ->
            frame.scaleX = zoom
            frame.scaleY = zoom
        }
    }

    fun applyAspectRatio(view: PlayerView, ratio: Float) {
        if (ratio <= 0f) return
        findContentFrame(view)?.setAspectRatio(ratio)
    }

    val fitLabel = stringResource(R.string.player_aspect_ratio_fit)
    val zoomLabel = stringResource(R.string.player_aspect_ratio_zoom)
    val fillLabel = stringResource(R.string.player_aspect_ratio_fill)
    fun cycleResizeMode() {
        // No longer blocked while sharpen is on - the ratio the modes operate on comes from the
        // track Format now, not from the effects pipeline's never-fired onVideoSizeChanged.
        videoZoom = 1f
        playerViewRef?.let { applyZoom(it, 1f) }
        resizeMode = when (resizeMode) {
            AspectRatioFrameLayout.RESIZE_MODE_FIT -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_FILL
            else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
        resizeModeLabel = when (resizeMode) {
            AspectRatioFrameLayout.RESIZE_MODE_FIT -> fitLabel
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> zoomLabel
            else -> fillLabel
        }
    }
    LaunchedEffect(resizeModeLabel) {
        if (resizeModeLabel != null) {
            delay(800)
            resizeModeLabel = null
        }
    }
    val pictureModeLabels = listOf(
        stringResource(R.string.player_sharpen_off_label),
        stringResource(R.string.player_sharpen_on_label),
        stringResource(R.string.player_picture_mode_enhance),
        stringResource(R.string.player_picture_mode_cartoon)
    )
    LaunchedEffect(sharpenToggleLabel) {
        if (sharpenToggleLabel != null) {
            delay(800)
            sharpenToggleLabel = null
        }
    }

    // AspectRatioFrameLayout's own measure pass usually re-scales the video surface on rotation,
    // but when playback is paused (no new decoder frames arriving) that relayout can be missed -
    // a bare requestLayout() alone wasn't enough (confirmed on-device: repeated rotation could
    // leave the video rendered as a small rectangle, or briefly black). AspectRatioFrameLayout's
    // own aspect ratio field is only ever set from a Player.Listener's onVideoSizeChanged
    // callback, not from a plain View relayout - requestLayout() re-measures with whatever
    // aspect ratio it already has, which can be stale/wrong after several rotations in a row.
    // Detaching and reattaching the player forces PlayerView to re-bind its video output to the
    // surface from scratch, which re-fires that video-size callback and rebuilds the correct
    // aspect ratio and surface size together instead of trusting stale state.
    val configuration = LocalConfiguration.current
    LaunchedEffect(configuration.orientation) {
        playerViewRef?.let { view ->
            val boundPlayer = view.player
            view.player = null
            view.player = boundPlayer
            // The re-bind above clears the content frame's aspect ratio; with sharpen on nothing
            // ever restores it (no onVideoSizeChanged), so put it back explicitly.
            applyAspectRatio(view, uiState.videoAspectRatio)
            applyZoom(view, videoZoom)
        }
        playerViewRef?.requestLayout()
    }

    // Any interaction with the controls themselves (dragging the seek bar, tapping subtitle/
    // audio/speed icons, ...) needs to restart this countdown - previously it only keyed on
    // controlsVisible/isPlaying, neither of which change for most control interactions, so the
    // controls could fade out mid-interaction (e.g. while still dragging the seek bar).
    // interactionTick is bumped from each control's own callback below (see bumpInteraction) -
    // a full-screen non-consuming pointerInput sibling was tried first and dropped, since it sat
    // in front of GestureLayer in the same Box and silently broke its brightness/volume/seek
    // swipe gestures even though it never called .consume() itself.
    var interactionTick by remember { mutableIntStateOf(0) }
    fun bumpInteraction() { interactionTick++ }
    // True while one of the top bar's dropdowns (sleep timer, decoder) is open - see TopGradientBar's
    // onMenuOpenChange. The countdown can't just be bumped once on open: a user reading the options
    // for longer than the delay would still lose the menu.
    var topBarMenuOpen by remember { mutableStateOf(false) }
    LaunchedEffect(controlsVisible, uiState.isPlaying, interactionTick, topBarMenuOpen) {
        if (controlsVisible && uiState.isPlaying && !topBarMenuOpen) {
            delay(3500)
            controlsVisible = false
        }
    }

    // The unlock icon itself used to have no auto-hide at all - once locked, it sat on screen
    // permanently for as long as playback stayed locked (confirmed on-device: "замочек не
    // пропадает"), unlike every other piece of player chrome, which fades after a few seconds of
    // no interaction. Mirrors the controlsVisible countdown above - fades out the same way, and a
    // tap anywhere on the locked screen (LockedOverlay's own tap-catcher below) brings it back.
    var lockIconVisible by remember { mutableStateOf(true) }
    LaunchedEffect(isLocked, lockIconVisible) {
        if (isLocked && lockIconVisible) {
            delay(3500)
            lockIconVisible = false
        }
    }

    // Gated on readyForInternalPlayback (not unconditional on entering this screen) - otherwise
    // PlayerMode.EXTERNAL's brief async hand-off window flagged isPlayerActive = true too, and
    // backgrounding the app to launch the external app's Intent made onUserLeaveHint think a real
    // internal playback session was in progress and enter PiP for a player showing nothing.
    LaunchedEffect(uiState.readyForInternalPlayback) {
        if (uiState.readyForInternalPlayback) {
            PipController.isPlayerActive = true
            // See PipController.onPipClosed's own KDoc - some OEM skins don't finish() the activity
            // when the PiP window's close button is tapped, so this is the fallback that actually
            // stops playback in that case instead of leaving audio running with nothing visible.
            PipController.onPipClosed = { viewModel.player.pause() }
            // See PipController.onBackgroundedWithoutPip's own KDoc - the same "never leave audio
            // running with nothing visible" principle, for the case where PiP never actually
            // started in the first place.
            PipController.onBackgroundedWithoutPip = { viewModel.player.pause() }
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            PipController.isPlayerActive = false
            PipController.onPipClosed = null
            PipController.onBackgroundedWithoutPip = null
        }
    }
    LaunchedEffect(uiState.videoAspectRatio) {
        val ratio = uiState.videoAspectRatio
        if (ratio > 0f) {
            // PictureInPictureParams requires the ratio to stay within [1/2.39, 2.39].
            val clamped = ratio.coerceIn(1f / 2.39f, 2.39f)
            PipController.aspectRatio = Rational((clamped * 1000).toInt(), 1000)
        }
    }
    val isInPip = PipController.isInPipMode

    // Пульт Android TV. Устройство без тачскрина не может «тапнуть по экрану», а запасной путь
    // через фокусируемый корневой узел на реальном TV Box не срабатывал - нажатия до плеера не
    // доходили, панель управления не появлялась вовсе (проверено на Xiaomi MiTV-AFKR0). Перехват
    // на уровне активности от фокуса не зависит: первое нажатие любой навигационной кнопки
    // показывает панель и дальше не идёт, следующие обрабатываются обычным образом.
    DisposableEffect(isLocked, isInPip, castState.isCasting) {
        PlayerKeyEvents.handler = handler@{ event ->
            if (event.action != android.view.KeyEvent.ACTION_DOWN) return@handler false
            // Во время трансляции качелька громкости должна двигать телевизор, а не динамик
            // телефона: локальное воспроизведение в этот момент стоит на паузе и всё равно молчит.
            if (castState.isCasting) {
                when (event.keyCode) {
                    android.view.KeyEvent.KEYCODE_VOLUME_UP -> if (viewModel.cast.castAdjustVolume(1)) return@handler true
                    android.view.KeyEvent.KEYCODE_VOLUME_DOWN -> if (viewModel.cast.castAdjustVolume(-1)) return@handler true
                }
            }
            if (isInPip || isLocked) return@handler false
            val isNavKey = when (event.keyCode) {
                android.view.KeyEvent.KEYCODE_DPAD_CENTER,
                android.view.KeyEvent.KEYCODE_ENTER,
                android.view.KeyEvent.KEYCODE_NUMPAD_ENTER,
                android.view.KeyEvent.KEYCODE_DPAD_UP,
                android.view.KeyEvent.KEYCODE_DPAD_DOWN,
                android.view.KeyEvent.KEYCODE_DPAD_LEFT,
                android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> true
                else -> false
            }
            if (!isNavKey) return@handler false
            if (!controlsVisible) {
                // Первое нажатие только показывает панель - иначе та же кнопка сразу же
                // перескакивала бы фокус внутри неё, не дав увидеть, где он оказался.
                controlsVisible = true
                bumpInteraction()
                true
            } else {
                bumpInteraction()
                false
            }
        }
        onDispose { PlayerKeyEvents.handler = null }
    }

    // Offered once per playback: this device's only video/mp4v-es decoder mangles ASP streams
    // (see PlayerUiState.videoCodecPoorlySupported), so the picture is watchable but visibly
    // broken up - better to say so and offer the app that can actually decode it.
    var showPoorCodecPrompt by remember { mutableStateOf(false) }
    var poorCodecPromptShown by remember { mutableStateOf(false) }
    LaunchedEffect(uiState.videoCodecPoorlySupported) {
        if (uiState.videoCodecPoorlySupported && !poorCodecPromptShown) {
            poorCodecPromptShown = true
            showPoorCodecPrompt = true
        }
    }
    if (showPoorCodecPrompt && !isInPip) {
        AlertDialog(
            onDismissRequest = { showPoorCodecPrompt = false },
            title = { Text(stringResource(R.string.player_codec_unsupported_title)) },
            text = { Text(stringResource(R.string.player_codec_unsupported_message)) },
            confirmButton = {
                val externalSource = remember { MutableInteractionSource() }
                TextButton(
                    onClick = {
                        showPoorCodecPrompt = false
                        viewModel.choosePlayerMode(external = true)
                    },
                    interactionSource = externalSource,
                    modifier = Modifier.focusHighlight(externalSource)
                ) { Text(stringResource(R.string.player_codec_unsupported_open_external)) }
            },
            dismissButton = {
                val staySource = remember { MutableInteractionSource() }
                TextButton(
                    onClick = { showPoorCodecPrompt = false },
                    interactionSource = staySource,
                    modifier = Modifier.focusHighlight(staySource)
                ) { Text(stringResource(R.string.player_codec_unsupported_stay)) }
            }
        )
    }


    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            // Any D-pad activity while the controls are visible counts as "still interacting",
            // same as bumpInteraction() below for actual clicks - previously the 3.5s auto-hide
            // countdown only reset on a real onClick, so simply moving focus around with the
            // remote (deciding what to press, without pressing OK yet) did nothing to it, and the
            // controls could vanish mid-navigation (confirmed on-device: "когда переключаюсь
            // пультом в меню, то интерфейс плеера пропадает"). onPreviewKeyEvent (not onKeyEvent)
            // so this observes every key on the way down without consuming it - normal focus-move/
            // click handling still happens exactly as before.
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && controlsVisible) bumpInteraction()
                false
            }
            .focusRequester(rootFocusRequester)
            // Only a focus candidate while the controls are hidden - while they're visible, this
            // full-screen node would otherwise sit in the same directional-focus-search pool as
            // every real button inside it (it spatially overlaps all of them), which broke normal
            // D-pad navigation between buttons entirely (confirmed on-device). With nothing else
            // focusable while hidden, it's still the fallback DPAD_CENTER/Enter target that brings
            // the controls back (see the onKeyEvent below and the controlsVisible-keyed
            // LaunchedEffect above).
            .focusable(enabled = !controlsVisible)
            .onKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown &&
                    (event.key == Key.DirectionCenter || event.key == Key.Enter || event.key == Key.NumPadEnter)
                ) {
                    controlsVisible = !controlsVisible
                    true
                } else {
                    false
                }
            }
    ) {
        // Gated on readyForInternalPlayback rather than always rendered: for PlayerMode.EXTERNAL,
        // this whole subtree (video surface, spinner, PiP eligibility below) used to exist for the
        // brief async window before load() hands off to the external app, visibly flashing as if
        // internal playback had started - see PlayerUiState.readyForInternalPlayback's own KDoc.
        if (uiState.readyForInternalPlayback) {
        // A new generation means FFmpeg drew into the current Surface, which nothing else can use
        // afterwards (see PlayerViewModel.videoSurfaceGeneration) - key() throws this PlayerView and
        // its SurfaceView away and builds a new one.
        key(videoSurfaceGeneration) {
        AndroidView(
            factory = { ctx -> PlayerView(ctx).apply { useController = false }.also { playerViewRef = it } },
            // Unhooks the discarded view from the player. ExoPlayer only clears a SurfaceView that is
            // still its current output, so this can't detach the replacement view.
            onRelease = { view -> view.player = null },
            update = { view ->
                view.player = currentPlayer
                view.resizeMode = resizeMode
                applyAspectRatio(view, uiState.videoAspectRatio)
                applyZoom(view, videoZoom)
                // backgroundAlpha is the per-glyph "подложка" directly behind the text - windowColor
                // (the larger padded box around the whole cue) is left fully transparent since that's
                // not what "opacity" here refers to. edgeType/edgeColor stay Media3's own defaults.
                //
                // This block runs on every recomposition, i.e. twice a second from the position
                // ticker, and each setStyle/setFractionalTextSize makes SubtitleView rebuild and
                // redraw its cues - so the style is only pushed when the settings changed or the
                // view is a new one (a fresh PlayerView starts with Media3's defaults).
                val subtitleStyleKey = Triple(
                    uiState.subtitleTextColor,
                    uiState.subtitleBackgroundOpacity,
                    uiState.subtitleTextSizePercent
                )
                if (appliedSubtitleStyle[0] !== view || appliedSubtitleStyle[1] != subtitleStyleKey) {
                    appliedSubtitleStyle[0] = view
                    appliedSubtitleStyle[1] = subtitleStyleKey
                    val backgroundAlpha = (uiState.subtitleBackgroundOpacity * 255 / 100).coerceIn(0, 255)
                    val backgroundColor = (backgroundAlpha shl 24) or 0x000000
                    view.subtitleView?.setStyle(
                        CaptionStyleCompat(
                            uiState.subtitleTextColor,
                            backgroundColor,
                            Color.Transparent.toArgb(),
                            CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                            Color.Black.toArgb(),
                            null
                        )
                    )
                    view.subtitleView?.setFractionalTextSize(
                        SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * (uiState.subtitleTextSizePercent / 100f)
                    )
                }
            },
            modifier = Modifier.fillMaxSize()
        )
        }

        if (!isInPip) {
            GestureLayer(
                enabled = !isLocked,
                seekDurationMs = uiState.seekDurationMs,
                currentPositionMs = uiState.currentPositionMs,
                doubleTapSeekEnabled = uiState.doubleTapSeekEnabled,
                swipeSeekEnabled = uiState.swipeSeekEnabled,
                holdToSeekEnabled = uiState.holdToSeekEnabled,
                onSingleTap = { controlsVisible = !controlsVisible },
                onDoubleTapSeek = viewModel::seekBy,
                durationMs = uiState.durationMs,
                onScrubTo = viewModel::scrubTo,
                onScrubEnd = viewModel::scrubEnd,
                onScrubCancel = viewModel::scrubCancel,
                // The play/pause button is at the true screen centre now (see below), which is
                // where GestureLayer puts this toast by itself - nothing to line up.
                centerToastOffsetPx = 0,
                onPinchZoom = { change ->
                    val updated = (videoZoom * change).coerceIn(1f, 2.5f)
                    if (updated != videoZoom) {
                        videoZoom = updated
                        playerViewRef?.let { applyZoom(it, updated) }
                    }
                    // Same transient label the resize-mode cycle uses, so the two read as one
                    // family; shown even when clamped so hitting the 1x/2.5x limit is visible.
                    pinchZoomLabel = "${(updated * 100).roundToInt()}%"
                    pinchZoomLabelJob?.cancel()
                    pinchZoomLabelJob = pinchZoomScope.launch {
                        delay(700)
                        pinchZoomLabel = null
                    }
                },
                onCenterToastVisibleChange = { centerSeekToastVisible = it },
                modifier = Modifier.fillMaxSize()
            )
        }

        // The comparison divider itself is drawn by the shader inside the video frame; this is only
        // a 48dp strip over it to grab. Positions go through the content frame's own bounds and
        // scale, since the divider is in video coordinates and the frame may be letterboxed or zoomed.
        if (!isInPip && !isLocked && uiState.oldVideoEnhanceCompare) {
            var split by remember { mutableFloatStateOf(viewModel.oldVideoEnhanceSplit) }
            val gripHalfPx = with(LocalDensity.current) { 24.dp.toPx() }
            fun videoSpan(): Pair<Float, Float>? {
                val frame = playerViewRef?.let { findContentFrame(it) } ?: return null
                val shown = frame.width * frame.scaleX
                if (shown <= 0f) return null
                return (frame.left + (frame.width - shown) / 2f) to shown
            }
            Box(
                modifier = Modifier
                    .offset {
                        videoZoom // re-place the grip when the picture is pinched
                        val span = videoSpan()
                        val x = if (span == null) 0f else span.first + split * span.second
                        IntOffset((x - gripHalfPx).roundToInt(), 0)
                    }
                    .width(48.dp)
                    .fillMaxHeight()
                    .pointerInput(Unit) {
                        detectDragGestures { change, drag ->
                            change.consume()
                            val span = videoSpan() ?: return@detectDragGestures
                            split = (split + drag.x / span.second).coerceIn(0.03f, 0.97f)
                            viewModel.oldVideoEnhanceSplit = split
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .background(Color.White.copy(alpha = 0.9f), CircleShape)
                )
            }
        }

        if (!isInPip) {
            resizeModeLabel?.let { label ->
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    LabelToast(label, modifier = Modifier.align(Alignment.Center))
                }
            }
            sharpenToggleLabel?.let { label ->
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    LabelToast(label, modifier = Modifier.align(Alignment.Center))
                }
            }
            pinchZoomLabel?.let { label ->
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    LabelToast(label, modifier = Modifier.align(Alignment.Center))
                }
            }
        }

        // Centered on the CenterTransportControls play/pause button below when controls are
        // visible, since that Box's center (excluding the top/bottom bars' height) isn't the
        // same point as the screen's true center - the gap between the two is small in portrait
        // but very noticeable in landscape, where the bars eat a much bigger share of the
        // available height. Only falls back to true screen center when there's no play button
        // shown to line up with.
        if (uiState.isLoading && uiState.error == null && (isInPip || !controlsVisible || isLocked) && !centerSeekToastVisible) {
            BufferingIndicator(
                bufferedPositionMs = uiState.bufferedPositionMs,
                currentPositionMs = uiState.currentPositionMs,
                color = Color.White,
                modifier = Modifier.align(Alignment.Center)
            )
        }

        if (!isInPip) {
            AnimatedVisibility(
                visible = uiState.showSkipIntro,
                enter = fadeIn(tween(com.illusion.app.ui.common.economicalDurationMs(300))) + slideInVertically(tween(com.illusion.app.ui.common.economicalDurationMs(300)), initialOffsetY = { it / 2 }),
                exit = fadeOut(tween(com.illusion.app.ui.common.economicalDurationMs(300))) + slideOutVertically(tween(com.illusion.app.ui.common.economicalDurationMs(300)), targetOffsetY = { it / 2 }),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset { IntOffset(0, -bannerLiftPx) }
                    .padding(24.dp)
            ) {
                SkipIntroBanner(onSkip = viewModel::skipIntro)
            }

            AnimatedVisibility(
                visible = uiState.showSkipToPostCredits,
                enter = fadeIn(tween(com.illusion.app.ui.common.economicalDurationMs(300))) + slideInVertically(tween(com.illusion.app.ui.common.economicalDurationMs(300)), initialOffsetY = { it / 2 }),
                exit = fadeOut(tween(com.illusion.app.ui.common.economicalDurationMs(300))) + slideOutVertically(tween(com.illusion.app.ui.common.economicalDurationMs(300)), targetOffsetY = { it / 2 }),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset { IntOffset(0, -bannerLiftPx) }
                    .padding(24.dp)
            ) {
                SkipToPostCreditsBanner(onSkip = viewModel::skipToPostCredits)
            }

            AnimatedVisibility(
                visible = uiState.showSkipCredits,
                enter = fadeIn(tween(com.illusion.app.ui.common.economicalDurationMs(300))) + slideInVertically(tween(com.illusion.app.ui.common.economicalDurationMs(300)), initialOffsetY = { it / 2 }),
                exit = fadeOut(tween(com.illusion.app.ui.common.economicalDurationMs(300))) + slideOutVertically(tween(com.illusion.app.ui.common.economicalDurationMs(300)), targetOffsetY = { it / 2 }),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset { IntOffset(0, -bannerLiftPx) }
                    .padding(24.dp)
            ) {
                SkipCreditsBanner(onSkip = viewModel::playNext)
            }

            if (isLocked) {
                LockedOverlay(
                    iconVisible = lockIconVisible,
                    onTap = { lockIconVisible = true },
                    onUnlock = { isLocked = false; controlsVisible = true }
                )
            }
            AnimatedVisibility(
                visible = controlsVisible && !isLocked && !showSpeedDialog,
                enter = fadeIn(tween(com.illusion.app.ui.common.economicalDurationMs(300))),
                exit = fadeOut(tween(com.illusion.app.ui.common.economicalDurationMs(300)))
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                ) {
                    Box {
                    TopGradientBar(
                        title = uiState.title,
                        episodeLabel = uiState.episodeLabel,
                        onBack = onBack,
                        onOpenSubtitles = { bumpInteraction(); showSubtitleDialog = true },
                        audioTrackCount = uiState.audioTracks.size,
                        onOpenAudioTracks = { bumpInteraction(); showAudioDialog = true },
                        onCycleAspectRatio = { bumpInteraction(); cycleResizeMode() },
                        onOpenSettings = { bumpInteraction(); showSpeedDialog = true },
                        onOpenCast = { bumpInteraction(); castPermissionGate { viewModel.cast.openCastPicker() } },
                        isCasting = castState.isCasting,
                        decoderMode = uiState.decoderMode,
                        onDecoderModeChange = { mode -> bumpInteraction(); viewModel.setDecoderMode(mode) },
                        // Read during composition on purpose: uiState (collected above) changes
                        // whenever either switch does, which is what re-reads these.
                        pictureMode = viewModel.pictureMode(),
                        upscalerAvailable = viewModel.upscalerAvailable(),
                        onPictureModeChange = { mode ->
                            bumpInteraction()
                            viewModel.setPictureMode(mode)
                            sharpenToggleLabel = pictureModeLabels[mode]
                        },
                        sleepTimerRemainingMs = uiState.sleepTimerRemainingMs,
                        onSetSleepTimer = { duration -> bumpInteraction(); viewModel.setSleepTimer(duration) },
                        onCancelSleepTimer = { bumpInteraction(); viewModel.cancelSleepTimer() },
                        onMenuOpenChange = { open ->
                            topBarMenuOpen = open
                            // Closing a menu counts as an interaction: restart the countdown from
                            // here instead of hiding the controls the instant the menu goes away.
                            if (!open) bumpInteraction()
                        }
                    )
                    }
                    Spacer(Modifier.weight(1f))
                    Box(modifier = Modifier.onSizeChanged { bottomBarHeightPx = maxOf(bottomBarHeightPx, it.height) }) {
                    BottomGradientBar(
                        currentPositionMs = uiState.currentPositionMs,
                        durationMs = uiState.durationMs,
                        bufferedPositionMs = uiState.bufferedPositionMs,
                        thumbnailFrames = uiState.thumbnailFrames,
                        // While the credits banner is up it IS the "next episode" button - two
                        // of them with the same label on one screen read as a glitch.
                        hasNextEpisode = uiState.hasNextEpisode && !uiState.showSkipCredits,
                        isLocked = isLocked,
                        onSeekTo = { position -> bumpInteraction(); viewModel.seekTo(position); viewModel.previewScrubEnd() },
                        onSeekDragging = { bumpInteraction() },
                        onSeekDragPositionChange = { seekDragPositionMs = it; it?.let(viewModel::previewScrubTo) },
                        onNextEpisode = { bumpInteraction(); viewModel.playNext() },
                        onToggleLock = { bumpInteraction(); isLocked = true; lockIconVisible = true; controlsVisible = false }
                    )
                    }
                }
                // Play/pause sits at the centre of the SCREEN, not between the two bars: the
                // bottom bar is the taller one (seek row, sometimes a "next episode" row), so
                // nested in the Column it sat visibly above the middle (user report) and jumped
                // whenever that bar changed height.
                Box(modifier = Modifier.align(Alignment.Center), contentAlignment = Alignment.Center) {
                    // All three used to render unconditionally, stacked on the exact same
                    // center point - a bare spinner was thin enough that the overlap with the
                    // play button underneath wasn't obviously broken, but adding buffering%
                    // text right below it made the collision plainly visible on-device (play
                    // triangle and "39%" mashed together). Mutually exclusive now - only one
                    // thing ever occupies this center spot at a time. GestureLayer's own
                    // drag-seek toast ("1:15:34  +0:13") shares this exact same center point too
                    // (see centerToastOffsetPx) but lives in a completely separate composable.
                    // centerSeekToastVisible below closes that same gap for BOTH the spinner
                    // (swiping again before a prior committed seek's buffering finished showed
                    // the spinner's bare arc/"Буферизация" bleeding through the toast's own
                    // background) AND the play/pause button itself (reported separately, with a
                    // screenshot of the play triangle showing straight through the toast's own
                    // time text - suppressing only the spinner branch left this button branch,
                    // the `else` case below, still rendering unconditionally underneath it).
                    if (centerSeekToastVisible) {
                        // Nothing - the toast itself is the only thing that should show here
                        // for as long as it's up.
                    } else if (uiState.isLoading && uiState.error == null && !isLocked) {
                        BufferingIndicator(
                            bufferedPositionMs = uiState.bufferedPositionMs,
                            currentPositionMs = uiState.currentPositionMs,
                            color = Color.White
                        )
                    } else {
                        CenterTransportControls(
                            isPlaying = uiState.isPlaying,
                            onTogglePlayPause = { bumpInteraction(); viewModel.togglePlayPause() },
                            modifier = Modifier.focusRequester(controlsFocusRequester)
                        )
                    }
                }
                // Positioned off bottomBarHeightPx (already measured above, independently of
                // BottomGradientBar's own internals) in a Box that ISN'T nested inside that bar's
                // own layout at all - whatever this preview measures as can never feed back into
                // bottomBarHeightPx, unlike the two previous attempts at keeping this self-contained
                // inside BottomGradientBar (see its own KDoc on onSeekDragPositionChange).
                seekDragPositionMs?.let { previewPositionMs ->
                    // Every way this preview leaves the screen starts the preview player's release
                    // countdown, not only the slider's onValueChangeFinished (-> onSeekTo above):
                    // that callback never comes when the controls auto-hide or PiP starts with the
                    // finger resting on the bar - the Slider is simply gone - and the second
                    // player then kept its decoder until the screen closed. The position is
                    // cleared too, or the stale preview flashed when the controls came back.
                    DisposableEffect(Unit) {
                        onDispose {
                            seekDragPositionMs = null
                            viewModel.previewScrubEnd()
                        }
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .windowInsetsPadding(WindowInsets.safeDrawing)
                            // Real padding, not offset {}: the lambda offset moves content through
                            // a graphics layer, and a SurfaceView's surface is positioned by the
                            // window from the View's own layout position - it ignores the layer,
                            // so the live preview was drawn away from where Compose put it.
                            // Just above the seek row itself, not above the whole bottom bar: with
                            // the "next episode" row the bar is tall enough that the preview ended
                            // up in the middle of a landscape screen (seen in a device screenshot).
                            // It covers that row while the finger is down, which is fine.
                            .padding(bottom = 60.dp)
                            .padding(horizontal = 56.dp)
                            .fillMaxWidth(),
                        // Rides along with the thumb, like MX Player's: bottom-centre of a
                        // landscape screen is the middle of the picture, which is how the user
                        // described it ("превью в центре экрана, а не над полосой").
                        contentAlignment = androidx.compose.ui.BiasAlignment(
                            horizontalBias = if (uiState.durationMs > 0) {
                                (previewPositionMs.toFloat() / uiState.durationMs).coerceIn(0f, 1f) * 2f - 1f
                            } else 0f,
                            verticalBias = 1f
                        )
                    ) {
                        // The sprite is one decoded sheet (see ThumbnailFrames) - this picks the
                        // cell for the position, null when the sheet on disk is smaller than its
                        // own description says.
                        val thumbnails = uiState.thumbnailFrames
                        val frameOffset = thumbnails?.let { tf ->
                            val index = (previewPositionMs / tf.intervalMs.coerceAtLeast(1))
                                .toInt()
                                .coerceIn(0, tf.frameCount - 1)
                            val x = (index % tf.columns) * tf.frameWidth
                            val y = (index / tf.columns) * tf.frameHeight
                            IntOffset(x, y).takeIf {
                                x + tf.frameWidth <= tf.sheet.width && y + tf.frameHeight <= tf.sheet.height
                            }
                        }
                        val previewPlayer by viewModel.previewPlayer.collectAsState()
                        val livePreview = previewPlayer
                        if (livePreview != null) {
                            // Real frame from the second player (see PlayerViewModel.previewScrubTo).
                            // A SurfaceView, not a TextureView: HDR stays correct. Media-overlay
                            // z-order puts it above the main video surface.
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                val previewHeight = 100.dp
                                val previewWidth = (previewHeight * uiState.videoAspectRatio).coerceIn(80.dp, 240.dp)
                                Box(Modifier.border(1.dp, Color.White).padding(1.dp).background(Color.Black)) {
                                    androidx.compose.runtime.key(livePreview) {
                                        AndroidView(
                                            factory = { ctx ->
                                                android.view.SurfaceView(ctx).apply {
                                                    setZOrderMediaOverlay(true)
                                                    livePreview.setVideoSurfaceView(this)
                                                }
                                            },
                                            onRelease = { livePreview.clearVideoSurfaceView(it) },
                                            modifier = Modifier.width(previewWidth).height(previewHeight)
                                        )
                                    }
                                }
                                Text(formatTime(previewPositionMs), color = Color.White)
                            }
                        } else if (thumbnails != null && frameOffset != null) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Canvas(
                                    modifier = Modifier
                                        .width(160.dp)
                                        .height(90.dp)
                                        .border(1.dp, Color.White)
                                ) {
                                    drawImage(
                                        image = thumbnails.sheet,
                                        srcOffset = frameOffset,
                                        srcSize = androidx.compose.ui.unit.IntSize(thumbnails.frameWidth, thumbnails.frameHeight),
                                        dstSize = androidx.compose.ui.unit.IntSize(size.width.roundToInt(), size.height.roundToInt())
                                    )
                                }
                                Text(formatTime(previewPositionMs), color = Color.White)
                            }
                        } else {
                            Text(formatTime(previewPositionMs), color = Color.White)
                        }
                    }
                }
                }
            }

            uiState.error?.let { message ->
                ErrorOverlay(message = message, onRetry = viewModel::retry)
            }
        }
        }

        if (uiState.awaitingPlayerModeChoice) {
            AlertDialog(
                onDismissRequest = onBack,
                title = { Text(stringResource(R.string.player_mode_ask_title)) },
                confirmButton = {
                    val externalSource = remember { MutableInteractionSource() }
                    TextButton(
                        onClick = { viewModel.choosePlayerMode(external = true) },
                        interactionSource = externalSource,
                        modifier = Modifier.focusHighlight(externalSource)
                    ) { Text(stringResource(R.string.player_mode_ask_external)) }
                },
                dismissButton = {
                    val internalSource = remember { MutableInteractionSource() }
                    TextButton(
                        onClick = { viewModel.choosePlayerMode(external = false) },
                        interactionSource = internalSource,
                        modifier = Modifier.focusHighlight(internalSource)
                    ) { Text(stringResource(R.string.player_mode_ask_internal)) }
                }
            )
        }

        if (castState.isPickerOpen && !isInPip) {
            CastDialog(
                state = castState,
                onDismiss = viewModel.cast::closeCastPicker,
                onRefresh = viewModel.cast::refreshCastDevices,
                onSelectDevice = viewModel.cast::castTo,
                onSelectGoogleDevice = viewModel.cast::castToGoogle,
                onTogglePlayPause = viewModel.cast::castTogglePlayPause,
                onSeekBy = viewModel.cast::castSeekBy,
                onVolumeChange = viewModel.cast::castSetVolume,
                onStopCast = { viewModel.cast.stopCast() }
            )
        }

        // Stays mounted at all times (not gated behind `if (showSpeedDialog)` like the other
        // dialogs below) so its slide-in/out animation actually has something to animate - see the
        // KDoc on PlayerSettingsPanel itself.
        //
        // The format summary (string building plus MediaCodecList lookups, on the main thread) used
        // to be computed here on every recomposition - twice a second for the whole film, for a
        // panel that is almost never open. Now only while it is; the last text is kept so the
        // slide-out animation doesn't show the line going blank.
        val settingsPanelOpen = showSpeedDialog && !isInPip
        val lastVideoFormatSummary = remember { arrayOf("") }
        if (settingsPanelOpen) lastVideoFormatSummary[0] = viewModel.currentVideoFormatSummary()
        PlayerSettingsPanel(
            visible = settingsPanelOpen,
            currentSpeed = uiState.playbackSpeed,
            videoFormatSummary = lastVideoFormatSummary[0],
            decoderMode = uiState.decoderMode,
            onDecoderModeChange = viewModel::setDecoderMode,
            sharpenEnabled = uiState.sharpenEnabled,
            onSharpenEnabledChange = viewModel::setSharpenEnabled,
            sharpenAmount = uiState.sharpenAmount,
            onSharpenAmountChange = viewModel::setSharpenAmount,
            onResetSharpenAmount = viewModel::resetSharpenAmount,
            oldVideoEnhanceEnabled = uiState.oldVideoEnhanceEnabled,
            onOldVideoEnhanceEnabledChange = viewModel::setOldVideoEnhanceEnabled,
            oldVideoEnhanceCartoon = oldVideoEnhanceCartoon,
            onOldVideoEnhanceCartoonChange = viewModel::setOldVideoEnhanceCartoon,
            oldVideoEnhanceCompare = uiState.oldVideoEnhanceCompare,
            onOldVideoEnhanceCompareChange = viewModel::setOldVideoEnhanceCompare,
            subtitleTextColor = uiState.subtitleTextColor,
            onSubtitleTextColorChange = viewModel::setSubtitleTextColor,
            subtitleBackgroundOpacity = uiState.subtitleBackgroundOpacity,
            onSubtitleBackgroundOpacityChange = viewModel::setSubtitleBackgroundOpacity,
            subtitleTextSizePercent = uiState.subtitleTextSizePercent,
            onSubtitleTextSizePercentChange = viewModel::setSubtitleTextSizePercent,
            onResetSubtitleStyle = viewModel::resetSubtitleStyle,
            seekDurationSeconds = (uiState.seekDurationMs / 1000L).toInt(),
            onSeekDurationSecondsChange = viewModel::setSeekDurationSeconds,
            doubleTapSeekEnabled = uiState.doubleTapSeekEnabled,
            onDoubleTapSeekEnabledChange = viewModel::setDoubleTapSeekEnabled,
            swipeSeekEnabled = uiState.swipeSeekEnabled,
            onSwipeSeekEnabledChange = viewModel::setSwipeSeekEnabled,
            holdToSeekEnabled = uiState.holdToSeekEnabled,
            onHoldToSeekEnabledChange = viewModel::setHoldToSeekEnabled,
            canMarkIntro = uiState.canMarkIntro,
            introMarkedEndMs = uiState.introMarkedEndMs,
            onMarkIntroEnd = { viewModel.markIntroEnd(); showSpeedDialog = false },
            onClearIntroMarkers = { viewModel.clearIntroMarkers(); showSpeedDialog = false },
            canMarkCredits = uiState.canMarkCredits,
            outroMarkedStartMs = uiState.outroMarkedStartMs,
            onMarkCreditsStart = { viewModel.markCreditsStart(); showSpeedDialog = false },
            onClearOutroMarker = { viewModel.clearOutroMarker(); showSpeedDialog = false },
            postCreditsScenes = uiState.postCreditsScenes,
            onMarkPostCreditsStart = { viewModel.markPostCreditsStart(); showSpeedDialog = false },
            onClearPostCreditsMarker = { viewModel.clearPostCreditsMarker(); showSpeedDialog = false },
            onSelect = { speed -> viewModel.setPlaybackSpeed(speed); showSpeedDialog = false },
            onDismiss = { showSpeedDialog = false }
        )
    }

    if (showAudioDialog && !isInPip) {
        TrackSelectionDialog(
            title = stringResource(R.string.player_audio_tracks_title),
            tracks = uiState.audioTracks,
            allowOff = false,
            onSelect = { option -> option?.let(viewModel::selectAudioTrack); showAudioDialog = false },
            onDismiss = { showAudioDialog = false }
        )
    }
    if (showSubtitleDialog && !isInPip) {
        TrackSelectionDialog(
            title = stringResource(R.string.player_subtitles_title),
            tracks = uiState.subtitleTracks,
            allowOff = true,
            onSelect = { option -> viewModel.selectSubtitleTrack(option); showSubtitleDialog = false },
            onDismiss = { showSubtitleDialog = false }
        )
    }
}

/** How far ahead of the current position ExoPlayer needs to have buffered before 100% reads as
 * "basically ready" - a display-only approximation (not read from [buildAdaptiveLoadControl]'s
 * actual per-connection profile, which ranges 2-8s for the after-rebuffer threshold depending on
 * estimated bandwidth) rather than the literal readiness threshold. Precision doesn't matter here,
 * only that it's measured from the current/seek position, not absolute file position. */
private const val BUFFERING_DISPLAY_TARGET_MS = 8_000L

/** Plain spinner used to just sit there indefinitely with zero feedback on how far along the
 * initial buffer actually was - indistinguishable from a genuine hang (reported on-device for a
 * large 4K file that turned out to be stuck, but nothing on screen could tell the user that vs.
 * "just slow"). Percent is buffered-ahead-of-current-position, not bufferedPositionMs/durationMs -
 * the latter is absolute position in the FILE, so right after a seek it just echoes back
 * wherever the user tapped on the seek bar (bufferedPosition briefly resets to ~= the seek
 * target) instead of showing real buffering progress from that point, which is exactly what was
 * reported on-device. */
@Composable
private fun BufferingIndicator(bufferedPositionMs: Long, currentPositionMs: Long, color: Color, modifier: Modifier = Modifier) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = modifier) {
        CircularProgressIndicator(color = color)
        Text(
            stringResource(R.string.player_buffering),
            color = color,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 12.dp)
        )
        val bufferedAheadMs = (bufferedPositionMs - currentPositionMs).coerceAtLeast(0)
        if (bufferedAheadMs > 0) {
            val percent = ((bufferedAheadMs.toFloat() / BUFFERING_DISPLAY_TARGET_MS) * 100).toInt().coerceIn(0, 100)
            Text("$percent%", color = color, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

@Composable
private fun LockedOverlay(iconVisible: Boolean, onTap: () -> Unit, onUnlock: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            // The screen is otherwise fully inert while locked (GestureLayer itself is disabled -
            // that's the whole point of locking), so this is the only way to bring a
            // faded-out unlock icon back once its own auto-hide timer clears it.
            .clickable(indication = null, interactionSource = remember { MutableInteractionSource() }) { onTap() }
    ) {
        AnimatedVisibility(
            visible = iconVisible,
            enter = fadeIn(tween(com.illusion.app.ui.common.economicalDurationMs(300))),
            exit = fadeOut(tween(com.illusion.app.ui.common.economicalDurationMs(300))),
            modifier = Modifier.align(Alignment.BottomEnd)
        ) {
            val unlockSource = remember { MutableInteractionSource() }
            IconButton(
                onClick = onUnlock,
                interactionSource = unlockSource,
                modifier = Modifier.padding(24.dp).focusHighlight(unlockSource, color = Color.White)
            ) {
                Icon(Icons.Default.Lock, contentDescription = stringResource(R.string.player_unlock), tint = Color.White)
            }
        }
    }
}

@Composable
private fun KeepImmersiveFullscreen() {
    val view = LocalView.current
    DisposableEffect(Unit) {
        val activity = view.context.findActivity()
        val window = activity?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            controller?.show(WindowInsetsCompat.Type.systemBars())
        }
    }
}

@Composable
private fun KeepScreenOn() {
    val view = LocalView.current
    DisposableEffect(Unit) {
        val activity = view.context.findActivity()
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
}

private fun Context.findActivity(): Activity? {
    var ctx = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}

@Composable
private fun GestureLayer(
    enabled: Boolean,
    seekDurationMs: Long,
    currentPositionMs: Long,
    doubleTapSeekEnabled: Boolean,
    swipeSeekEnabled: Boolean,
    holdToSeekEnabled: Boolean,
    onSingleTap: () -> Unit,
    onDoubleTapSeek: (Long) -> Unit,
    durationMs: Long,
    onScrubTo: (Long) -> Unit,
    onScrubEnd: (Long) -> Unit,
    // The layer went away with a swipe possibly still in progress - see the DisposableEffect below.
    onScrubCancel: () -> Unit = {},
    centerToastOffsetPx: Int = 0,
    // Lets PlayerScreen suppress its own buffering spinner while the drag-seek toast below is
    // showing at Center alignment - both render at the exact same on-screen point (see
    // centerToastOffsetPx's own KDoc) but are otherwise unaware of each other, so without this a
    // seek committed just before another swipe starts could show the spinner's bare arc and
    // "Буферизация" bleeding through the toast's own rounded background underneath it.
    onCenterToastVisibleChange: (Boolean) -> Unit = {},
    // Relative scale factor of a two-finger pinch, reported continuously while it happens.
    onPinchZoom: (Float) -> Unit = {},
    modifier: Modifier = Modifier
) {
    if (!enabled) {
        // Reset rather than leave stale - if this composable is ever disabled (e.g. the screen
        // gets locked) while a center toast happened to be showing, the early return below skips
        // the LaunchedEffect further down that would otherwise clear it, permanently stuck
        // suppressing the spinner from then on.
        onCenterToastVisibleChange(false)
        Box(modifier = modifier)
        return
    }

    // A swipe-seek puts the player into scrubbing mode (audio off) until onDragEnd/onDragCancel.
    // Neither is called when the gesture coroutine is simply cancelled - this layer leaving the
    // composition (PiP starting mid-swipe) or being disabled (the early return above; it disposes
    // everything below it) - and the film then went on without sound. Placed after that early
    // return on purpose, so both cases dispose it. A no-op when no swipe was in progress.
    val latestOnScrubCancel by rememberUpdatedState(onScrubCancel)
    DisposableEffect(Unit) {
        onDispose { latestOnScrubCancel() }
    }

    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    // The gesture's brightness belongs to the player: the window is one for the whole app, so
    // without this the library stayed as dim (or as bright) as the last film until the app closed.
    DisposableEffect(activity) {
        onDispose {
            activity?.window?.let { window ->
                val attrs = window.attributes
                attrs.screenBrightness = android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                window.attributes = attrs
            }
        }
    }
    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }
    val scope = rememberCoroutineScope()
    // The pointerInput block below is keyed on (activity, swipeSeekEnabled), not on every
    // recomposition, so a plain closure over the currentPositionMs parameter would freeze it at
    // whatever value it had when that gesture coroutine last (re)started - effectively once per
    // player session. The actual seek this commits is a relative delta against the live player
    // position (onSeekByCommit), so it still lands correctly - but the absolute target time shown
    // in the drag toast drifted further from reality the longer playback ran before the swipe.
    // rememberUpdatedState keeps the read inside the gesture block always current.
    val latestPositionMs by rememberUpdatedState(currentPositionMs)
    val latestDurationMs by rememberUpdatedState(durationMs)
    var dragStartPositionMs by remember { mutableLongStateOf(0L) }
    // Clamped to the file: the hint used to show a target past the end ("22:57" on a 22:32 episode).
    fun seekTarget(deltaMs: Long): Long =
        (dragStartPositionMs + deltaMs).coerceIn(0, latestDurationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)

    var showVolume by remember { mutableStateOf(false) }
    var showBrightness by remember { mutableStateOf(false) }
    var volumeFraction by remember {
        mutableFloatStateOf(
            audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() /
                audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        )
    }
    var brightnessFraction by remember { mutableFloatStateOf(0.5f) }
    var volumeHideJob: Job? by remember { mutableStateOf<Job?>(null) }
    var brightnessHideJob: Job? by remember { mutableStateOf<Job?>(null) }

    fun pulseVolume() {
        showVolume = true
        volumeHideJob?.cancel()
        volumeHideJob = scope.launch {
            delay(800)
            showVolume = false
        }
    }

    fun pulseBrightness() {
        showBrightness = true
        brightnessHideJob?.cancel()
        brightnessHideJob = scope.launch {
            delay(800)
            showBrightness = false
        }
    }

    var seekToastText by remember { mutableStateOf<String?>(null) }
    var seekToastAlignment by remember { mutableStateOf(Alignment.Center) }
    var seekToastHideJob: Job? by remember { mutableStateOf<Job?>(null) }
    LaunchedEffect(seekToastText, seekToastAlignment) {
        onCenterToastVisibleChange(seekToastText != null && seekToastAlignment == Alignment.Center)
    }

    // Landscape on some devices has a real display-cutout (front camera) on one side - the same
    // mirror-both-sides approach DetailsScreen already uses for its own safe-area padding, so the
    // brightness/volume pills stay visually centered regardless of which physical edge the cutout
    // is actually on. Zero in portrait.
    val cutoutInsets = WindowInsets.displayCutout
    val gestureIndicatorDensity = androidx.compose.ui.platform.LocalDensity.current
    val gestureIndicatorLayoutDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
    val cutoutHorizontalDp = with(gestureIndicatorDensity) {
        maxOf(
            cutoutInsets.getLeft(gestureIndicatorDensity, gestureIndicatorLayoutDirection),
            cutoutInsets.getRight(gestureIndicatorDensity, gestureIndicatorLayoutDirection)
        ).toDp()
    }
    // 24dp was flush enough against the raw screen edge to feel cramped there, doubly so once a
    // cutout is added on top - 40dp base gives the pill some breathing room even with no cutout.
    val gestureIndicatorEdgePadding = 40.dp + cutoutHorizontalDp

    fun showSeekToast(text: String, alignment: Alignment, autoHideMs: Long?) {
        seekToastText = text
        seekToastAlignment = alignment
        seekToastHideJob?.cancel()
        seekToastHideJob = if (autoHideMs != null) {
            scope.launch {
                delay(autoHideMs)
                seekToastText = null
            }
        } else {
            null
        }
    }

    Box(modifier = modifier) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            // Excludes a strip at each edge from every gesture below (tap/double-tap/hold/drag) -
            // same idea as Details' fanart hit-region fix: a swipe that starts right at the physical
            // bezel is easy to land by accident (and competes with the OS's own edge-swipe-back
            // gesture there), so nothing in this player should react to a touch that starts that
            // close to the edge.
            // Vertical too, not just horizontal - a swipe down from the very top edge is meant to
            // open the system notification shade, but without this the vertical brightness/volume
            // drag detector (active in the left/right EDGE_ZONE_FRACTION thirds) claimed it first
            // since the shade's own gesture-recognition strip is thin and this Box sat right under it.
            .padding(horizontal = EDGE_DEAD_ZONE, vertical = EDGE_DEAD_ZONE)
            // Pinch-to-zoom. Deliberately NOT detectTransformGestures: that also fires (and
            // consumes) for single-finger pans, which would eat the brightness/volume/seek drags
            // below it. This only ever touches events that actually have two fingers down, and
            // consumes nothing otherwise, so every existing one-finger gesture is untouched.
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        if (event.changes.count { it.pressed } >= 2) {
                            val zoomChange = event.calculateZoom()
                            if (zoomChange != 1f && zoomChange > 0f) {
                                onPinchZoom(zoomChange)
                                event.changes.forEach { it.consume() }
                            }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            .pointerInput(Unit, doubleTapSeekEnabled, holdToSeekEnabled) {
                detectTapGestures(
                    onPress = { offset ->
                        if (!holdToSeekEnabled) return@detectTapGestures
                        val forward = offset.x >= size.width / 2f
                        var holdTickJob: Job? = null
                        val armJob = scope.launch {
                            delay(HOLD_SEEK_ARM_DELAY_MS)
                            holdTickJob = scope.launch {
                                while (isActive) {
                                    onDoubleTapSeek(if (forward) seekDurationMs else -seekDurationMs)
                                    val seconds = seekDurationMs / 1000
                                    showSeekToast(
                                        text = "${if (forward) "+" else "-"}$seconds сек",
                                        alignment = if (forward) Alignment.CenterEnd else Alignment.CenterStart,
                                        autoHideMs = HOLD_SEEK_INTERVAL_MS + 150
                                    )
                                    delay(HOLD_SEEK_INTERVAL_MS)
                                }
                            }
                        }
                        tryAwaitRelease()
                        armJob.cancel()
                        holdTickJob?.cancel()
                    },
                    // No-op, not omitted - passing this makes detectTapGestures treat a long hold as
                    // consumed once past the long-press timeout, instead of still firing onTap the
                    // moment the finger eventually lifts (which would toggle the controls visibility
                    // right as a hold-seek gesture ends).
                    onLongPress = {},
                    onTap = { onSingleTap() },
                    onDoubleTap = { offset ->
                        if (!doubleTapSeekEnabled) return@detectTapGestures
                        val forward = offset.x >= size.width / 2f
                        onDoubleTapSeek(if (forward) seekDurationMs else -seekDurationMs)
                        val seconds = seekDurationMs / 1000
                        showSeekToast(
                            text = "${if (forward) "+" else "-"}$seconds сек",
                            alignment = if (forward) Alignment.CenterEnd else Alignment.CenterStart,
                            autoHideMs = 600
                        )
                    }
                )
            }
            .pointerInput(activity, swipeSeekEnabled) {
                var mode = DragMode.NONE
                var startX = 0f
                var accumulatedDx = 0f
                var accumulatedDy = 0f
                var dragStartVolume = 0f
                var dragStartBrightness = 0f
                val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)

                detectDragGestures(
                    onDragStart = { offset ->
                        mode = DragMode.NONE
                        startX = offset.x
                        accumulatedDx = 0f
                        accumulatedDy = 0f
                        dragStartVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVolume.coerceAtLeast(1)
                        dragStartBrightness = activity?.let { currentBrightness(it) } ?: 0.5f
                        // Fixed for the whole drag: the player follows the finger now, so the
                        // live position is no longer "where the drag started".
                        dragStartPositionMs = latestPositionMs
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        accumulatedDx += dragAmount.x
                        accumulatedDy += dragAmount.y
                        if (mode == DragMode.NONE) {
                            if (abs(accumulatedDx) > 24f || abs(accumulatedDy) > 24f) {
                                val edgeZone = size.width * EDGE_ZONE_FRACTION
                                val isHorizontalDrag = abs(accumulatedDx) > abs(accumulatedDy)
                                mode = if (isHorizontalDrag) {
                                    // A horizontal drag is never reinterpreted as brightness/volume
                                    // even when swipe-seek is off - it just does nothing, rather than
                                    // falling through to the vertical-only edge checks below.
                                    if (swipeSeekEnabled) DragMode.SEEK else DragMode.NONE
                                } else if (startX <= edgeZone) {
                                    DragMode.BRIGHTNESS
                                } else if (startX >= size.width - edgeZone) {
                                    DragMode.VOLUME
                                } else {
                                    // Middle of the screen - not an edge zone, so a vertical drag here
                                    // adjusts neither brightness nor volume (avoids accidental changes
                                    // from taps/drags meant for the center controls).
                                    DragMode.NONE
                                }
                            }
                        }
                        when (mode) {
                            DragMode.VOLUME -> {
                                // Switched to driving player.volume (ExoPlayer's own software
                                // gain) instead of AudioManager's real STREAM_MUSIC to fix a
                                // jumpy on-screen percentage - but that also silently stopped the
                                // gesture from actually changing the device's audible volume at
                                // all (confirmed on-device: "громкость не увеличивается свайпом",
                                // "только физическими [кнопками]" now worked). player.volume is a
                                // multiplier ON TOP OF the real system volume, not a replacement
                                // for it - swiping to 100% player.volume against a low system
                                // volume just plays at 100% of "quiet".
                                //
                                // Back to driving the real STREAM_MUSIC (so the gesture alone can
                                // reach true max loudness again, matching the hardware rocker),
                                // but the displayed percentage now tracks the finger's own
                                // continuous fraction directly rather than being reconstructed
                                // from the resulting whole hardware step - that's what actually
                                // fixes the original jumpy-number complaint without breaking the
                                // gesture's real effect.
                                val fraction = -accumulatedDy / (size.height * VERTICAL_GESTURE_RANGE_FRACTION)
                                val newVolumeFraction = (dragStartVolume + fraction).coerceIn(0f, 1f)
                                val newVolume = (newVolumeFraction * maxVolume).roundToInt().coerceIn(0, maxVolume)
                                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, newVolume, 0)
                                volumeFraction = newVolumeFraction
                                pulseVolume()
                            }
                            DragMode.BRIGHTNESS -> {
                                val fraction = -accumulatedDy / (size.height * VERTICAL_GESTURE_RANGE_FRACTION)
                                val newBrightness = (dragStartBrightness + fraction).coerceIn(0f, 1f)
                                activity?.let { setBrightness(it, newBrightness) }
                                brightnessFraction = newBrightness
                                pulseBrightness()
                            }
                            DragMode.SEEK -> {
                                val deltaMs = (accumulatedDx / size.width * 120_000f).toLong()
                                val targetMs = seekTarget(deltaMs)
                                val shownDeltaMs = targetMs - dragStartPositionMs
                                val sign = if (shownDeltaMs >= 0) "+" else "-"
                                onScrubTo(targetMs)
                                showSeekToast(
                                    text = "${formatTime(targetMs)}  $sign${formatTime(abs(shownDeltaMs))}",
                                    alignment = Alignment.Center,
                                    autoHideMs = null
                                )
                            }
                            DragMode.NONE -> Unit
                        }
                    },
                    onDragEnd = {
                        if (mode == DragMode.SEEK) {
                            val deltaMs = (accumulatedDx / size.width * 120_000f).toLong()
                            onScrubEnd(seekTarget(deltaMs))
                            showSeekToast(seekToastText.orEmpty(), Alignment.Center, autoHideMs = 400)
                        }
                        mode = DragMode.NONE
                    },
                    // Without this an interrupted swipe would leave the player in scrubbing mode,
                    // i.e. with the audio track switched off.
                    onDragCancel = {
                        if (mode == DragMode.SEEK) {
                            onScrubEnd(seekTarget((accumulatedDx / size.width * 120_000f).toLong()))
                            showSeekToast(seekToastText.orEmpty(), Alignment.Center, autoHideMs = 400)
                        }
                        mode = DragMode.NONE
                    }
                )
            }
    )

        // Was a hard if/else snap (found by this session's audit) - every other transient overlay
        // on this same screen (controls, skip-intro banner) already fades, so these two stood out
        // as the last instant show/hide left in the player. Attached to the OUTER box (not the
        // edge-inset gesture box above) so they stay aligned to the real screen edges regardless of
        // EDGE_DEAD_ZONE.
        // Shown on the OPPOSITE edge from the swipe that drives it (brightness is a left-edge drag
        // but shows on the right, volume is a right-edge drag but shows on the left) - per user
        // feedback, showing it under the same thumb that's dragging it just hid the indicator
        // behind your own hand while you were adjusting it.
        AnimatedVisibility(
            visible = showBrightness,
            enter = fadeIn(tween(com.illusion.app.ui.common.economicalDurationMs(300))),
            exit = fadeOut(tween(com.illusion.app.ui.common.economicalDurationMs(300))),
            modifier = Modifier.align(Alignment.CenterEnd).padding(end = gestureIndicatorEdgePadding)
        ) {
            GestureIndicator(
                icon = Icons.Default.LightMode,
                contentDescription = stringResource(R.string.player_brightness_hud),
                fraction = brightnessFraction
            )
        }
        AnimatedVisibility(
            visible = showVolume,
            enter = fadeIn(tween(com.illusion.app.ui.common.economicalDurationMs(300))),
            exit = fadeOut(tween(com.illusion.app.ui.common.economicalDurationMs(300))),
            modifier = Modifier.align(Alignment.CenterStart).padding(start = gestureIndicatorEdgePadding)
        ) {
            GestureIndicator(
                icon = when {
                    volumeFraction <= 0.01f -> Icons.AutoMirrored.Filled.VolumeOff
                    volumeFraction < 0.5f -> Icons.AutoMirrored.Filled.VolumeDown
                    else -> Icons.AutoMirrored.Filled.VolumeUp
                },
                // "Громкость плеера", not the system volume - this gesture drives player.volume,
                // a multiplier on top of it (see the drag handler above).
                contentDescription = stringResource(R.string.player_volume_hud),
                fraction = volumeFraction
            )
        }
        seekToastText?.let { text ->
            LabelToast(
                text,
                modifier = Modifier
                    .align(seekToastAlignment)
                    .padding(horizontal = 96.dp)
                    // Only the drag-seek toast uses Center (hold/double-tap seek use
                    // CenterStart/CenterEnd, already correctly positioned at the screen edges) -
                    // see centerToastOffsetPx's own KDoc at the call site for why this is needed.
                    .then(
                        if (seekToastAlignment == Alignment.Center && centerToastOffsetPx != 0) {
                            Modifier.offset { IntOffset(0, centerToastOffsetPx) }
                        } else {
                            Modifier
                        }
                    )
            )
        }
    }
}

@Composable
private fun LabelToast(label: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color.Black.copy(alpha = 0.6f))
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(label, color = Color.White)
    }
}

/** A vertical capsule HUD for volume/brightness, positioned at a screen edge so the two never overlap. */
@Composable
private fun GestureIndicator(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    fraction: Float,
    modifier: Modifier = Modifier
) {
    // Was a bare label + white-on-white capsule sitting straight on the video: on a bright frame
    // the whole HUD washed out, and at high values the fill was indistinguishable from the track.
    // Now it sits on its own scrim, fills in the accent color like every other meter in the player,
    // and leads with an icon (which also carries the volume-off/low/high state) instead of a word.
    val accentColor = MaterialTheme.colorScheme.primary
    Column(
        modifier = modifier
            .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
            // Fixed width: sized by its label, the pill jumped between "5%" and "100%" mid-drag.
            .width(44.dp)
            .padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = Color.White,
            modifier = Modifier.size(18.dp)
        )
        // Was a 36x120dp capsule - read as a huge block over the picture (user feedback).
        Box(
            modifier = Modifier
                .width(8.dp)
                .height(96.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(Color.White.copy(alpha = 0.22f)),
            contentAlignment = Alignment.BottomCenter
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(fraction.coerceIn(0f, 1f))
                    .clip(RoundedCornerShape(4.dp))
                    .background(accentColor)
            )
        }
        Text(
            text = "${(fraction * 100).roundToInt()}%",
            color = Color.White,
            style = MaterialTheme.typography.labelMedium
        )
    }
}

/**
 * Where the brightness gesture starts from, as a 0..1 position on the gesture's own (perceptual)
 * scale. Until the gesture has set a value the window has none (-1 = "follow the system"), and
 * the old code then assumed 50% - on a phone sitting at ~3% backlight in a dark room the first
 * millimetre of a swipe DOWN jumped the screen to half power (reported by the owner). The system's
 * real level is read instead.
 */
private fun currentBrightness(activity: Activity): Float {
    val value = activity.window.attributes.screenBrightness
    val backlight = if (value in 0f..1f) value else systemBacklight(activity)
    return backlightToGesture(backlight)
}

/**
 * The system's current level on the 0..1 scale a window's screenBrightness takes. There is no
 * public API for it, only the classic integer setting; the two are linear in each other. Measured
 * on the Xiaomi 17 (HyperOS OS4.0, maximum 255): setting 18 with the display at 0.0256, and a
 * window value w puts the display at 0.375 * w - so 18 / 255 = 0.071 lands on 0.0265. (The
 * display's own float, as dumpsys shows it, is NOT this scale: the firmware keeps the top of the
 * panel's range for HDR.) An estimate within a few percent, instead of a fixed 50%.
 */
private fun systemBacklight(activity: Activity): Float {
    val raw = runCatching {
        android.provider.Settings.System.getInt(activity.contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS)
    }.getOrNull() ?: return 0.5f
    val maxId = android.content.res.Resources.getSystem().getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android")
    val max = (if (maxId != 0) runCatching { android.content.res.Resources.getSystem().getInteger(maxId) }.getOrNull() else null)
        ?.takeIf { it > 0 } ?: 255
    return (raw.toFloat() / max).coerceIn(0f, 1f)
}

// The eye is roughly logarithmic and a phone's useful range sits at the very bottom of the
// backlight scale (a dark room is 3-7% of the scale). Moving the backlight linearly made
// the whole dim half of the range one or two millimetres of finger travel; a cube puts it evenly
// along the swipe. Both ends still map to themselves, so 0% and 100% are reachable.
private fun backlightToGesture(backlight: Float): Float = Math.cbrt(backlight.coerceIn(0f, 1f).toDouble()).toFloat()

private fun setBrightness(activity: Activity, gesturePosition: Float) {
    val value = gesturePosition.coerceIn(0f, 1f).let { it * it * it }
    val attrs = activity.window.attributes
    attrs.screenBrightness = value
    activity.window.attributes = attrs
}
