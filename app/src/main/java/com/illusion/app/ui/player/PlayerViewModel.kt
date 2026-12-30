package com.illusion.app.ui.player

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.mkv.MatroskaExtractor
import com.illusion.app.data.download.DownloadStorage
import com.illusion.app.data.local.entity.DownloadEntity
import com.illusion.app.data.local.entity.DownloadStatus
import com.illusion.app.data.local.entity.MediaItemEntity
import com.illusion.app.data.player.ExternalPlayer
import com.illusion.app.data.player.PlaybackActivity
import com.illusion.app.data.player.SmbDataSourceFactory
import com.illusion.app.data.player.SmbMediaUri
import com.illusion.app.data.repository.DownloadRepository
import com.illusion.app.data.repository.LibraryRepository
import com.illusion.app.data.repository.SmbSourceRepository
import com.illusion.app.data.repository.ThumbnailRepository
import com.illusion.app.data.repository.WatchProgressRepository
import com.illusion.app.data.settings.SHARPEN_AMOUNT_DEFAULT
import com.illusion.app.data.settings.SettingsRepository
import com.illusion.app.data.smb.SmbCredentialStore
import com.illusion.app.data.smb.localIpv4Addresses
import com.illusion.app.data.smb.subnetMismatchHint
import com.illusion.app.domain.model.PostCreditsScene
import com.illusion.app.domain.model.encodePostCreditsScenes
import com.illusion.app.domain.model.parsePostCreditsScenes
import com.illusion.app.domain.model.PlayerMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class TrackOption(
    val group: Tracks.Group,
    val trackIndexInGroup: Int,
    val label: String,
    val isSelected: Boolean
)

/**
 * The pre-cut scrub-preview sprite, kept as the ONE decoded sheet it is stored as - PlayerScreen
 * draws the cell it needs straight out of it. It used to be sliced into a separate bitmap per
 * frame (a hundred of them, on top of the sheet they were cut from while loading).
 */
data class ThumbnailFrames(
    val sheet: ImageBitmap,
    val columns: Int,
    val frameWidth: Int,
    val frameHeight: Int,
    val frameCount: Int,
    val intervalMs: Long
)

data class PlayerUiState(
    val isLoading: Boolean = true,
    /** True while PlayerMode.ASK is waiting on the user to pick internal vs. external for this one playback - see PlayerViewModel.load(). */
    val awaitingPlayerModeChoice: Boolean = false,
    /** False until [PlayerViewModel.playItem] actually commits to internal playback - stays false for the entire PlayerMode.EXTERNAL hand-off window (settings/SMB-credential lookups are async, so this screen briefly exists before that decision resolves). PlayerScreen gates the video surface, loading spinner, and PiP eligibility on this so that window doesn't visibly flash as if internal playback had started, and so backgrounding the app to launch the external app's Intent doesn't trigger PiP for a player that's never going to play anything. */
    val readyForInternalPlayback: Boolean = false,
    val title: String = "",
    val episodeLabel: String? = null,
    val isPlaying: Boolean = false,
    val currentPositionMs: Long = 0,
    val durationMs: Long = 0,
    val bufferedPositionMs: Long = 0,
    val error: String? = null,
    /**
     * True while the video track is being decoded by this device's platform MPEG-4 decoder
     * (c2.android.mpeg4.decoder) - Simple Profile only, so DivX/XviD's Advanced Simple Profile
     * B-frames and packed bitstream come out as broken macroblocks. The app's own FFmpeg decoder
     * (data/player/ffmpeg) takes these tracks in Авто and Программный, so this only fires in
     * Аппаратный mode or if the native libraries failed to load; the player then says so and
     * offers the external player.
     */
    val videoCodecPoorlySupported: Boolean = false,
    val audioTracks: List<TrackOption> = emptyList(),
    val subtitleTracks: List<TrackOption> = emptyList(),
    val subtitlesEnabled: Boolean = true,
    val hasNextEpisode: Boolean = false,
    val showSkipIntro: Boolean = false,
    /** Whether "mark end of intro" makes sense for the current item - only for series episodes, where the marker also propagates to the rest of the season. */
    val canMarkIntro: Boolean = false,
    /** Non-null when this episode/season already has an intro marker, so the settings dialog can show it and offer to clear it instead of only offering to (re-)mark it. */
    val introMarkedEndMs: Long? = null,
    /** Mirrors [showSkipIntro] but for the credits banner at the end of an episode - see [PlayerViewModel.isWithinOutro]. */
    val showSkipCredits: Boolean = false,
    /** Mirrors [canMarkIntro] for the "mark start of credits" action. */
    val canMarkCredits: Boolean = false,
    /** Mirrors [introMarkedEndMs] for the credits marker. */
    val outroMarkedStartMs: Long? = null,
    /** This title's post-credits scenes, marked by hand or found automatically - see [MediaItemEntity.postCreditsScenesMs]. */
    val postCreditsScenes: List<PostCreditsScene> = emptyList(),
    /** "К сцене после титров" is showing: the credits are running and a marked scene is still ahead. */
    val showSkipToPostCredits: Boolean = false,
    /** Non-null while a sleep timer is counting down - null means no timer is active. Survives episode/trailer transitions (see the playItem/playTrailerItem reconstructions), unlike the per-item intro/credits fields above. */
    val sleepTimerRemainingMs: Long? = null,
    val playbackSpeed: Float = 1f,
    val thumbnailFrames: ThumbnailFrames? = null,
    val videoAspectRatio: Float = 16f / 9f,
    /** Mirrors the persisted decoder-mode setting so the player's own controls can show and change it without reading DataStore themselves. */
    val decoderMode: com.illusion.app.domain.model.DecoderMode = com.illusion.app.domain.model.DecoderMode.AUTO,
    val sharpenEnabled: Boolean = false,
    val sharpenAmount: Float = 0.4f,
    /** The user's own switch for the experimental 2x "old video" upscaler - whether the current video actually gets it is [PlayerViewModel]'s decision (see its enhanceRefusal). */
    val oldVideoEnhanceEnabled: Boolean = false,
    /** Half-screen comparison for that upscaler: left enhanced, right plain. Not persisted. */
    val oldVideoEnhanceCompare: Boolean = false,
    val seekDurationMs: Long = 10_000L,
    /** True once sharpen has been turned on at least once this player session - aspect-ratio cycling is inert from that point on (see the comment in [PlayerViewModel.init]). */
    val doubleTapSeekEnabled: Boolean = true,
    val swipeSeekEnabled: Boolean = true,
    val holdToSeekEnabled: Boolean = true,
    val subtitleTextColor: Int = -0x1,
    val subtitleBackgroundOpacity: Int = 60,
    val subtitleTextSizePercent: Int = 100
)

private const val SCRUB_SEEK_INTERVAL_MS = 150L

/** Strength of the sharpening built into [OldVideoEnhanceEffect] (0..1). Fixed for the prototype; the shader reads it per frame, so a control can be added without a reload. */
private const val OLD_VIDEO_ENHANCE_SHARPNESS = 0.5f

/** See [PlayerViewModel.reconcileVideoEffects]. One is the normal case; the second covers a decision first taken on a stale format or decoder name. */
private const val MAX_EFFECTS_RELOADS_PER_FILE = 2
private const val PREVIEW_PLAYER_LINGER_MS = 20_000L

@OptIn(UnstableApi::class)
class PlayerViewModel(
    private val libraryRepository: LibraryRepository,
    private val watchProgressRepository: WatchProgressRepository,
    private val thumbnailRepository: ThumbnailRepository,
    private val generateThumbnailIfMissing: (MediaItemEntity) -> Unit,
    /** Fire-and-forget final progress save for [onCleared] - see [com.illusion.app.IllusionApplication.persistFinalWatchProgress]'s own KDoc for why this can't just be `viewModelScope.launch{}`. */
    private val persistFinalWatchProgress: (stableId: String, positionMs: Long, durationMs: Long, watched: Boolean, updatedAtMs: Long) -> Unit,
    private val settingsRepository: SettingsRepository,
    private val dataSourceFactory: SmbDataSourceFactory,
    private val downloadRepository: DownloadRepository,
    private val smbSourceRepository: SmbSourceRepository,
    private val credentialStore: SmbCredentialStore,
    context: Context
) : ViewModel() {

    private val appContext = context.applicationContext

    /** Хост источника текущего элемента - см. [currentSourceSubnetHint]. */
    private var currentSourceHost: String? = null

    /** Адреса телефона читаются в момент ошибки, а не при создании плеера: сеть могла смениться по дороге. */
    private fun currentSourceSubnetHint(): String? =
        currentSourceHost?.let { subnetMismatchHint(it, localIpv4Addresses(appContext)) }

    /**
     * [disableCuesSeek] turns off MatroskaExtractor's own jump to the Cues, which is what hangs these
     * files. On its own that makes the WHOLE file unseekable (verified via javap: SeekMap.Unseekable,
     * not a less precise map), so IllusionExtractorsFactory also wraps the extractor in
     * OutOfBandCuesExtractor, which reads the Cues separately and restores seeking. Only used
     * for files already known (via [SettingsRepository.cuesSeekWorkaroundStableIds]) to hang
     * otherwise - see [playItem]'s stall watchdog for how a file gets added to that list. Normal
     * files never pass true here, so they keep full seeking.
     */
    private fun createPlayer(disableCuesSeek: Boolean = false): ExoPlayer = ExoPlayer.Builder(
        appContext,
        // Decoder mode shapes both the platform decoder order and where the app's own FFmpeg video
        // renderer sits - see IllusionRenderersFactory.
        com.illusion.app.data.player.IllusionRenderersFactory(
            appContext,
            decoderModeForCurrentPlayer,
            // The FFmpeg renderer can't use SharpenEffect (GL effects only reach
            // MediaCodecVideoRenderer), so it sharpens in the decoder instead - same live-value
            // trick, read per frame, so toggling sharpen mid-playback needs no reload there.
            sharpenAmountProvider = { if (sharpenEnabledValue) sharpenAmountValue else 0f }
        )
    )
        // DefaultDataSource routes file:// URIs (a completed offline download) to Media3's built-in
        // FileDataSource and everything else to dataSourceFactory - so smb-item:// keeps streaming
        // over SMB exactly as before, with no branching needed at the MediaItem-building call site.
        .setMediaSourceFactory(
            // Media3's own extractors (with the Cues workaround flag when this file needs it) plus the
            // app's ASF extractor for .wmv - see IllusionExtractorsFactory.
            DefaultDataSource.Factory(appContext, dataSourceFactory).let { playbackDataSourceFactory ->
                DefaultMediaSourceFactory(
                    appContext,
                    com.illusion.app.data.player.IllusionExtractorsFactory(disableCuesSeek, playbackDataSourceFactory)
                ).setDataSourceFactory(playbackDataSourceFactory)
            }
        )
        .setLoadControl(
            buildAdaptiveLoadControl(
                appContext,
                settingsRepository.playerBufferSizeSnapshot,
                capBufferBytes = constrainedDevice
            )
        )
        .build()
        .apply {
            setWakeMode(C.WAKE_MODE_NETWORK)
            bufferCappedForCurrentPlayer = constrainedDevice
        }

    /**
     * Decoder mode the CURRENT [player] instance was built with. Read by [createPlayer], so it has
     * to be declared (and initialised) above [_player] - Kotlin initialises properties in
     * declaration order, and a `lateinit`/later-declared field would still be null when the first
     * createPlayer() call runs. Kept as a field rather than read from the repository inside
     * createPlayer() so a mid-playback change can be detected in [init] and reloaded exactly once.
     */
    private var decoderModeForCurrentPlayer: com.illusion.app.domain.model.DecoderMode =
        settingsRepository.decoderModeSnapshot

    /**
     * True where a second full-resolution decoder and a big buffer are a risk: TV mode (the target
     * box has 2 GB of RAM and one hardware decoder worth trusting) or the economical performance
     * profile / a low-end device. There the live scrub preview (see [previewScrubTo]) is off - the
     * pre-cut sprite stands in for it - and the main player's buffer gets a byte cap (see
     * [buildAdaptiveLoadControl]). Declared above [_player] for the same reason as
     * [decoderModeForCurrentPlayer]: [createPlayer] reads it. Starts as the device guess alone,
     * because the settings can't be read synchronously here; [constrainedDeviceFlow] corrects it
     * (collected below, and read once in [playItem] before the first file is opened).
     */
    @Volatile
    private var constrainedDevice: Boolean =
        com.illusion.app.data.settings.DevicePerformance.isLowEndDevice(appContext)

    /** Whether the CURRENT [player] was built with the byte cap - set by [createPlayer] itself. */
    private var bufferCappedForCurrentPlayer = false

    private val constrainedDeviceFlow: Flow<Boolean> = kotlinx.coroutines.flow.combine(
        settingsRepository.uiMode,
        settingsRepository.performanceMode
    ) { uiMode, perfMode ->
        uiMode == com.illusion.app.domain.model.UiMode.TV || when (perfMode) {
            com.illusion.app.domain.model.PerformanceMode.MAXIMUM -> false
            com.illusion.app.domain.model.PerformanceMode.ECONOMICAL -> true
            com.illusion.app.domain.model.PerformanceMode.AUTO ->
                com.illusion.app.data.settings.DevicePerformance.isLowEndDevice(appContext)
        }
    }

    /** Name of the decoder MediaCodec actually instantiated for the current video/audio track, for the diagnostic overlay - null until the renderer reports one. */
    private var videoDecoderName: String? = null
    private var audioDecoderName: String? = null

    // ---- Which GL effects a video gets (sharpen / experimental "old video" upscaler) -----------
    // Declared above the first init block on purpose: its collectors may run inline before
    // properties declared below it are initialised.

    private enum class VideoEffectsKind { NONE, SHARPEN, ENHANCE }

    /**
     * What was last handed to setVideoEffects() on the CURRENT [player] instance. The list of a
     * live player is never changed (hang / EGL_BAD_ALLOC, see [SharpenEffect]'s KDoc and the
     * comments in the sharpen collector below): when this differs from what the video should
     * have, the only way across is [reloadPlayer], which attaches the right list to a fresh
     * instance before anything is loaded into it.
     */
    private var attachedEffectsKind = VideoEffectsKind.NONE

    /** Input format of the video renderer for the file being played - null until it reports one; cleared whenever another file or player is started. */
    private var videoInputFormat: androidx.media3.common.Format? = null

    /**
     * Format and decoder last seen for a file, so that a fresh player for the SAME file (a reload)
     * can get its effects before prepare(), when the player itself knows neither yet. A file seen
     * for the first time starts with exactly what it got before this feature existed, and
     * [reconcileVideoEffects] corrects that once the renderer has reported both.
     */
    private class KnownVideo(val key: String, val format: androidx.media3.common.Format, val decoderName: String)
    private var knownVideo: KnownVideo? = null

    /** Reloads [reconcileVideoEffects] has asked for on behalf of [effectsReloadKey] - capped, so a decision that keeps disagreeing with itself can't loop. */
    private var effectsReloadKey: String? = null
    private var effectsReloads = 0

    /** Live values the upscaler's shader reads per frame on the GL thread (see [OldVideoEnhanceEffect]). */
    @Volatile
    private var enhanceEnabledValue = false
    @Volatile
    private var enhanceCompareValue = false

    /** Where the comparison divider sits, 0..1 across the video frame; dragged on the player screen, read by the shader per frame. */
    @Volatile
    var oldVideoEnhanceSplit = 0.5f

    /** Its own flow rather than a [PlayerUiState] field, which playItem rebuilds from scratch. */
    private val _oldVideoEnhanceCartoon = MutableStateFlow(false)
    val oldVideoEnhanceCartoon: StateFlow<Boolean> = _oldVideoEnhanceCartoon.asStateFlow()

    @Volatile
    private var enhanceCartoonValue = false

    private var pausedRedrawJob: Job? = null
    private var pausedRedrawNudgeMs = 1L

    /**
     * The picture settings are uniforms the shader reads when it DRAWS a frame, and a paused
     * player draws none - so on pause a new mode or sharpen strength changed nothing on screen
     * until the next seek, which read as the control not working. Re-seeking is the only way to
     * have the frame decoded and drawn again; it has to be to a DIFFERENT position (ExoPlayer
     * ignores a seek to where it already is), hence one millisecond back and forth. Debounced:
     * the sharpen slider reports every step of a drag.
     */
    private fun redrawPausedFrame() {
        pausedRedrawJob?.cancel()
        pausedRedrawJob = viewModelScope.launch {
            delay(120)
            val p = player
            if (cast.state.value.isCasting || p.playWhenReady || p.playbackState != Player.STATE_READY) return@launch
            val nudge = pausedRedrawNudgeMs
            pausedRedrawNudgeMs = -nudge
            p.seekTo((p.currentPosition + nudge).coerceAtLeast(0))
        }
    }

    init {
        viewModelScope.launch {
            settingsRepository.oldVideoEnhanceCartoon.distinctUntilChanged().collect {
                enhanceCartoonValue = it
                _oldVideoEnhanceCartoon.value = it
                redrawPausedFrame()
            }
        }
    }

    fun setOldVideoEnhanceCartoon(cartoon: Boolean) {
        viewModelScope.launch { settingsRepository.setOldVideoEnhanceCartoon(cartoon) }
    }


    /** Filled by the effect attached to the current player; replaced with each new attachment so an earlier player's numbers don't pass for this one's. */
    private var enhanceStats = OldVideoEnhanceStats()

    /** Sum of AnalyticsListener.onDroppedVideoFrames for the current player instance, for the diagnostic overlay. */
    private var droppedVideoFrames = 0

    private fun effectsKeyOf(item: MediaItemEntity?, trailerItem: MediaItemEntity?): String? =
        item?.stableId ?: trailerItem?.let { "${it.stableId}#trailer" }

    /**
     * Null when the experimental upscaler is right for this video, otherwise the reason it is not -
     * shown as is in the diagnostic overlay. Deliberately narrow: SD only (the shader doubles the
     * frame), never HDR or Dolby Vision (the effect knows nothing about either transfer), and only
     * video the platform decodes - GL effects never reach frames of the app's own FFmpeg decoder.
     */
    private fun enhanceRefusal(
        format: androidx.media3.common.Format?,
        decoderName: String?,
        ignoreSwitch: Boolean = false
    ): String? = when {
        !ignoreSwitch && !enhanceEnabledValue -> "выключено"
        constrainedDevice -> "режим производительности или режим ТВ"
        format == null || decoderName == null -> "видео ещё не определено"
        decoderName.startsWith("ffmpeg-") -> "декодер FFmpeg"
        format.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION ||
            format.codecs?.let { it.startsWith("dvhe") || it.startsWith("dvh1") || it.startsWith("dva1") || it.startsWith("dvav") } == true ->
            "Dolby Vision"
        format.colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084 ||
            format.colorInfo?.colorTransfer == C.COLOR_TRANSFER_HLG -> "HDR"
        format.width <= 0 || format.height <= 0 -> "разрешение неизвестно"
        format.width > OLD_VIDEO_MAX_WIDTH || format.height > OLD_VIDEO_MAX_HEIGHT -> "высокое разрешение"
        else -> null
    }

    /** The one place that decides which effects a video gets. Without the upscaler it is what it always was: sharpen if its switch is on, otherwise nothing. */
    private fun videoEffectsKindFor(format: androidx.media3.common.Format?, decoderName: String?): VideoEffectsKind = when {
        enhanceRefusal(format, decoderName) == null -> VideoEffectsKind.ENHANCE
        // A video the upscaler could take gets the upscaler's effect for plain sharpen too (its
        // shader has a sharpen-only mode), so every mode of the picture button is a uniform and
        // none needs a reload. Not when SharpenEffect is already on this player: swapping lists is
        // exactly the reload this avoids, and sharpen looks the same either way.
        _state.value.sharpenEnabled && attachedEffectsKind != VideoEffectsKind.SHARPEN &&
            enhanceRefusal(format, decoderName, ignoreSwitch = true) == null -> VideoEffectsKind.ENHANCE
        _state.value.sharpenEnabled -> VideoEffectsKind.SHARPEN
        else -> VideoEffectsKind.NONE
    }

    /**
     * The only caller of setVideoEffects(). NONE makes no call at all rather than passing an empty
     * list - any call switches the renderer onto the effects pipeline for good (see the sharpen
     * collector). The upscaler replaces sharpen instead of joining it: it sharpens on its own.
     */
    private fun attachVideoEffects(target: ExoPlayer, kind: VideoEffectsKind) {
        when (kind) {
            VideoEffectsKind.NONE -> return
            VideoEffectsKind.SHARPEN -> target.setVideoEffects(listOf(SharpenEffect { sharpenAmountValue }))
            VideoEffectsKind.ENHANCE -> target.setVideoEffects(
                listOf(
                    OldVideoEnhanceEffect(
                        stats = OldVideoEnhanceStats().also { enhanceStats = it },
                        // Switched off (or the device became constrained) while still attached: plain
                        // picture from the next frame, the reload that detaches it follows.
                        modeProvider = {
                            when {
                                constrainedDevice -> 0
                                enhanceEnabledValue -> if (enhanceCartoonValue) 2 else 1
                                sharpenEnabledValue -> 3
                                else -> 0
                            }
                        },
                        splitProvider = { if (enhanceCompareValue) oldVideoEnhanceSplit else 1f },
                        sharpnessProvider = { OLD_VIDEO_ENHANCE_SHARPNESS },
                        sharpenAmountProvider = { sharpenAmountValue }
                    )
                )
            )
        }
        attachedEffectsKind = kind
    }

    /** For a player nothing has been loaded into yet: effects for the file identified by [key], from what is remembered about it. */
    private fun attachInitialVideoEffects(fresh: ExoPlayer, key: String?) {
        attachedEffectsKind = VideoEffectsKind.NONE
        droppedVideoFrames = 0
        val known = knownVideo?.takeIf { it.key == key }
        attachVideoEffects(fresh, videoEffectsKindFor(known?.format, known?.decoderName))
    }

    /**
     * Called whenever something the decision depends on becomes known or changes (renderer format,
     * decoder, the switch, the device profile). Only acts on a mismatch that involves the upscaler -
     * sharpen on/off keeps its own long-standing handling in the collector below - and then only
     * through [reloadPlayer]. After that reload the fresh player already carries the right list
     * (see [knownVideo]), so the same decision comes out equal and nothing further happens;
     * [MAX_EFFECTS_RELOADS_PER_FILE] is the backstop if it ever does not.
     */
    private fun reconcileVideoEffects() {
        val key = effectsKeyOf(currentItem, currentTrailerItem) ?: return
        val format = videoInputFormat ?: return
        val decoderName = videoDecoderName ?: return
        knownVideo = KnownVideo(key, format, decoderName)
        if (key != effectsReloadKey) {
            effectsReloadKey = key
            effectsReloads = 0
        }
        val wanted = videoEffectsKindFor(format, decoderName)
        if (wanted == attachedEffectsKind) return
        if (wanted != VideoEffectsKind.ENHANCE && attachedEffectsKind != VideoEffectsKind.ENHANCE) return
        // Two changes need no reload, so the switch acts at once (the owner asked for a toggle that
        // does not restart the player). Switching ON with nothing attached yet: a first list on a
        // live player is fine - the sharpen collector has always done exactly that. Switching OFF
        // while attached: the shader's own mode 0 already shows the plain picture (see modeProvider),
        // and the effect simply stays for the rest of this player. Everything else (sharpen <->
        // upscaler, a decoder or format the upscaler must not touch) still goes through a reload,
        // because replacing or emptying a live list is what hangs the pipeline.
        if (wanted == VideoEffectsKind.ENHANCE && attachedEffectsKind == VideoEffectsKind.NONE) {
            attachVideoEffects(player, VideoEffectsKind.ENHANCE)
            android.util.Log.i("PlayerViewModel", "Video effects NONE -> ENHANCE for ${format.width}x${format.height} on $decoderName, attached live")
            return
        }
        if (attachedEffectsKind == VideoEffectsKind.ENHANCE && wanted == VideoEffectsKind.NONE &&
            ((!enhanceEnabledValue && !sharpenEnabledValue) || constrainedDevice)
        ) return
        if (effectsReloads >= MAX_EFFECTS_RELOADS_PER_FILE) {
            android.util.Log.w("PlayerViewModel", "Video effects still $attachedEffectsKind, wanted $wanted - not reloading again")
            return
        }
        effectsReloads++
        android.util.Log.i(
            "PlayerViewModel",
            "Video effects $attachedEffectsKind -> $wanted for ${format.width}x${format.height} on $decoderName, reloading"
        )
        reloadPlayer()
    }

    /**
     * Bumped whenever the video Surface has to be replaced before anything else draws into it.
     * FfmpegVideoDecoder draws through ANativeWindow_lock, which connects the Surface as a CPU
     * producer, and that connection only goes away when the Surface itself is destroyed -
     * ANativeWindow_release doesn't drop it and the NDK has no public disconnect. Until then
     * MediaCodec and the GL effects pipeline can't connect to the same Surface: confirmed on-device
     * as EGL_BAD_ALLOC (0x3003) right after switching a DivX file from Авто to Аппаратный.
     * PlayerScreen keys its PlayerView on this, so each bump means a brand-new SurfaceView.
     */
    private val _videoSurfaceGeneration = MutableStateFlow(0)
    val videoSurfaceGeneration: StateFlow<Int> = _videoSurfaceGeneration.asStateFlow()

    /** Whether FFmpeg has drawn into the current Surface - see [videoSurfaceGeneration]. */
    private var surfaceUsedByCpuRenderer = false

    /** Asks PlayerScreen for a fresh Surface if FFmpeg drew into the current one; true if it did. */
    private fun retireCpuRenderedSurface(): Boolean {
        if (!surfaceUsedByCpuRenderer) return false
        surfaceUsedByCpuRenderer = false
        _videoSurfaceGeneration.update { it + 1 }
        return true
    }

    // Backed by a StateFlow (not a plain val) so it can be swapped out entirely - reloadPlayer()
    // needs a truly fresh ExoPlayer instance to reset the sharpen effects pipeline (see its own
    // KDoc), and PlayerScreen's AndroidView needs to observe that swap to rebind view.player.
    private val _player = MutableStateFlow(createPlayer())
    val playerState: StateFlow<ExoPlayer> = _player.asStateFlow()
    val player: ExoPlayer get() = _player.value

    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    // One-shot event, not a state field - the player-mode setting is checked once per load(), and
    // the screen just hands the intent to the OS and navigates back; there's nothing about "an
    // external player was launched" that should survive a recomposition or get re-fired by one.
    private val _launchExternalPlayer = Channel<Intent>(Channel.BUFFERED)
    val launchExternalPlayer: Flow<Intent> = _launchExternalPlayer.receiveAsFlow()

    private var currentItem: MediaItemEntity? = null
    private var currentTrailerItem: MediaItemEntity? = null


    // ---- Casting to a TV (see PlayerCastSession, data/cast/*) ---------------------------------

    val cast = PlayerCastSession(
        appContext = appContext,
        scope = viewModelScope,
        player = { player },
        currentItem = { currentItem },
        currentTrailerItem = { currentTrailerItem },
        persistProgress = ::persistProgress,
        maybeSaveProgress = ::maybeSaveProgress
    )
    val castState: StateFlow<CastUiState> get() = cast.state

    /** Whether [player] (the CURRENT instance) was built with Cues-based seeking disabled - see [createPlayer]. */
    private var cuesSeekDisabledForCurrentPlayer = false

    /** Detects the Cues-table hang (see [SettingsRepository.cuesSeekWorkaroundStableIds]'s KDoc) on
     * a file playing for the first time, without needing the user to report it - cancelled as soon
     * as a new [playItem] call supersedes it. */
    private var stallWatchdogJob: Job? = null
    private var nextEpisode: MediaItemEntity? = null
    private var tickerJob: Job? = null
    private var lastSavedAtMs = 0L

    // Bound (not started) so PlaybackService only ever promotes itself to a foreground service
    // once the player it's holding actually starts playing - see PlaybackService's own KDoc for why
    // that's safer than starting it up front on a still-loading stream.
    //
    // Линт видит здесь StaticFieldLeak, но это обычное поле экземпляра ViewModel, а не static: ссылка
    // живёт ровно столько, сколько сама ViewModel, и onCleared() делает unbindService.
    @SuppressLint("StaticFieldLeak")
    private var playbackService: com.illusion.app.data.player.PlaybackService? = null
    private val playbackServiceConnection = object : android.content.ServiceConnection {
        override fun onServiceConnected(name: android.content.ComponentName?, binder: android.os.IBinder?) {
            val service = (binder as? com.illusion.app.data.player.PlaybackService.LocalBinder)?.getService() ?: return
            playbackService = service
            service.attachPlayer(player)
        }

        override fun onServiceDisconnected(name: android.content.ComponentName?) {
            playbackService = null
        }
    }

    private fun attachListeners(target: ExoPlayer) {
        // Player.Listener never exposes which decoder was chosen - only AnalyticsListener does, and
        // only as a bare name string (no MediaCodecInfo), hence isHardwareDecoder()'s lookup.
        target.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
            override fun onVideoDecoderInitialized(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long
            ) {
                // A released player's last events can still be queued behind the swap.
                if (target !== player) return
                videoDecoderName = decoderName
                if (decoderName.startsWith("ffmpeg-")) surfaceUsedByCpuRenderer = true
                // Only the platform's own MPEG-4 decoder mangles ASP streams - with FFmpeg taking the
                // track (Авто/Программный) there's nothing to warn about. Checked against the decoder
                // actually picked rather than the track's MIME type for exactly that reason.
                _state.update {
                    it.copy(videoCodecPoorlySupported = decoderName in PLATFORM_ASP_BROKEN_DECODERS)
                }
                reconcileVideoEffects()
            }

            // MediaCodecVideoRenderer reports the decoder first and the format after it, so the
            // effects decision is tried from both callbacks and goes through on the second.
            override fun onVideoInputFormatChanged(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                format: androidx.media3.common.Format,
                decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?
            ) {
                if (target !== player) return
                videoInputFormat = format
                reconcileVideoEffects()
            }

            override fun onDroppedVideoFrames(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                droppedFrames: Int,
                elapsedMs: Long
            ) {
                if (target === player) droppedVideoFrames += droppedFrames
            }

            override fun onAudioDecoderInitialized(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long
            ) {
                audioDecoderName = decoderName
            }
        })
        target.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _state.update { it.copy(isPlaying = isPlaying) }
                // Only stop here when genuinely idle (paused, not buffering) - onPlaybackStateChanged
                // below is what keeps it running through STATE_BUFFERING, and isPlaying flips false
                // for that too (STATE_BUFFERING implies !isPlaying), so unconditionally stopping it
                // here would immediately undo that and this ticker would never survive a buffering
                // window at all - which is exactly the window the buffered% display needs it for.
                if (isPlaying) startTicker() else if (player.playbackState != Player.STATE_BUFFERING) stopTicker()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                _state.update { it.copy(isLoading = playbackState == Player.STATE_BUFFERING) }
                // bufferedPositionMs/durationMs (the buffering-percent display) only ever updated
                // while actually playing - during the initial buffer, before playback has started
                // even once, isPlaying is always false, so the ticker never ran and the percent
                // could never appear (reported on-device: spinner with no number, on every file).
                if (playbackState == Player.STATE_BUFFERING) startTicker()
                if (playbackState == Player.STATE_BUFFERING) watchBufferStall() else bufferStallJob?.cancel()
                if (playbackState == Player.STATE_READY) bufferStallRecoveries = 0
                if (playbackState == Player.STATE_ENDED) onPlaybackEnded()
            }

            override fun onPlayerError(error: PlaybackException) {
                // error.message is often ExoPlayer's generic per-errorCode text (e.g. "Source error") -
                // the actual IOException from SmbDataSource is one level down in .cause and is what
                // actually explains the failure (reconnect exhausted, auth issue, etc).
                //
                // Раньше эта строка уходила на экран как есть, и пользователь видел
                // «STATUS_BAD_NETWORK_NAME» или «Connection reset by peer» - техническую запись,
                // которая ничего ему не говорит. humanPlaybackError превращает узнаваемые причины
                // в обычные фразы с подсказкой, что делать; сама техническая строка остаётся
                // только в логах.
                android.util.Log.w("PlayerViewModel", "Playback error", error)
                _state.update {
                    it.copy(
                        error = humanPlaybackError(error.cause, error.message, currentSourceSubnetHint()),
                        isLoading = false
                    )
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                updateTracksFromPlayer(tracks)
            }

            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    val ratio = (videoSize.width * videoSize.pixelWidthHeightRatio) / videoSize.height
                    _state.update { it.copy(videoAspectRatio = ratio) }
                }
            }
        })
    }

    private var playbackServiceStarted = false

    /**
     * Both start AND bind: a purely-bound (never started) service is denied FGS-start eligibility
     * by Android 12+'s background-start restrictions - MediaSessionService's internal
     * startForeground() call for the notification silently no-ops in that case (no crash, no log -
     * it was only caught by dumpsys showing startForegroundCount=0). The session/notification
     * becomes active within milliseconds of binding, well inside the ~5s startForegroundService()
     * grace window, regardless of how long the stream itself takes to start buffering.
     *
     * Deliberately NOT called unconditionally from init - only from [playItem], which fires
     * exclusively on an actual internal-playback path (PlayerMode.INTERNAL, the ASK/EXTERNAL
     * fallback when no external app is available, or a trailer, which always plays internally).
     * Starting it eagerly for every PlayerScreen composition used to also fire it for
     * PlayerMode.EXTERNAL, where [load] immediately hands off to another app and this screen pops
     * itself via onBack() - the bound player then never actually plays anything, so
     * MediaSessionService never gets a reason to call its own startForeground(), and Android kills
     * the process ~5s later with ForegroundServiceDidNotStartInTimeException once the OS gets
     * around to enforcing it (observed on-device as a crash right after returning from an external
     * player, not immediately on launch).
     */
    private fun ensurePlaybackServiceStarted() {
        if (playbackServiceStarted) return
        playbackServiceStarted = true
        val serviceIntent = Intent(appContext, com.illusion.app.data.player.PlaybackService::class.java)
        androidx.core.content.ContextCompat.startForegroundService(appContext, serviceIntent)
        appContext.bindService(serviceIntent, playbackServiceConnection, Context.BIND_AUTO_CREATE)
    }

    init {
        attachListeners(player)

        // Changing the decoder mode while a file is open should take effect on that file - that's
        // the whole point of the setting (a picture breaking up on the hardware decoder is exactly
        // when you reach for it). The mode is fixed at RenderersFactory construction, so applying
        // it means a full reload; reloadPlayer() already preserves position and playing state.
        // drop(1)-equivalent: the first emission always matches what createPlayer() just used.
        viewModelScope.launch {
            settingsRepository.decoderMode.collect { mode ->
                _state.update { it.copy(decoderMode = mode) }
                if (mode == decoderModeForCurrentPlayer) return@collect
                decoderModeForCurrentPlayer = mode
                // Another decoder may now take the track; let the effects decision act again.
                effectsReloads = 0
                reloadPlayer()
            }
        }

        viewModelScope.launch {
            // Calling setVideoEffects() at all - even with an empty list - permanently switches
            // MediaCodecVideoRenderer onto its VideoSink/effects pipeline for this renderer
            // instance (videoEffects != null is the trigger, not list emptiness; see
            // MediaCodecVideoRenderer.onEnabled). That pipeline's onVideoSizeChanged is a
            // deliberate no-op in Media3 1.11.0 (upstream TODO b/292111083 - "Video size reporting
            // is removed at the moment..."), so Player.getVideoSize() stays stuck at UNKNOWN
            // forever, which silently breaks the resize-mode cycle button (Fit/Zoom/Fill) -
            // AspectRatioFrameLayout never sees a real aspect ratio to apply modes to. Skipping the
            // call while sharpen has never been turned on keeps the default (off) case unaffected;
            // once the user does turn it on for this session, the pipeline is unavoidably tainted
            // for the rest of it (upstream limitation), so later toggles just call through normally.
            var effectsPipelineTainted = false
            // Re-enabling sharpen after it was switched off once already in this same tainted
            // pipeline needs tracking separately from `enabled` itself - see the reload branch
            // below for why.
            var wasEnabled = false
            // The live value every SharpenEffect instance reads per frame (see SharpenEffect's own
            // KDoc) - changing the strength writes here instead of calling setVideoEffects() again.
            var appliedEffect = false
            // Economical performance mode force-disables the GPU sharpen shader regardless of the
            // user's own sharpenEnabled switch - the single most expensive per-frame effect this
            // player can apply (see PerformanceMode's own KDoc for the other things it bundles).
            kotlinx.coroutines.flow.combine(
                settingsRepository.sharpenEnabled,
                settingsRepository.sharpenAmount,
                settingsRepository.performanceMode
            ) { enabled, amount, perfMode ->
                val economical = when (perfMode) {
                    com.illusion.app.domain.model.PerformanceMode.MAXIMUM -> false
                    com.illusion.app.domain.model.PerformanceMode.ECONOMICAL -> true
                    com.illusion.app.domain.model.PerformanceMode.AUTO ->
                        com.illusion.app.data.settings.DevicePerformance.isLowEndDevice(appContext)
                }
                (enabled && !economical) to amount
            }
                .collect { (enabled, amount) ->
                    val reenableAfterOff = enabled && effectsPipelineTainted && !wasEnabled
                    if (enabled) effectsPipelineTainted = true
                    // Updated before the reload branch below runs - reloadPlayer() reads
                    // _state.value.sharpenEnabled/sharpenAmount to decide what to re-apply on the
                    // fresh player instance, so it needs this emission's values, not the previous
                    // one's.
                    _state.update { it.copy(sharpenEnabled = enabled, sharpenAmount = amount) }
                    sharpenAmountValue = amount
                    sharpenEnabledValue = enabled
                    when {
                        // The upscaler owns this player's effect list and keeps owning it whatever
                        // the sharpen switch says (see videoEffectsKindFor) - nothing to change on
                        // the player. Recorded as applied so that the amount-only branch below
                        // still recognises a SharpenEffect a later reload attaches.
                        attachedEffectsKind == VideoEffectsKind.ENHANCE -> {
                            if (enabled) appliedEffect = true
                        }
                        // Amount-only change while sharpen is already running: the shader picks the
                        // new uniform up on its next frame. Touching setVideoEffects() here is what
                        // froze playback mid-drag (confirmed on-device, see SharpenEffect's KDoc).
                        enabled && wasEnabled && !reenableAfterOff && appliedEffect -> Unit
                        reenableAfterOff -> {
                            // Media3's GL effects VideoSink doesn't reliably pick a fresh
                            // setVideoEffects() call back up once it's already seen an *empty*
                            // list on this renderer instance - confirmed on-device: toggling
                            // sharpen off then back on left the picture visibly unsharpened
                            // despite the call succeeding with no error. A full reload (position/
                            // playing state preserved, see reloadPlayer()'s own KDoc) is the only
                            // reliable way to make it reapply - fast enough that it doesn't read
                            // as a real reload to the user.
                            reloadPlayer()
                        }
                        enabled -> {
                            // Already attached by a reload: the strength is a live uniform, and a
                            // second list on a live player is exactly what must not happen.
                            if (attachedEffectsKind == VideoEffectsKind.NONE) {
                                // The upscaler's effect when this video can take it (it sharpens in
                                // its mode 3), so a later switch to the upscaler needs no reload.
                                val kind = videoEffectsKindFor(videoInputFormat, videoDecoderName)
                                attachVideoEffects(player, if (kind == VideoEffectsKind.NONE) VideoEffectsKind.SHARPEN else kind)
                            }
                            appliedEffect = true
                        }
                        // Was a plain player.setVideoEffects(emptyList()) call - crashed on-device
                        // (confirmed via logcat: BufferQueueProducer "already connected", EGL_BAD_ALLOC
                        // creating a new EGL surface) the moment a NEW media item was loaded afterward
                        // (e.g. autoplay-next, or retrying a transient error), not immediately on
                        // toggle. Root cause: the effects VideoSink's own EGL surface connection to
                        // the output Surface isn't released by an empty setVideoEffects() call either
                        // (same underlying Media3 1.11.0 limitation as the reenableAfterOff case above,
                        // just the mirror direction) - the plain MediaCodecVideoRenderer path then
                        // fails to connect to a Surface still held by the stale effects pipeline. A
                        // full reload releases and recreates that connection cleanly, same fix as
                        // re-enabling.
                        effectsPipelineTainted -> reloadPlayer()
                    }
                    wasEnabled = enabled
                    redrawPausedFrame()
                }
        }

        viewModelScope.launch {
            settingsRepository.seekDurationSeconds.collect { seconds ->
                _state.update { it.copy(seekDurationMs = seconds * 1000L) }
            }
        }

        viewModelScope.launch {
            settingsRepository.doubleTapSeekEnabled.collect { enabled -> _state.update { it.copy(doubleTapSeekEnabled = enabled) } }
        }
        viewModelScope.launch {
            settingsRepository.swipeSeekEnabled.collect { enabled -> _state.update { it.copy(swipeSeekEnabled = enabled) } }
        }
        viewModelScope.launch {
            settingsRepository.holdToSeekEnabled.collect { enabled -> _state.update { it.copy(holdToSeekEnabled = enabled) } }
        }
        viewModelScope.launch {
            settingsRepository.subtitleTextColor.collect { color -> _state.update { it.copy(subtitleTextColor = color) } }
        }
        viewModelScope.launch {
            settingsRepository.subtitleBackgroundOpacity.collect { opacity -> _state.update { it.copy(subtitleBackgroundOpacity = opacity) } }
        }
        viewModelScope.launch {
            settingsRepository.subtitleTextSizePercent.collect { percent -> _state.update { it.copy(subtitleTextSizePercent = percent) } }
        }
    }

    /**
     * Current sharpen strength, read live by every [SharpenEffect] this player hands to ExoPlayer.
     * Volatile because the GL effects pipeline reads it from its own render thread.
     */
    @Volatile
    private var sharpenAmountValue: Float = 0.4f

    /** Companion of [sharpenAmountValue] for the FFmpeg renderer, which needs "off" as a strength of 0. */
    @Volatile
    private var sharpenEnabledValue: Boolean = false

    /**
     * The top bar's one picture button (the owner asked for the upscaler to be merged into the
     * sharpen button rather than get an icon of its own): 0 off, 1 sharpen, 2 upscaler,
     * 3 upscaler for drawn animation. Modes 2 and 3 exist only for a video the upscaler accepts;
     * sharpen stays on underneath them, so the next HD file still gets it.
     */
    fun pictureMode(): Int {
        val state = _state.value
        val upscalerPossible = enhanceRefusalIgnoringSwitch() == null
        return when {
            state.oldVideoEnhanceEnabled && upscalerPossible -> if (enhanceCartoonValue) 3 else 2
            state.sharpenEnabled -> 1
            else -> 0
        }
    }

    /** Whether the playing video is one the upscaler takes at all (modes 2 and 3). */
    fun upscalerAvailable(): Boolean = enhanceRefusalIgnoringSwitch() == null

    fun setPictureMode(mode: Int) {
        viewModelScope.launch {
            settingsRepository.setSharpenEnabled(mode != 0)
            settingsRepository.setOldVideoEnhanceEnabled(mode >= 2)
            settingsRepository.setOldVideoEnhanceCartoon(mode == 3)
        }
    }

    private fun enhanceRefusalIgnoringSwitch(): String? =
        enhanceRefusal(videoInputFormat, videoDecoderName, ignoreSwitch = true)

    fun setSharpenEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setSharpenEnabled(enabled) }
    }

    fun setSharpenAmount(amount: Float) {
        viewModelScope.launch { settingsRepository.setSharpenAmount(amount) }
    }

    fun resetSharpenAmount() {
        viewModelScope.launch { settingsRepository.setSharpenAmount(SHARPEN_AMOUNT_DEFAULT) }
    }

    fun setOldVideoEnhanceEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setOldVideoEnhanceEnabled(enabled) }
    }

    /** Not a setting: a way to look at the difference, forgotten with the player screen. Read by the shader per frame, so no reload. */
    fun setOldVideoEnhanceCompare(compare: Boolean) {
        enhanceCompareValue = compare
        _state.update { it.copy(oldVideoEnhanceCompare = compare) }
        redrawPausedFrame()
    }

    fun setSeekDurationSeconds(seconds: Int) {
        viewModelScope.launch { settingsRepository.setSeekDurationSeconds(seconds) }
    }

    fun setDoubleTapSeekEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setDoubleTapSeekEnabled(enabled) }
    }

    fun setSwipeSeekEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setSwipeSeekEnabled(enabled) }
    }

    fun setHoldToSeekEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setHoldToSeekEnabled(enabled) }
    }

    fun setSubtitleTextColor(colorArgb: Int) {
        viewModelScope.launch { settingsRepository.setSubtitleTextColor(colorArgb) }
    }

    fun setSubtitleBackgroundOpacity(percent: Int) {
        viewModelScope.launch { settingsRepository.setSubtitleBackgroundOpacity(percent) }
    }

    fun setSubtitleTextSizePercent(percent: Int) {
        viewModelScope.launch { settingsRepository.setSubtitleTextSizePercent(percent) }
    }

    fun resetSubtitleStyle() {
        viewModelScope.launch { settingsRepository.resetSubtitleStyle() }
    }

    fun load(stableId: String, playTrailer: Boolean = false) {
        if (cast.isBusy) cast.stopCast(resumeLocally = false)
        viewModelScope.launch {
            val item = libraryRepository.getById(stableId) ?: run {
                _state.update { it.copy(error = "Файл не найден в библиотеке", isLoading = false) }
                return@launch
            }
            if (playTrailer) {
                loadTrailer(item)
                return@launch
            }
            currentItem = item
            currentTrailerItem = null
            // From here on the effects key names this file while the player may still hold the
            // previous one: without this, reconcileVideoEffects could remember the previous
            // file's format under the new key before playItem gets to load anything.
            videoInputFormat = null

            // Was a manual "open in external player" button inside the player's own settings
            // sheet (one-off, had to be tapped every single time) - moved to a persistent Settings
            // choice per user feedback, checked once here instead. Trailers always play internally
            // regardless (short clips, not worth the round-trip to another app), which is why this
            // sits after the `playTrailer` branch above rather than before it.
            when (settingsRepository.playerMode.first()) {
                PlayerMode.EXTERNAL -> {
                    val intent = resolveExternalPlayerIntent(item)
                    if (intent != null) {
                        _launchExternalPlayer.send(intent)
                        return@launch
                    }
                    // No compatible app / the item's SMB source no longer exists - fall through to
                    // internal playback rather than leaving the user stuck on a blank screen.
                }
                PlayerMode.ASK -> {
                    _state.update { it.copy(isLoading = false, awaitingPlayerModeChoice = true) }
                    return@launch
                }
                PlayerMode.INTERNAL -> Unit
            }

            playInternally(item)
        }
    }

    private suspend fun playInternally(item: MediaItemEntity) {
        val resume = watchProgressRepository.getProgress(item.stableId)
        val startPositionMs = resume?.takeIf { !it.watched }?.positionMs ?: 0L
        playItem(item, startPositionMs, autoPlay = true)
    }

    /** User's answer to the PlayerMode.ASK prompt for this one playback - falls back to internal playback if no external app is available. */
    fun choosePlayerMode(external: Boolean) {
        val item = currentItem ?: return
        viewModelScope.launch {
            _state.update { it.copy(awaitingPlayerModeChoice = false) }
            val intent = if (external) resolveExternalPlayerIntent(item) else null
            if (intent != null) {
                _launchExternalPlayer.send(intent)
            } else {
                playInternally(item)
            }
        }
    }

    /** Actually hands [item] to the current player - shared by [load] (fresh navigation into the
     * player) and [reloadPlayer] (same item, same [player] instance identity swapped out under it). */
    private suspend fun playItem(item: MediaItemEntity, startPositionMs: Long, autoPlay: Boolean) {
        stallWatchdogJob?.cancel()
        // A swipe-scrub still in progress would carry scrubbing mode (audio off) into the next
        // file on this same player instance; the preview player belongs to the previous file.
        endScrubMode()
        releasePreviewPlayer()
        previewPlayerFailed = false
        if (thumbnailsRequestedForId != item.stableId) {
            thumbnailLoadJob?.cancel()
            thumbnailsRequestedForId = null
        }
        // Read here rather than trusted from the collector: this is the first point that can
        // suspend, and it runs before the first file is opened.
        val constrained = constrainedDeviceFlow.first()
        constrainedDevice = constrained
        val needsCuesWorkaround = item.stableId in settingsRepository.cuesSeekWorkaroundStableIds.first()
        // The buffer byte cap is fixed at player construction just like the Cues flag, and the
        // very first player is built before the settings can be read (see constrainedDevice) -
        // e.g. TV mode on a box with more RAM than the low-end threshold. Nothing is loaded into
        // the player yet at that point, so swapping it costs nothing.
        if (needsCuesWorkaround != cuesSeekDisabledForCurrentPlayer || constrained != bufferCappedForCurrentPlayer) {
            val old = player
            old.release()
            val fresh = createPlayer(disableCuesSeek = needsCuesWorkaround)
            attachListeners(fresh)
            _player.value = fresh
            cuesSeekDisabledForCurrentPlayer = needsCuesWorkaround
            playbackService?.attachPlayer(fresh)
            attachInitialVideoEffects(fresh, item.stableId)
        }
        if (!needsCuesWorkaround) {
            // First play of a file with no known Cues-table problem: watch for the exact signature
            // of the hang documented in project memory - stuck in BUFFERING, never having advanced
            // past its start position, for far longer than any real (even very slow) initial
            // buffer should take. If it hits, this is almost certainly the same pathological-Cues
            // hang, not just a slow network - remember it and transparently retry with seeking
            // disabled instead of leaving the user stuck forever.
            val watchedItem = item
            val watchedStartPositionMs = startPositionMs
            val watchedAutoPlay = autoPlay
            stallWatchdogJob = viewModelScope.launch {
                delay(STALL_WATCHDOG_TIMEOUT_MS)
                if (player.playbackState == Player.STATE_BUFFERING &&
                    player.currentPosition <= watchedStartPositionMs + 2_000
                ) {
                    settingsRepository.addCuesSeekWorkaroundStableId(watchedItem.stableId)
                    // Must null this out BEFORE recursing - playItem()'s own first line cancels
                    // stallWatchdogJob to supersede a stale watchdog from a PREVIOUS call, but this
                    // recursive call is running INSIDE that same job. Leaving the reference in place
                    // meant that line canceled its own enclosing coroutine, which took effect (as a
                    // CancellationException) at the very next suspend call and silently aborted the
                    // retry before it ever got to swap the player - confirmed on-device as the
                    // workaround never actually kicking in (buffering stayed infinite).
                    stallWatchdogJob = null
                    playItem(watchedItem, watchedStartPositionMs, watchedAutoPlay)
                }
            }
        }
        ensurePlaybackServiceStarted()
        _state.update { it.copy(readyForInternalPlayback = true) }
        // See PlaybackActivity's own KDoc - lets ThumbnailGenerator back off from the shared
        // hardware video decoder while real playback needs it.
        PlaybackActivity.isActive = true
        // Адрес источника запоминается здесь, пока можно сходить в базу: onPlayerError не suspend,
        // а подсказку про чужую подсеть он должен уметь собрать сам.
        currentSourceHost = smbSourceRepository.getById(item.sourceId)?.host
        val download = completedDownload(item.stableId)
        val uri = download?.let { it.contentUri.toUri() } ?: SmbMediaUri.build(item.sourceId, item.filePath, item.sizeBytes)
        val subtitleConfigs = if (download != null && download.subtitles.isNotEmpty()) {
            download.subtitles.map { sub -> buildSubtitleConfig(sub.uri.toUri(), sub.remotePath) }
        } else if (download != null && !com.illusion.app.ui.common.isOnLocalNetwork(appContext)) {
            // A local file played away from the home network: its subtitles on the server are
            // out of reach, and asking for them only buys a failed SMB connection per file.
            emptyList()
        } else {
            item.subtitlePaths.map { path -> buildSubtitleConfig(item.sourceId, path) }
        }
        val mediaItem = MediaItem.Builder()
            .setUri(uri)
            .setSubtitleConfigurations(subtitleConfigs)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(item.title).build())
            .build()

        // Next episode / Cues retry on the same player: detach it from a Surface FFmpeg drew into
        // until PlayerScreen's replacement SurfaceView attaches (see videoSurfaceGeneration).
        if (retireCpuRenderedSurface()) player.clearVideoSurface()
        // Again, not only at the top: everything between there and here suspends (settings,
        // database), and a drag started in that gap would have built a preview player on the
        // PREVIOUS file while currentItem already names this one - it then kept showing the old
        // film's frames for as long as it lingered.
        endScrubMode()
        releasePreviewPlayer()
        // The previous file's format must not be paired with this file's decoder in
        // reconcileVideoEffects - the renderer reports a new one for this file.
        videoInputFormat = null
        player.setMediaItem(mediaItem, startPositionMs)
        player.prepare()
        player.playWhenReady = autoPlay

        val episodeLabel = if (item.seasonNumber != null && item.episodeNumber != null) {
            "S${item.seasonNumber}E${item.episodeNumber} · ${item.title}"
        } else {
            null
        }

        _state.update {
            PlayerUiState(
                isLoading = true,
                title = item.title,
                episodeLabel = episodeLabel,
                // A fresh PlayerUiState() defaults both of these to 0 - on a plain load() that's
                // invisible (the seek bar isn't on screen yet), but reloadPlayer() (sharpen
                // toggle/reload-after-tainted-effects-pipeline) replaces state on an ALREADY-VISIBLE
                // seek bar showing e.g. "1:07 / 1:39:10". Leaving these at their 0 default for even
                // one recomposition put a stale currentPositionMs against a reset durationMs=0,
                // which Slider clamps to its far right end (value > valueRange.end) - looked like the
                // bar flashing to the very end and back once the real duration arrived a moment
                // later. Seeding both from what's already known (the resume position this reload was
                // called with, and the previous duration - accurate for the same file, and corrected
                // within one tick either way) keeps the bar visually stationary through the reload.
                currentPositionMs = startPositionMs,
                durationMs = it.durationMs,
                subtitlesEnabled = it.subtitlesEnabled,
                // Carried forward like every other setting-backed field here: this reconstruction
                // runs on the reload that a decoder-mode change itself triggers, so dropping it
                // snapped the UI straight back to AUTO the instant the user picked another mode.
                decoderMode = it.decoderMode,
                sharpenEnabled = it.sharpenEnabled,
                sharpenAmount = it.sharpenAmount,
                oldVideoEnhanceEnabled = it.oldVideoEnhanceEnabled,
                oldVideoEnhanceCompare = it.oldVideoEnhanceCompare,
                seekDurationMs = it.seekDurationMs,
                doubleTapSeekEnabled = it.doubleTapSeekEnabled,
                swipeSeekEnabled = it.swipeSeekEnabled,
                holdToSeekEnabled = it.holdToSeekEnabled,
                subtitleTextColor = it.subtitleTextColor,
                subtitleBackgroundOpacity = it.subtitleBackgroundOpacity,
                subtitleTextSizePercent = it.subtitleTextSizePercent,
                canMarkIntro = item.seriesStableId != null && item.seasonNumber != null,
                introMarkedEndMs = item.introEndMs,
                canMarkCredits = item.seriesStableId != null && item.seasonNumber != null,
                outroMarkedStartMs = item.outroStartMs,
                postCreditsScenes = parsePostCreditsScenes(item.postCreditsScenesMs, item.postCreditsStartMs),
                sleepTimerRemainingMs = it.sleepTimerRemainingMs,
                readyForInternalPlayback = it.readyForInternalPlayback,
                // A reload of the same file (sharpen, decoder mode, stall recovery) keeps the sheet
                // it already loaded - it is only ever loaded once per item (see
                // ensureThumbnailFramesRequested). Another item drops it with the rest of the state.
                thumbnailFrames = it.thumbnailFrames.takeIf { thumbnailsRequestedForId == item.stableId }
            )
        }

        checkNextEpisode(item)
        // The sprite is only the stand-in where the live preview is off (see constrainedDevice), so
        // only there is one asked for - it gets generated after playback ends and is there for the
        // next viewing. With the live preview no sprite is generated, and none is loaded up front:
        // loading waits for the first drag of the seek bar (previewScrubTo).
        if (constrained) generateThumbnailIfMissing(item)
    }

    /**
     * Swaps in a brand-new [ExoPlayer] instance at the same position/playing-state instead of
     * requiring the user to back out to Details and press Play again - turning sharpen on taints
     * the effects pipeline for the rest of the session (see the KDoc in [init]), and the only way
     * to actually undo that is a fresh ExoPlayer. Previously the only way to get one was the full
     * navigate-away-and-back round trip, which dropped the user back on the Details card instead of
     * where they were watching - this does the same "close and reopen" the warning dialog already
     * told them to do, just without leaving this screen at all.
     */
    // Rapid-fire reload requests (e.g. mashing the sharpen quick-toggle - each off->on edge
    // triggers a reload, see the sharpenEnabled/sharpenAmount collector in init) used to overlap:
    // reloadPlayer() swaps _player.value synchronously but finishes the actual playItem()/
    // playTrailerItem() call in a launched coroutine, so a second call arriving before that
    // coroutine ran would release()/replace the player out from under it, and the first
    // coroutine's eventual playItem() call would then hit an already-released or already-replaced
    // instance - confirmed on-device as an IllegalStateException from ExoPlayer. isReloading makes
    // overlapping requests coalesce into one follow-up reload instead of firing concurrently -
    // safe to coalesce since reloadPlayer() always reads the *current* _state.value/currentItem
    // fresh, never stale captured values.
    /**
     * Mid-playback, the buffer sometimes stops growing for good at a few percent and only a manual
     * seek gets it going again (user report, 2026-09-23). The router's NAS drops an SMB session that
     * sat idle for ~15-25 s - exactly what happens whenever the buffer is full - and SmbDataSource
     * reconnects on the next read; that normally works (seen in logcat), but a load that never makes
     * progress afterwards is not something Media3 itself ever gives up on. A seek helps because it
     * reopens the source, so this does the same automatically: BUFFERING with a bufferedPosition
     * that hasn't moved for [BUFFER_STALL_TIMEOUT_MS] rebuilds the player at the same position via
     * [reloadPlayer]. Capped at [MAX_BUFFER_STALL_RECOVERIES] in a row (reset once playback is
     * READY again) so a truly unreachable NAS ends in the normal error instead of reload loops. Stays
     * out of the way while the first-play Cues watchdog ([stallWatchdogJob]) is still armed.
     */
    private var bufferStallJob: Job? = null
    private var bufferStallRecoveries = 0

    private fun watchBufferStall() {
        bufferStallJob?.cancel()
        bufferStallJob = viewModelScope.launch {
            var lastBuffered = player.bufferedPosition
            var unchangedSinceMs = android.os.SystemClock.elapsedRealtime()
            while (isActive) {
                delay(1_000)
                val current = player
                if (current.playbackState != Player.STATE_BUFFERING) return@launch
                val now = android.os.SystemClock.elapsedRealtime()
                val buffered = current.bufferedPosition
                val waitingOnPurpose = !current.playWhenReady || cast.state.value.isCasting ||
                    isReloading || stallWatchdogJob?.isActive == true
                if (buffered != lastBuffered || waitingOnPurpose) {
                    lastBuffered = buffered
                    unchangedSinceMs = now
                    continue
                }
                if (now - unchangedSinceMs < BUFFER_STALL_TIMEOUT_MS) continue
                if (bufferStallRecoveries >= MAX_BUFFER_STALL_RECOVERIES) return@launch
                bufferStallRecoveries++
                android.util.Log.w(
                    "PlayerViewModel",
                    "Buffer stalled at ${current.currentPosition} ms (buffered to $buffered ms) - reopening, attempt $bufferStallRecoveries"
                )
                bufferStallJob = null
                reloadPlayer()
                return@launch
            }
        }
    }

    private var isReloading = false
    private var reloadRequestedAgain = false

    fun reloadPlayer() {
        if (isReloading) {
            reloadRequestedAgain = true
            return
        }
        isReloading = true

        val old = player
        val position = old.currentPosition.coerceAtLeast(0)
        // old.isPlaying (not just playWhenReady) is false during a momentary rebuffer even though
        // the user never paused anything - a reload that happened to land mid-stall (e.g. a
        // transient SMB reconnect, confirmed to occur in the wild via SmbDataSource's own retry
        // logging) would then resume paused instead of picking playback back up. playWhenReady
        // reflects actual user intent, not the decoder's instantaneous state, and survives that.
        val wasPlaying = old.playWhenReady
        val duration = old.duration.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0) ?: 0L
        val item = currentItem
        val trailerItem = currentTrailerItem
        if (item != null && !cast.state.value.isCasting) persistProgress(position, duration)

        // scrubPlayer would otherwise keep pointing at the instance released below, and the preview
        // player was built for this one's decoder mode / Cues flag.
        endScrubMode()
        releasePreviewPlayer()
        old.release()
        // Preserves whichever mode (normal / Cues-seek-disabled) the player was already in -
        // reloadPlayer() exists for the sharpen-effects pipeline, unrelated to Cues workaround
        // status, so this must not silently reset a file back to the mode that was hanging it.
        videoDecoderName = null
        videoInputFormat = null
        audioDecoderName = null
        val fresh = createPlayer(disableCuesSeek = cuesSeekDisabledForCurrentPlayer)
        attachListeners(fresh)
        // Before the swap, so PlayerScreen builds the new SurfaceView for the fresh player instead of
        // binding it to the old one first (see videoSurfaceGeneration).
        retireCpuRenderedSurface()
        _player.value = fresh
        // MediaSession's player can't be swapped in place - re-attaching rebuilds it around the
        // fresh instance so the notification keeps working after a sharpen-triggered reload.
        playbackService?.attachPlayer(fresh)
        attachInitialVideoEffects(fresh, effectsKeyOf(item, trailerItem))

        viewModelScope.launch {
            when {
                item != null -> playItem(item, position, wasPlaying)
                trailerItem != null -> playTrailerItem(trailerItem, position, wasPlaying)
            }
            isReloading = false
            if (reloadRequestedAgain) {
                reloadRequestedAgain = false
                reloadPlayer()
            }
        }
    }

    /**
     * Plays the trailer file found next to [item] during scanning, not [item] itself. Deliberately
     * leaves `currentItem`/`nextEpisode` unset - a trailer isn't a library item in its own right, so
     * watch-progress persistence, autoplay-next and skip-intro (all gated on `currentItem`) simply
     * no-op for the duration, which is the correct behavior here.
     */
    private fun loadTrailer(item: MediaItemEntity) {
        if (item.trailerPath == null) {
            _state.update { it.copy(error = "Трейлер не найден", isLoading = false) }
            return
        }
        currentItem = null
        currentTrailerItem = item
        nextEpisode = null
        // Trailers always play internally with no player-mode gate (see load()'s own comment) -
        // nothing else on this path ever sets this true the way playInternally() does for the main
        // item, so without it the video surface never renders even though playback itself starts
        // fine (confirmed: black screen, audio playing).
        _state.update { it.copy(readyForInternalPlayback = true) }
        playTrailerItem(item, startPositionMs = 0L, autoPlay = true)
    }

    private fun playTrailerItem(item: MediaItemEntity, startPositionMs: Long, autoPlay: Boolean) {
        val path = item.trailerPath ?: return
        // Same as in playItem: nothing from the previous file may outlive it. A trailer has no
        // sprite of its own, and the state rebuilt below drops the main item's.
        endScrubMode()
        releasePreviewPlayer()
        previewPlayerFailed = false
        thumbnailLoadJob?.cancel()
        thumbnailsRequestedForId = null
        val uri = SmbMediaUri.build(item.sourceId, path, item.trailerSizeBytes ?: -1L)
        val mediaItem = MediaItem.Builder()
            .setUri(uri)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(item.title).build())
            .build()
        if (retireCpuRenderedSurface()) player.clearVideoSurface()
        videoInputFormat = null
        player.setMediaItem(mediaItem, startPositionMs)
        player.prepare()
        player.playWhenReady = autoPlay
        _state.update {
            PlayerUiState(
                isLoading = true,
                title = "${item.title} — трейлер",
                subtitlesEnabled = it.subtitlesEnabled,
                // Carried forward like every other setting-backed field here: this reconstruction
                // runs on the reload that a decoder-mode change itself triggers, so dropping it
                // snapped the UI straight back to AUTO the instant the user picked another mode.
                decoderMode = it.decoderMode,
                sharpenEnabled = it.sharpenEnabled,
                sharpenAmount = it.sharpenAmount,
                oldVideoEnhanceEnabled = it.oldVideoEnhanceEnabled,
                oldVideoEnhanceCompare = it.oldVideoEnhanceCompare,
                seekDurationMs = it.seekDurationMs,
                doubleTapSeekEnabled = it.doubleTapSeekEnabled,
                swipeSeekEnabled = it.swipeSeekEnabled,
                holdToSeekEnabled = it.holdToSeekEnabled,
                subtitleTextColor = it.subtitleTextColor,
                subtitleBackgroundOpacity = it.subtitleBackgroundOpacity,
                subtitleTextSizePercent = it.subtitleTextSizePercent,
                sleepTimerRemainingMs = it.sleepTimerRemainingMs,
                // Missing here (unlike playItem's own reconstruction, which explicitly carries
                // this forward) meant every trailer playback silently reset it to the class
                // default of false - the video surface never became "ready" from the UI's
                // perspective, so it stayed black while ExoPlayer itself decoded/played audio
                // completely normally underneath, invisible to anything gating on this flag.
                readyForInternalPlayback = it.readyForInternalPlayback
            )
        }
    }

    private suspend fun completedDownload(stableId: String): DownloadEntity? {
        val download = downloadRepository.getForItem(stableId) ?: return null
        if (download.status != DownloadStatus.COMPLETED) return null
        return download.takeIf { DownloadStorage.exists(appContext, it.contentUri.toUri()) }
    }

    /** Intent to hand [item] off to an external video player app - null if there's no compatible app or its SMB source no longer exists. */
    /** Returns null (never an unresolvable [Intent]) if the pinned app is gone (uninstalled since
     * it was chosen in Settings) or, with no pinned app, nothing on the device declares itself able
     * to view smb://-scheme content at all - `resolveActivity` is what ACTION_VIEW's own dispatch
     * uses internally, so this mirrors exactly what startActivity would actually do rather than
     * guessing. Without this check, [load]'s "fall through to internal playback" comment was a lie -
     * a stale/uninstalled pinned package, or a fresh device with no SMB-capable player installed at
     * all, produced an Intent that resolved to nothing, and startActivity's resulting
     * ActivityNotFoundException just dumped the user out to a "no app found" toast and back to
     * Details instead of ever reaching internal playback. */
    private fun Intent.resolvesToRealApp(): Boolean =
        resolveActivity(appContext.packageManager) != null

    private suspend fun resolveExternalPlayerIntent(item: MediaItemEntity): Intent? {
        val packageName = settingsRepository.externalPlayerPackage.first()
        val download = completedDownload(item.stableId)
        val intent = if (download != null) {
            ExternalPlayer.forDownload(download.contentUri, item.title, packageName)
        } else {
            // Not downloaded - no real local Uri exists for an external app to read directly, so
            // StreamingService re-serves this SMB file over a loopback-only HTTP url instead of a
            // literal smb:// one (see ExternalPlayer's own KDoc for why that raw scheme approach
            // didn't actually work for anything but VLC/MX Player).
            smbSourceRepository.getById(item.sourceId) ?: return null
            val streamUrl = com.illusion.app.data.player.StreamingService.streamUrl(
                appContext, item.sourceId, item.filePath, item.sizeBytes
            )
            ExternalPlayer.forUrl(streamUrl.toUri(), item.title, packageName)
        }
        return intent.takeIf { it.resolvesToRealApp() }
    }

    /**
     * No more proactive whole-library background scan (removed [com.illusion.app.work.ThumbnailGenerationWorker]) -
     * a sprite is generated lazily the first time each item is opened, and cached from then on.
     * Can't generate it synchronously right here though: by this point [PlaybackActivity.isActive]
     * is already true for *this* item's own playback (set in [playItem] just before this is
     * called), and [com.illusion.app.data.scan.ThumbnailGenerator] deliberately no-ops while any
     * playback is active - it shares the one hardware video decoder with real playback and
     * contending for it was confirmed on-device to blank the video. So a missing sprite instead
     * just kicks off [generateThumbnailIfMissing] (runs on an application-scoped coroutine, not
     * [viewModelScope], so it survives this screen closing) - it'll actually generate once
     * PlaybackActivity.isActive goes back to false, i.e. once nothing is playing. This session's
     * own scrub bar simply has no preview thumbnails; the next time this item is opened, it will.
     *
     * Since the live preview (see [previewScrubTo]) the sprite is only its stand-in, so this no
     * longer runs when a file is opened: [ensureThumbnailFramesRequested] calls it on the first
     * seek-bar drag that the live preview can't serve, once per item.
     */
    private suspend fun loadThumbnailFrames(item: MediaItemEntity) {
        val stableId = item.stableId
        val frames = withContext(Dispatchers.IO) {
            val sprite = thumbnailRepository.getForItem(stableId) ?: run {
                // Only where the sprite is the preview this device actually uses - while casting
                // from a phone an existing sprite is shown, but none is made for the occasion.
                if (constrainedDevice) generateThumbnailIfMissing(item)
                return@withContext null
            }
            if (sprite.columns <= 0 || sprite.frameWidth <= 0 || sprite.frameHeight <= 0 || sprite.frameCount <= 0) {
                return@withContext null
            }
            val sheet = BitmapFactory.decodeFile(sprite.filePath) ?: return@withContext null
            ThumbnailFrames(
                sheet = sheet.asImageBitmap(),
                columns = sprite.columns,
                frameWidth = sprite.frameWidth,
                frameHeight = sprite.frameHeight,
                frameCount = sprite.frameCount,
                intervalMs = sprite.intervalMs
            )
        }
        if (frames != null && currentItem?.stableId == stableId) {
            _state.update { it.copy(thumbnailFrames = frames) }
        }
    }

    /** Item whose sprite has been asked for (found or not) - see [ensureThumbnailFramesRequested]. */
    private var thumbnailsRequestedForId: String? = null
    private var thumbnailLoadJob: Job? = null

    /**
     * Loads the sprite sheet the first time it is actually needed for the current item, and only
     * then: a phone with the live preview never decodes it at all (it is ~23 MB of pixels). The
     * old sheet of a previous item is not recycled by hand - a frame still being drawn could be
     * using it - it just loses its last reference when [playItem] rebuilds the state.
     */
    private fun ensureThumbnailFramesRequested() {
        val item = currentItem ?: return
        if (thumbnailsRequestedForId == item.stableId) return
        thumbnailsRequestedForId = item.stableId
        thumbnailLoadJob?.cancel()
        thumbnailLoadJob = viewModelScope.launch { loadThumbnailFrames(item) }
    }

    private suspend fun checkNextEpisode(item: MediaItemEntity) {
        val seriesId = item.seriesStableId
        val next = if (seriesId != null) {
            val episodes = libraryRepository.observeEpisodes(seriesId).first()
            val currentIndex = episodes.indexOfFirst { it.stableId == item.stableId }
            if (currentIndex < 0) {
                null
            } else if (com.illusion.app.ui.common.isOnLocalNetwork(appContext)) {
                episodes.getOrNull(currentIndex + 1)
            } else {
                // Away from the home network only downloaded episodes can play: the next one is
                // the next DOWNLOADED one, so autoplay and the "next episode" button skip over
                // the gaps instead of opening a file that ends in an SMB error.
                episodes.drop(currentIndex + 1).firstOrNull { completedDownload(it.stableId) != null }
            }
        } else {
            null
        }
        nextEpisode = next
        _state.update { it.copy(hasNextEpisode = next != null) }
    }

    private fun onPlaybackEnded() {
        persistProgress(player.duration.coerceAtLeast(0), player.duration.coerceAtLeast(0))
        if (nextEpisode != null) playNext()
    }

    fun playNext() {
        val next = nextEpisode ?: return
        load(next.stableId)
    }

    fun togglePlayPause() {
        if (cast.state.value.isCasting) { cast.castTogglePlayPause(); return }
        if (player.isPlaying) player.pause() else player.play()
    }

    fun seekBy(deltaMs: Long) {
        if (cast.state.value.isCasting) { cast.castSeekBy(deltaMs); return }
        val duration = player.duration.takeIf { it != C.TIME_UNSET } ?: Long.MAX_VALUE
        player.seekTo((player.currentPosition + deltaMs).coerceIn(0, duration))
    }

    fun seekTo(positionMs: Long) {
        if (cast.state.value.isCasting) { cast.castSeekTo(positionMs); return }
        player.seekTo(positionMs.coerceAtLeast(0))
    }

    // Live scrubbing, the way MX Player does it: while the finger is on the seek bar (or swiping
    // across the picture) the player itself jumps to where the finger is, so the preview is the
    // real frame, for any file, on its very first playback - the pre-cut sprite sheet could only
    // ever exist from the second viewing on (user: "я хочу смотреть, а не ждать превью").
    // Media3's scrubbing mode drops the audio track and skips codec flushes between seeks;
    // CLOSEST_SYNC on top makes every jump land on a keyframe instead of decoding up to the exact
    // millisecond, which over SMB on a 4K remux is the difference between a frame and a spinner.
    // Seeks are throttled here: each one is a new read on the NAS.
    private var scrubPlayer: ExoPlayer? = null
    private var scrubSavedSeekParameters: androidx.media3.exoplayer.SeekParameters? = null
    private var scrubTargetMs: Long? = null
    private var scrubJob: Job? = null

    fun scrubTo(positionMs: Long) {
        if (cast.state.value.isCasting) return
        val p = player
        if (scrubPlayer !== p) {
            scrubPlayer = p
            scrubSavedSeekParameters = p.seekParameters
            p.setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC)
            p.isScrubbingModeEnabled = true
        }
        scrubTargetMs = positionMs
        if (scrubJob?.isActive == true) return
        scrubJob = viewModelScope.launch {
            while (true) {
                val target = scrubTargetMs ?: break
                scrubTargetMs = null
                val duration = p.duration.takeIf { it != C.TIME_UNSET } ?: Long.MAX_VALUE
                p.seekTo(target.coerceIn(0, duration))
                delay(SCRUB_SEEK_INTERVAL_MS)
            }
        }
    }

    // Mini preview above the seek bar (what the user actually meant by "как в MX"): a SECOND,
    // video-only player on the same file, paused, in scrubbing mode, drawing into a small
    // SurfaceView over the bar while the main picture keeps playing. Real frames for any file from
    // the first viewing, no sprite sheet to prepare. It is a persistent decoder instance, not the
    // hundreds of configure() calls a MediaMetadataRetriever loop makes (that is what starved the
    // main player - see PlaybackActivity). Tiny buffer: it only ever needs the keyframe under the
    // finger, and everything it reads competes with playback for the same NAS link.
    private val _previewPlayer = MutableStateFlow<ExoPlayer?>(null)
    val previewPlayer: StateFlow<ExoPlayer?> = _previewPlayer.asStateFlow()
    private var previewForItemId: String? = null
    private var previewTargetMs: Long? = null
    private var previewSeekJob: Job? = null
    private var previewReleaseJob: Job? = null

    /** The preview player failed on this file - not rebuilt on every drag event, the sprite or the bare time label stands in until the file changes or reloads. */
    private var previewPlayerFailed = false

    fun previewScrubTo(positionMs: Long) {
        // No second decoder on a constrained device (see constrainedDevice), none while casting
        // (the local player is idle, the picture is on the TV). The sprite sheet is the preview
        // there, loaded on this first drag rather than when the file is opened.
        if (cast.state.value.isCasting || constrainedDevice || previewPlayerFailed) {
            ensureThumbnailFramesRequested()
            return
        }
        val mediaItem = player.currentMediaItem ?: return
        previewReleaseJob?.cancel()
        val itemId = currentItem?.stableId
        if (_previewPlayer.value == null || previewForItemId != itemId) {
            releasePreviewPlayer()
            previewForItemId = itemId
            _previewPlayer.value = ExoPlayer.Builder(
                appContext,
                com.illusion.app.data.player.IllusionRenderersFactory(appContext, decoderModeForCurrentPlayer, sharpenAmountProvider = { 0f })
            )
                .setMediaSourceFactory(
                    DefaultDataSource.Factory(appContext, dataSourceFactory).let { dsf ->
                        DefaultMediaSourceFactory(
                            appContext,
                            com.illusion.app.data.player.IllusionExtractorsFactory(cuesSeekDisabledForCurrentPlayer, dsf)
                        ).setDataSourceFactory(dsf)
                    }
                )
                .setLoadControl(
                    androidx.media3.exoplayer.DefaultLoadControl.Builder()
                        .setBufferDurationsMs(500, 1_000, 0, 0)
                        .build()
                )
                .build()
                .apply {
                    trackSelectionParameters = trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                        .build()
                    setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC)
                    isScrubbingModeEnabled = true
                    playWhenReady = false
                    // A preview that can't decode (no second decoder instance to be had, a read
                    // error) must not sit there holding its decoder and SMB connection.
                    addListener(object : Player.Listener {
                        override fun onPlayerError(error: PlaybackException) {
                            android.util.Log.w("PlayerViewModel", "Preview player error", error)
                            if (_previewPlayer.value === this@apply) {
                                previewPlayerFailed = true
                                releasePreviewPlayer()
                            }
                        }
                    })
                    setMediaItem(
                        mediaItem.buildUpon().setSubtitleConfigurations(emptyList()).build(),
                        positionMs.coerceAtLeast(0)
                    )
                    prepare()
                }
            return
        }
        val p = _previewPlayer.value ?: return
        previewTargetMs = positionMs
        if (previewSeekJob?.isActive == true) return
        previewSeekJob = viewModelScope.launch {
            while (true) {
                val target = previewTargetMs ?: break
                previewTargetMs = null
                p.seekTo(target.coerceAtLeast(0))
                delay(SCRUB_SEEK_INTERVAL_MS)
            }
        }
    }

    /**
     * Drag over: the preview player lingers for the next drag, then gives its decoder back.
     * Called for every way the preview can leave the screen, not only the slider's own "finished"
     * callback - that one never arrives when the controls auto-hide or PiP starts with the finger
     * still on the bar, and the player then lived (decoder, SMB connection) until the screen
     * closed. So it may be called repeatedly: a countdown already running is left alone.
     */
    fun previewScrubEnd() {
        if (_previewPlayer.value == null || previewReleaseJob?.isActive == true) return
        previewReleaseJob = viewModelScope.launch {
            delay(PREVIEW_PLAYER_LINGER_MS)
            releasePreviewPlayer()
        }
    }

    private fun releasePreviewPlayer() {
        previewSeekJob?.cancel()
        previewSeekJob = null
        previewTargetMs = null
        _previewPlayer.value?.release()
        _previewPlayer.value = null
        previewForItemId = null
    }

    /**
     * Takes the main player out of scrubbing mode (which has its audio switched off) without
     * seeking anywhere. Every way out of the swipe gesture has to end here, not only a finished
     * drag: the gesture layer leaving the screen (lock, PiP), the file changing, the player being
     * rebuilt or a cast starting mid-swipe all used to leave either this player muted or
     * [scrubPlayer] pointing at a released instance.
     */
    private fun endScrubMode() {
        scrubJob?.cancel()
        scrubJob = null
        scrubTargetMs = null
        scrubPlayer?.let { p ->
            p.isScrubbingModeEnabled = false
            scrubSavedSeekParameters?.let(p::setSeekParameters)
        }
        scrubPlayer = null
    }

    /** The swipe was torn down without its drag-end/cancel callback - see [endScrubMode]. Stays where the last scrub step put it. */
    fun scrubCancel() = endScrubMode()

    // A second init block, placed after the scrub/preview fields on purpose: viewModelScope runs a
    // collector inline up to its first suspension, and these touch properties that the first init
    // block (declared above them) would still see uninitialised.
    init {
        viewModelScope.launch {
            constrainedDeviceFlow.collect { constrained ->
                constrainedDevice = constrained
                if (constrained) releasePreviewPlayer()
                reconcileVideoEffects()
            }
        }
        viewModelScope.launch {
            // distinctUntilChanged: the DataStore flow re-emits on a write to ANY preference, and
            // each emission here lifts the reload cap below.
            settingsRepository.oldVideoEnhanceEnabled.distinctUntilChanged().collect { enabled ->
                enhanceEnabledValue = enabled
                if (!enabled) enhanceCompareValue = false
                _state.update {
                    it.copy(oldVideoEnhanceEnabled = enabled, oldVideoEnhanceCompare = it.oldVideoEnhanceCompare && enabled)
                }
                // The user's own change is a new decision, not a repeat of the last one.
                effectsReloads = 0
                reconcileVideoEffects()
                redrawPausedFrame()
            }
        }
        viewModelScope.launch {
            cast.state.map { it.isCasting }.distinctUntilChanged().collect { casting ->
                if (casting) {
                    releasePreviewPlayer()
                    endScrubMode()
                }
            }
        }
    }

    /** Finger lifted: back to ordinary playback, landing exactly on [positionMs]. */
    fun scrubEnd(positionMs: Long) {
        endScrubMode()
        if (cast.state.value.isCasting) { cast.castSeekTo(positionMs); return }
        val duration = player.duration.takeIf { it != C.TIME_UNSET } ?: Long.MAX_VALUE
        player.seekTo(positionMs.coerceIn(0, duration))
    }

    fun skipIntro() {
        currentItem?.introEndMs?.let { seekTo(it) }
    }

    /**
     * Manual stand-in for audio-fingerprint auto-detection (not built yet - see
     * LibraryRepository.markIntroEnd): the user taps this at the moment the intro actually ends,
     * marking 0..currentPosition as the intro for this episode and, via the repository, every
     * other episode in the same season. Updates [currentItem] in memory too so the skip-intro
     * banner can react without waiting for a reload.
     */
    fun markIntroEnd() {
        val item = currentItem ?: return
        val positionMs = player.currentPosition.coerceAtLeast(0)
        currentItem = item.copy(introStartMs = 0L, introEndMs = positionMs)
        _state.update { it.copy(introMarkedEndMs = positionMs) }
        viewModelScope.launch {
            libraryRepository.markIntroEnd(item, positionMs)
        }
    }

    /** Undoes [markIntroEnd] for the whole season, in case it was marked at the wrong spot. */
    fun clearIntroMarkers() {
        val item = currentItem ?: return
        currentItem = item.copy(introStartMs = null, introEndMs = null)
        _state.update { it.copy(introMarkedEndMs = null, showSkipIntro = false) }
        viewModelScope.launch {
            libraryRepository.clearIntroMarkers(item)
        }
    }

    /** Mirrors [markIntroEnd] but for the credits at the end of an episode - only a start position is marked, since credits run to EOF. */
    fun markCreditsStart() {
        val item = currentItem ?: return
        val positionMs = player.currentPosition.coerceAtLeast(0)
        currentItem = item.copy(outroStartMs = positionMs)
        _state.update { it.copy(outroMarkedStartMs = positionMs) }
        viewModelScope.launch {
            libraryRepository.markCreditsStart(item, positionMs)
        }
    }

    /**
     * Adds the current position as the start of a post-credits scene of this title - a film can
     * have several, so a second mark adds a scene rather than moving the first. Per item, not per
     * season: it's a property of this one film (see [MediaItemEntity.postCreditsScenesMs]).
     */
    fun markPostCreditsStart() {
        val positionMs = player.currentPosition.coerceAtLeast(0)
        // A mark right on top of an existing one replaces it instead of piling up next to it.
        val scenes = _state.value.postCreditsScenes
            .filter { kotlin.math.abs(it.startMs - positionMs) > SAME_SCENE_TOLERANCE_MS }
            .plus(PostCreditsScene(positionMs))
            .sortedBy { it.startMs }
        applyPostCreditsScenes(scenes)
    }

    fun clearPostCreditsMarker() {
        applyPostCreditsScenes(emptyList())
    }

    private fun applyPostCreditsScenes(scenes: List<PostCreditsScene>) {
        val item = currentItem ?: return
        currentItem = item.copy(
            postCreditsStartMs = scenes.firstOrNull()?.startMs,
            postCreditsScenesMs = encodePostCreditsScenes(scenes)
        )
        _state.update {
            it.copy(postCreditsScenes = scenes, showSkipToPostCredits = if (scenes.isEmpty()) false else it.showSkipToPostCredits)
        }
        viewModelScope.launch { libraryRepository.setPostCreditsScenes(item, scenes) }
    }

    /** Jumps to the next post-credits scene ahead of the current position - what the banner's own button does. */
    fun skipToPostCredits() {
        val positionMs = player.currentPosition
        _state.value.postCreditsScenes.firstOrNull { it.startMs > positionMs }?.let { seekTo(it.startMs) }
    }


    /** Undoes [markCreditsStart] for the whole season. */
    fun clearOutroMarker() {
        val item = currentItem ?: return
        currentItem = item.copy(outroStartMs = null)
        _state.update { it.copy(outroMarkedStartMs = null, showSkipCredits = false) }
        viewModelScope.launch {
            libraryRepository.clearOutroMarker(item)
        }
    }

    private var sleepTimerJob: Job? = null

    /** Starts (or replaces) a countdown that pauses playback once it reaches zero - not tied to any particular item, so it survives autoplay-to-next-episode same as playbackSpeed. */
    fun setSleepTimer(durationMs: Long) {
        sleepTimerJob?.cancel()
        _state.update { it.copy(sleepTimerRemainingMs = durationMs) }
        sleepTimerJob = viewModelScope.launch {
            var remaining = durationMs
            while (remaining > 0) {
                delay(1000)
                remaining -= 1000
                _state.update { it.copy(sleepTimerRemainingMs = remaining.coerceAtLeast(0)) }
            }
            player.pause()
            _state.update { it.copy(sleepTimerRemainingMs = null) }
        }
    }

    fun cancelSleepTimer() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        _state.update { it.copy(sleepTimerRemainingMs = null) }
    }

    fun setPlaybackSpeed(speed: Float) {
        player.setPlaybackSpeed(speed)
        _state.update { it.copy(playbackSpeed = speed) }
    }

    fun selectAudioTrack(option: TrackOption) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(option.group.mediaTrackGroup, option.trackIndexInGroup))
            .build()
    }

    fun selectSubtitleTrack(option: TrackOption?) {
        val builder = player.trackSelectionParameters.buildUpon()
        if (option == null) {
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            _state.update { it.copy(subtitlesEnabled = false) }
        } else {
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .setOverrideForType(TrackSelectionOverride(option.group.mediaTrackGroup, option.trackIndexInGroup))
            _state.update { it.copy(subtitlesEnabled = true) }
        }
        player.trackSelectionParameters = builder.build()
    }

    /**
     * Diagnostic snapshot of the currently rendered video track - used to verify HDR10/DV actually
     * negotiated on-device. Also flags Dolby Vision Profile 7 specifically: it's DV's only
     * dual-layer profile (a low-res enhancement-layer stream + RPU on top of the base layer), and
     * this app can never composite that layer even in principle - Media3's own MP4/MKV extractors
     * only ever parse the `dvcC`/`dvvC` config box for a codec string (verified by decompiling
     * media3-container 1.11.0's `DolbyVisionConfig.java` - it stops after profile/level, never
     * reads `el_present_flag` or an EL track), and AOSP's own HDR docs confirm BL+EL concatenation
     * requires a vendor-supplied "Dolby-Vision capable MediaExtractor" that only the platform
     * `android.media.MediaExtractor` can hand off to - not available through ExoPlayer's Java
     * extractors, which is all this app's custom SmbDataSource pipeline uses. True either on the
     * phone or the Xiaomi TV box, regardless of that box's decoder chip. Profile 7 still plays -
     * MediaCodec decodes the base layer like any other HEVC track - just without the EL detail.
     */
    fun setDecoderMode(mode: com.illusion.app.domain.model.DecoderMode) {
        viewModelScope.launch { settingsRepository.setDecoderMode(mode) }
    }

    fun currentVideoFormatSummary(): String = buildVideoFormatSummary(
        player = player,
        item = currentItem ?: currentTrailerItem,
        videoDecoderName = videoDecoderName,
        audioDecoderName = audioDecoderName,
        audioTracks = _state.value.audioTracks,
        subtitleTracks = _state.value.subtitleTracks,
        enhanceDiagnostics = enhanceDiagnostics()
    )

    private var batteryReadAtMs = 0L
    private var batteryLine = ""

    /** Sticky-broadcast lookup, so no receiver stays registered; cached because the overlay text is rebuilt twice a second while open. */
    private fun batteryDiagnostics(): String {
        val now = android.os.SystemClock.elapsedRealtime()
        if (batteryLine.isNotEmpty() && now - batteryReadAtMs < 5_000) return batteryLine
        batteryReadAtMs = now
        val battery = runCatching {
            appContext.registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val tenths = battery?.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val level = battery?.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val thermal = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            (appContext.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)?.currentThermalStatus
        } else {
            null
        }
        batteryLine = buildString {
            append("Батарея: ")
            append(if (tenths != Int.MIN_VALUE) "%.1f °C".format(tenths / 10f) else "температура неизвестна")
            if (level >= 0) append(", заряд $level%")
            // 0 = none ... 6 = shutdown (PowerManager.THERMAL_STATUS_*).
            if (thermal != null) append(", троттлинг $thermal из 6")
        }
        return batteryLine
    }

    /** The "old video" upscaler's block of the diagnostic overlay: whether it runs and why not, sizes, shader time, dropped frames, battery. */
    private fun enhanceDiagnostics(): String = buildString {
        val format = videoInputFormat ?: player.videoFormat
        val refusal = enhanceRefusal(format, videoDecoderName)
        appendLine("Улучшение старого видео")
        val attached = attachedEffectsKind == VideoEffectsKind.ENHANCE
        when {
            attached && enhanceStats.framesDrawn > 0 && enhanceStats.passthrough ->
                appendLine("Состояние: подключено, но кадр пропускается без изменений (HDR или высокое разрешение)")
            attached && refusal == null && enhanceStats.framesDrawn > 0 ->
                appendLine("Состояние: работает" + if (enhanceCompareValue) " (сравнение: слева улучшено, справа как было)" else "")
            attached && refusal == null -> appendLine("Состояние: подключено, кадров пока не было")
            attached -> appendLine("Состояние: отключается - $refusal")
            refusal == null -> appendLine("Состояние: положено, но не подключено (ожидается перезапуск плеера)")
            else -> appendLine("Состояние: не работает - $refusal")
        }
        if (attached && enhanceStats.framesDrawn > 0) {
            appendLine(
                "Размер кадра: ${enhanceStats.inputWidth}x${enhanceStats.inputHeight} -> " +
                    "${enhanceStats.outputWidth}x${enhanceStats.outputHeight}"
            )
            if (enhanceStats.timedFrames > 0) {
                appendLine("Шейдер: в среднем ${"%.2f".format(enhanceStats.averageDrawMs)} мс на кадр (замеров: ${enhanceStats.timedFrames})")
            }
            appendLine("Обработано кадров: ${enhanceStats.framesDrawn}")
        }
        appendLine("Эффекты плеера: " + when (attachedEffectsKind) {
            VideoEffectsKind.NONE -> "нет"
            VideoEffectsKind.SHARPEN -> "резкость"
            VideoEffectsKind.ENHANCE -> "улучшение"
        })
        // Counters of the renderer itself; whether the effects path fills them the same way as the
        // direct one is not known, hence the separate sum from the analytics callback next to them.
        val counters = player.videoDecoderCounters
        if (counters != null) {
            counters.ensureUpdated()
            appendLine(
                "Кадры: показано ${counters.renderedOutputBufferCount}, пропущено ${counters.droppedBufferCount} " +
                    "(подряд до ${counters.maxConsecutiveDroppedBufferCount}), по событиям плеера $droppedVideoFrames"
            )
            if (counters.videoFrameProcessingOffsetCount > 0) {
                val averageMs = counters.totalVideoFrameProcessingOffsetUs / counters.videoFrameProcessingOffsetCount / 1000f
                appendLine("Запас до показа кадра: в среднем ${"%.1f".format(averageMs)} мс")
            }
        } else {
            appendLine("Кадры: пропущено по событиям плеера $droppedVideoFrames")
        }
        append(batteryDiagnostics())
    }

    fun retry() {
        _state.update { it.copy(error = null) }
        currentItem?.let { load(it.stableId) }
        currentTrailerItem?.let { load(it.stableId, playTrailer = true) }
    }

    private fun updateTracksFromPlayer(tracks: Tracks) {
        val (audio, subtitles) = trackOptionsFrom(tracks)
        _state.update { it.copy(audioTracks = audio, subtitleTracks = subtitles) }
        videoAspectRatioFrom(tracks)?.let { ratio -> _state.update { it.copy(videoAspectRatio = ratio) } }
    }

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = viewModelScope.launch {
            while (isActive) {
                val cast = cast.state.value
                val position = if (cast.isCasting) cast.positionMs else player.currentPosition.coerceAtLeast(0)
                val duration = if (cast.isCasting) cast.durationMs else player.duration.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0) ?: 0L
                val buffered = player.bufferedPosition.coerceAtLeast(0)
                _state.update {
                    it.copy(
                        currentPositionMs = position,
                        isPlaying = if (cast.isCasting) cast.isPlaying else it.isPlaying,
                        // A freshly created ExoPlayer (reloadPlayer(), e.g. from the sharpen
                        // toggle) reports duration as C.TIME_UNSET - coerced to 0 above - until it
                        // actually reads the container's metadata, which is a real network round
                        // trip over SmbDataSource, not instant. Ticking through a real, large
                        // currentPositionMs (position preserved across the reload) against a
                        // momentarily-0 durationMs isn't just briefly wrong data - the seek bar's
                        // valueRange is 0..durationMs, so it visibly snapped to the far right end
                        // for however many 500ms ticks metadata took to arrive, then back once the
                        // real duration landed. Keeping the last known non-zero duration instead of
                        // regressing to 0 makes that transition invisible - the real value (same
                        // file, so unchanged) arrives a tick or two later regardless.
                        durationMs = if (duration > 0) duration else it.durationMs,
                        bufferedPositionMs = buffered,
                        showSkipIntro = isWithinIntro(position),
                        showSkipCredits = isWithinOutro(position),
                        showSkipToPostCredits = isBeforePostCredits(position)
                    )
                }
                maybeSaveProgress(position, duration)
                delay(500)
            }
        }
    }

    private fun stopTicker() {
        tickerJob?.cancel()
    }

    private fun isWithinIntro(positionMs: Long): Boolean {
        val start = currentItem?.introStartMs ?: return false
        val end = currentItem?.introEndMs ?: return false
        return positionMs in start..end
    }

    /**
     * No upper bound needed (credits run to EOF) - gated on there actually being a next episode to
     * skip to, otherwise the banner would offer to "skip" into nothing. A title with a marked
     * post-credits scene still ahead suppresses it: skipping to the next episode there would jump
     * straight past the very scene the marker exists for.
     */
    private fun isWithinOutro(positionMs: Long): Boolean {
        val start = currentItem?.outroStartMs ?: return false
        if (isBeforePostCredits(positionMs)) return false
        return positionMs >= start && nextEpisode != null
    }

    /**
     * True while the credits are rolling and a marked post-credits scene is still ahead - the
     * window where "к сцене после титров" is the useful action. Without a marked credits start to
     * anchor to, the banner appears [POST_CREDITS_BANNER_LEAD_MS] before the scene itself, which
     * is about how long a film's credits run.
     */
    private fun isBeforePostCredits(positionMs: Long): Boolean {
        val scenes = _state.value.postCreditsScenes
        if (scenes.none { it.startMs > positionMs }) return false
        // While a scene itself is on screen, offering to jump to the next one would be an
        // invitation to skip what the marker exists for. A hand-marked scene has no known end,
        // so it's given a typical scene's length.
        val insideScene = scenes.any { scene ->
            positionMs >= scene.startMs && positionMs < (scene.endMs ?: (scene.startMs + UNKNOWN_SCENE_LENGTH_MS))
        }
        if (insideScene) return false
        val from = currentItem?.outroStartMs ?: (scenes.first().startMs - POST_CREDITS_BANNER_LEAD_MS)
        return positionMs >= from
    }

    private fun maybeSaveProgress(position: Long, duration: Long) {
        val now = System.currentTimeMillis()
        if (now - lastSavedAtMs < 5000) return
        lastSavedAtMs = now
        persistProgress(position, duration)
    }

    private fun persistProgress(position: Long, duration: Long) {
        val item = currentItem ?: return
        // Ничего не записываем, пока воспроизведение не началось: длительность ещё неизвестна, а
        // позиция нулевая. Раньше такая пустая запись затирала реальный прогресс - достаточно было
        // открыть фильм, файл которого сейчас не читается с сервера, и сохранённые «38%» менялись
        // на ноль без длительности. Карточка в «Продолжить просмотр» после этого теряла и полоску,
        // и подпись с остатком времени, потому что и то и другое считается от длительности.
        if (duration <= 0 || position <= 0) return
        val watched = position >= duration - 5000
        viewModelScope.launch {
            watchProgressRepository.updateProgress(item.stableId, position, duration, watched, System.currentTimeMillis())
        }
    }

    override fun onCleared() {
        // GestureLayer's onDispose can still call scrubCancel() after this - it must not find a
        // scrubPlayer that points at the instance released below.
        endScrubMode()
        releasePreviewPlayer()
        PlaybackActivity.isActive = false
        val item = currentItem
        if (item != null) {
            val cast = cast.state.value
            val position = if (cast.isCasting) cast.positionMs else player.currentPosition.coerceAtLeast(0)
            val duration = if (cast.isCasting) cast.durationMs else player.duration.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0) ?: 0L
            // Та же защита, что и в persistProgress - выход из плеера, который так и не начал
            // играть (ошибка чтения файла, закрытие на буферизации), не должен стирать прогресс.
            if (duration > 0 && position > 0) {
                val watched = position >= duration - 5000
                persistFinalWatchProgress(item.stableId, position, duration, watched, System.currentTimeMillis())
            }
        }
        cast.release()
        if (playbackServiceStarted) {
            playbackService?.detachPlayer()
            runCatching { appContext.unbindService(playbackServiceConnection) }
            appContext.stopService(Intent(appContext, com.illusion.app.data.player.PlaybackService::class.java))
        }
        player.release()
    }

    companion object {
        /** Platform decoders that turn MPEG-4 Advanced Simple Profile (DivX/XviD) into broken macroblocks - see [PlayerUiState.videoCodecPoorlySupported]. */
        private val PLATFORM_ASP_BROKEN_DECODERS = setOf("c2.android.mpeg4.decoder", "OMX.google.mpeg4.decoder")

        /** How long a first-ever play is allowed to sit in BUFFERING at/near its start position before [playItem] assumes it's the Cues-table hang, not just a slow network - generous on purpose since falsely tripping it permanently disables seeking for that file. */
        private const val STALL_WATCHDOG_TIMEOUT_MS = 30_000L

        /** How long BUFFERING may go without the buffer growing at all before [watchBufferStall] reopens the file. */
        private const val BUFFER_STALL_TIMEOUT_MS = 12_000L

        private const val MAX_BUFFER_STALL_RECOVERIES = 3

        /** How early the post-credits banner shows when the credits themselves weren't marked. */
        private const val POST_CREDITS_BANNER_LEAD_MS = 8 * 60 * 1000L
        private const val UNKNOWN_SCENE_LENGTH_MS = 90 * 1000L
        private const val SAME_SCENE_TOLERANCE_MS = 5 * 1000L

        fun factory(
            libraryRepository: LibraryRepository,
            watchProgressRepository: WatchProgressRepository,
            thumbnailRepository: ThumbnailRepository,
            generateThumbnailIfMissing: (MediaItemEntity) -> Unit,
            persistFinalWatchProgress: (stableId: String, positionMs: Long, durationMs: Long, watched: Boolean, updatedAtMs: Long) -> Unit,
            settingsRepository: SettingsRepository,
            dataSourceFactory: SmbDataSourceFactory,
            downloadRepository: DownloadRepository,
            smbSourceRepository: SmbSourceRepository,
            credentialStore: SmbCredentialStore,
            context: Context
        ) = viewModelFactory {
            initializer {
                PlayerViewModel(
                    libraryRepository,
                    watchProgressRepository,
                    thumbnailRepository,
                    generateThumbnailIfMissing,
                    persistFinalWatchProgress,
                    settingsRepository,
                    dataSourceFactory,
                    downloadRepository,
                    smbSourceRepository,
                    credentialStore,
                    context.applicationContext
                )
            }
        }
    }
}
