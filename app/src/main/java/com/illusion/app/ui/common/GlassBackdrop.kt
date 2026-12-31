package com.illusion.app.ui.common

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding

/**
 * Backdrop-blur/"glass" effect for a small floating element (e.g. the library's scroll-to-top
 * FAB) sitting over ordinary Compose content (NOT a video surface - see this file's own
 * limitation note below).
 *
 * Real per-pixel refraction (the actual "Liquid Glass" look, not just blur) needs
 * `android.graphics.RuntimeShader`, only available API 33+ (see project memory
 * "Liquid Glass API requirements") - this hand-rolls a small AGSL shader rather than depending on
 * a third-party library, since the two candidates checked (Material 3 Expressive, chrisbanes/haze
 * `haze-glass`) both only ship real refraction in unstable alpha/beta releases as of this session.
 * Degrades gracefully: plain `RenderEffect` blur on API 31-32, no visual effect at all below 31
 * (just whatever solid/semi-transparent background the caller already draws).
 *
 * IMPORTANT LIMITATION: this can only ever "see" ordinary Compose-drawn content. A `SurfaceView`
 * (this app's own video player - see PlayerView/SmbDataSource) is composited by SurfaceFlinger
 * directly to the display, entirely outside the app's own View/Compose render tree - no
 * Compose-level blur/RenderEffect/GraphicsLayer technique, this one included, can capture or blur
 * what a SurfaceView draws. Do not reuse this over the player's own video surface.
 *
 * NOT YET VERIFIED ON A REAL DEVICE - the AGSL shader source below is hand-written against AGSL's
 * documented syntax (a GLSL ES subset with `uniform shader`/`.eval()` for image inputs), not
 * checked against real on-device rendering. A RuntimeShader with a syntax error throws at the
 * point its uniforms are set, not at compile time - if the glass FAB doesn't render correctly
 * (or crashes) on-device, that shader is the first place to look.
 */

/** Off by default (SettingsRepository.glassEffectEnabled) - set at the composition root in IllusionNavHost, same pattern as LocalEconomicalMode. Callers using [glassSurface] should check this first and fall back to a plain Modifier when off, rather than paying for the capture/blur/shader work for an effect nobody asked to see. */
val LocalGlassEffectEnabled = compositionLocalOf { false }

/**
 * Высота нижней панели вкладок, под которую контент вкладки заходит, когда панель стеклянная.
 * Экран вкладки прибавляет её к нижнему отступу своего прокручиваемого содержимого - иначе
 * последний ряд остался бы под панелью. Ноль, когда панель обычная (непрозрачная, под контентом).
 */
val LocalBottomBarOverlap = compositionLocalOf { 0.dp }

/** Стекло рисуется только при включённой настройке, вне «Экономичного» режима и режима ТВ, на Android 12+. */
@Composable
fun isGlassActive(): Boolean =
    LocalGlassEffectEnabled.current && !LocalEconomicalMode.current && Build.VERSION.SDK_INT >= 31 &&
        LocalUiMode.current != com.illusion.app.domain.model.UiMode.TV

/** Shared capture target - create one per screen/section that wants a glass element floating over it, via [rememberGlassBackdropState]. */
class GlassBackdropState internal constructor(internal val layer: GraphicsLayer) {
    internal var sourcePositionInRoot by mutableStateOf(Offset.Zero)
}

@Composable
fun rememberGlassBackdropState(): GlassBackdropState {
    val graphicsContext = LocalGraphicsContext.current
    val layer = remember { graphicsContext.createGraphicsLayer() }
    DisposableEffect(layer) {
        onDispose { graphicsContext.releaseGraphicsLayer(layer) }
    }
    return remember(layer) { GlassBackdropState(layer) }
}

/** Apply to the scrollable/background content a [glassSurface] elsewhere should show a frosted view of - draws it normally (unaffected) and additionally records the same pixels for later replay. */
fun Modifier.glassBackdropSource(state: GlassBackdropState): Modifier =
    this
        .onGloballyPositioned { coordinates -> state.sourcePositionInRoot = coordinates.positionInRoot() }
        .drawWithContent {
            // Содержимое рисуется ОДИН раз - в слой, а на экран выводится сам слой. Раньше оно
            // рисовалось дважды (в слой и отдельно на экран), что для целого экрана вкладки дорого.
            state.layer.record { this@drawWithContent.drawContent() }
            drawLayer(state.layer)
        }

/**
 * Стеклянная поверхность: размытый, слегка осветлённый и более насыщенный повтор того, что лежит
 * за элементом, с преломлением у кромки (Android 13+) и бликом по контуру. Вызывающий рисует своё
 * содержимое и тонировку поверх как обычно. Ниже Android 12 ничего не делает.
 *
 * [cornerRadius] - радиус скругления для шейдера преломления и блика; null - круг/капсула
 * (половина меньшей стороны). [fadeBottom] - высота, на которой стекло плавно сходит на нет к
 * нижнему краю (для верхних панелей: без жёсткой границы); [tint] в этом случае рисуется вместе
 * со стеклом и гаснет вместе с ним.
 */
fun Modifier.glassSurface(
    state: GlassBackdropState,
    shape: Shape = CircleShape,
    blurRadiusPx: Float = 36f,
    refractionStrength: Float = 0.35f,
    cornerRadius: androidx.compose.ui.unit.Dp? = null,
    rimHighlight: Boolean = true,
    fadeBottom: androidx.compose.ui.unit.Dp = 0.dp,
    tint: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Transparent
): Modifier = composed {
    if (Build.VERSION.SDK_INT < 31) return@composed this@glassSurface

    // Эффект считается в координатах СВОЕГО слоя, поэтому у элемента собственный маленький слой:
    // в него пишется сдвинутый кусок общего снимка экрана, и уже к нему применяется эффект.
    val graphicsContext = LocalGraphicsContext.current
    val localLayer = remember { graphicsContext.createGraphicsLayer() }
    // Стекло считается в УМЕНЬШЕННОМ виде: кусок экрана пишется в слой в 1/scale размера, там же
    // идут преломление, размытие и цвет, а на экран результат растягивается обратно. Размытой
    // картинке это не вредит, а пикселей для шейдера и размытия в scale^2 раз меньше.
    // Просто нарисовать слой с эффектом в масштабе нельзя: фильтр считается в координатах экрана,
    // то есть в полном размере. Поэтому слоёв два - слой с эффектом рисуется 1:1 во внешний слой
    // с собственным буфером (Offscreen), и растягивается уже готовый буфер.
    val bufferLayer = remember {
        graphicsContext.createGraphicsLayer().apply {
            compositingStrategy = androidx.compose.ui.graphics.layer.CompositingStrategy.Offscreen
        }
    }
    DisposableEffect(localLayer) {
        onDispose {
            graphicsContext.releaseGraphicsLayer(localLayer)
            graphicsContext.releaseGraphicsLayer(bufferLayer)
        }
    }
    val scale = if (blurRadiusPx >= 40f) 4f else 2f

    var myPositionInRoot by remember { mutableStateOf(Offset.Zero) }
    // Снимок прозрачен там, где экран ничего не рисует сам (фон красит Scaffold выше), а размытый
    // тонкий текст почти невидим - без подложки сквозь стекло читался резкий оригинал (поймано на
    // Настройках). Подложка пишется В слой, чтобы осветление и насыщенность действовали и на неё.
    val backdropFill = androidx.compose.material3.MaterialTheme.colorScheme.background
    val darkGlass = backdropFill.luminance() < 0.5f
    val density = androidx.compose.ui.platform.LocalDensity.current
    val cornerPx = cornerRadius?.let { with(density) { it.toPx() } }
    val fadePx = with(density) { fadeBottom.toPx() }
    this@glassSurface
        .clip(shape)
        .onGloballyPositioned { coordinates ->
            myPositionInRoot = coordinates.positionInRoot()
            val size = coordinates.size
            if (size.width > 0 && size.height > 0) {
                localLayer.renderEffect = buildGlassRenderEffect(
                    size.width / scale,
                    size.height / scale,
                    blurRadiusPx / scale,
                    refractionStrength,
                    (cornerPx ?: (minOf(size.width, size.height) / 2f)) / scale,
                    with(density) { 16.dp.toPx() } / scale,
                    darkGlass
                )
            }
        }
        .drawWithContent {
            val offset = state.sourcePositionInRoot - myPositionInRoot
            val fullSize = size
            val smallSize = androidx.compose.ui.unit.IntSize(
                kotlin.math.ceil(size.width / scale).toInt().coerceAtLeast(1),
                kotlin.math.ceil(size.height / scale).toInt().coerceAtLeast(1)
            )
            localLayer.record(smallSize) {
                scale(1f / scale, 1f / scale, pivot = Offset.Zero) {
                    drawRect(backdropFill, size = fullSize)
                    translate(offset.x, offset.y) {
                        drawLayer(state.layer)
                    }
                }
            }
            bufferLayer.record(smallSize) {
                drawLayer(localLayer)
                drawRect(tint)
                if (fadePx > 0f) {
                    // Стекло вместе с тонировкой гаснет к нижнему краю. Буфер у слоя свой,
                    // поэтому маска действует только на него.
                    drawRect(
                        brush = androidx.compose.ui.graphics.Brush.verticalGradient(
                            0f to androidx.compose.ui.graphics.Color.Black,
                            ((fullSize.height - fadePx) / fullSize.height).coerceIn(0f, 1f) to androidx.compose.ui.graphics.Color.Black,
                            1f to androidx.compose.ui.graphics.Color.Transparent
                        ),
                        blendMode = androidx.compose.ui.graphics.BlendMode.DstIn
                    )
                }
            }
            scale(fullSize.width / smallSize.width, fullSize.height / smallSize.height, pivot = Offset.Zero) {
                drawLayer(bufferLayer)
            }
            drawContent()
            if (rimHighlight) {
                // Блик по контуру: яркий сверху, почти нет по бокам, слабый отсвет снизу.
                val white = androidx.compose.ui.graphics.Color.White
                drawOutline(
                    outline = shape.createOutline(size, layoutDirection, this),
                    brush = androidx.compose.ui.graphics.Brush.verticalGradient(
                        0f to white.copy(alpha = 0.38f),
                        0.45f to white.copy(alpha = 0.06f),
                        1f to white.copy(alpha = 0.16f)
                    ),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.25.dp.toPx())
                )
            }
        }
}

@androidx.annotation.RequiresApi(31)
private fun buildGlassRenderEffect(
    widthPx: Float,
    heightPx: Float,
    blurRadiusPx: Float,
    refractionStrength: Float,
    cornerRadiusPx: Float,
    rimWidthPx: Float,
    dark: Boolean
): androidx.compose.ui.graphics.RenderEffect {
    // Порядок: преломление по резкой картинке -> размытие -> цвет. Размывать до преломления
    // нельзя: к этому моменту края, которые оно должно изгибать, уже стёрты.
    val refraction = if (Build.VERSION.SDK_INT >= 33 && refractionStrength > 0f) {
        val shader = RuntimeShader(GLASS_REFRACTION_AGSL)
        shader.setFloatUniform("size", widthPx, heightPx)
        shader.setFloatUniform("radius", cornerRadiusPx)
        shader.setFloatUniform("rim", rimWidthPx)
        shader.setFloatUniform("strength", refractionStrength)
        RenderEffect.createRuntimeShaderEffect(shader, "content")
    } else {
        null
    }
    val blur = if (refraction != null) {
        RenderEffect.createBlurEffect(blurRadiusPx, blurRadiusPx, refraction, Shader.TileMode.CLAMP)
    } else {
        RenderEffect.createBlurEffect(blurRadiusPx, blurRadiusPx, Shader.TileMode.CLAMP)
    }
    // Сочнее оригинала, а яркость сжата в середину диапазона: чёрное приподнято (иначе на чёрной
    // теме стекло неотличимо от тёмной панели), а белое приглушено - над светлым постером или
    // снегом светлые подписи на стекле иначе терялись. В светлой теме - зеркально: всё уводится
    // к светлому, под тёмные подписи.
    val gain = 0.66f
    val lift = if (dark) 18f else 82f
    val color = android.graphics.ColorMatrix().apply { setSaturation(1.55f) }
    color.postConcat(
        android.graphics.ColorMatrix(
            floatArrayOf(
                gain, 0f, 0f, 0f, lift,
                0f, gain, 0f, 0f, lift,
                0f, 0f, gain, 0f, lift,
                0f, 0f, 0f, 1f, 0f
            )
        )
    )
    return RenderEffect.createColorFilterEffect(android.graphics.ColorMatrixColorFilter(color), blur)
        .asComposeRenderEffect()
}

/**
 * Преломление у кромки скруглённого прямоугольника (круг и капсула - его частные случаи): в полосе
 * шириной rim от края выборка сдвигается внутрь по нормали к контуру, тем сильнее, чем ближе к
 * краю - картинка у кромки сжимается и изгибается, как в толстом стекле. В середине - без искажений.
 */
private const val GLASS_REFRACTION_AGSL = """
uniform shader content;
uniform float2 size;
uniform float radius;
uniform float rim;
uniform float strength;

float sdRoundRect(float2 p, float2 halfSize, float r) {
    float2 q = abs(p) - halfSize + float2(r, r);
    return length(max(q, float2(0.0, 0.0))) + min(max(q.x, q.y), 0.0) - r;
}

half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float2 p = coord - halfSize;
    float inside = -sdRoundRect(p, halfSize, radius);
    float t = clamp(1.0 - inside / rim, 0.0, 1.0);
    float2 g = float2(
        sdRoundRect(p + float2(1.0, 0.0), halfSize, radius) - sdRoundRect(p - float2(1.0, 0.0), halfSize, radius),
        sdRoundRect(p + float2(0.0, 1.0), halfSize, radius) - sdRoundRect(p - float2(0.0, 1.0), halfSize, radius)
    );
    float len = length(g);
    float2 n = len > 0.0001 ? g / len : float2(0.0, 0.0);
    float2 shift = -n * t * t * strength * rim;
    return content.eval(coord + shift);
}
"""

/** Слой для стекла на экране - или null, когда стекло выключено: тогда экран рисуется как раньше. */
@Composable
fun rememberScreenGlass(): GlassBackdropState? {
    val state = rememberGlassBackdropState()
    return if (isGlassActive()) state else null
}

/**
 * Стеклянная верхняя панель: размытие без преломления, а нижний край плавно сходит на нет -
 * контент растворяется под заголовком, без жёсткой границы.
 */
fun Modifier.glassBar(state: GlassBackdropState?): Modifier = composed {
    if (state == null) return@composed this
    glassSurface(
        state,
        shape = androidx.compose.ui.graphics.RectangleShape,
        blurRadiusPx = 48f,
        refractionStrength = 0f,
        rimHighlight = false,
        fadeBottom = 20.dp,
        tint = androidx.compose.material3.MaterialTheme.colorScheme.surface.copy(alpha = GLASS_TINT_ALPHA)
    )
}

/** Цвета верхней панели: полупрозрачные поверх стекла, обычные без него. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun glassTopAppBarColors(state: GlassBackdropState?): androidx.compose.material3.TopAppBarColors =
    if (state == null) {
        androidx.compose.material3.TopAppBarDefaults.topAppBarColors()
    } else {
        // Тонировку рисует само стекло (она гаснет вместе с ним у нижнего края).
        val tint = androidx.compose.ui.graphics.Color.Transparent
        androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = tint, scrolledContainerColor = tint)
    }

const val GLASS_TINT_ALPHA = 0.5f

/**
 * Тело экрана под стеклянной верхней панелью. Со стеклом оно занимает всю высоту и записывается
 * для размытия, а отступ под панель переезжает ВНУТРЬ прокрутки ([glassContentPadding] для
 * ленивых списков, [glassScrollPadding] для verticalScroll) - иначе под панелью нечему
 * просвечивать. Без стекла - прежний обычный отступ.
 */
fun Modifier.glassBody(state: GlassBackdropState?, innerPadding: androidx.compose.foundation.layout.PaddingValues): Modifier =
    if (state == null) {
        padding(innerPadding)
    } else {
        // Внутрь прокрутки переезжает только ВЕРХНИЙ отступ. Боковые и нижний (вырез, жестовая
        // полоса, клавиатура) остаются обычными - иначе поле ввода оказалось бы под клавиатурой.
        composed {
            val dir = androidx.compose.ui.platform.LocalLayoutDirection.current
            padding(
                start = innerPadding.calculateStartPadding(dir),
                end = innerPadding.calculateEndPadding(dir),
                bottom = innerPadding.calculateBottomPadding()
            ).glassBackdropSource(state)
        }
    }

/** Ставится ПОСЛЕ verticalScroll - см. [glassBody]. */
fun Modifier.glassScrollPadding(state: GlassBackdropState?, innerPadding: androidx.compose.foundation.layout.PaddingValues): Modifier =
    if (state == null) this else padding(top = innerPadding.calculateTopPadding())

/** contentPadding ленивого списка - см. [glassBody]. */
@Composable
fun glassContentPadding(
    state: GlassBackdropState?,
    innerPadding: androidx.compose.foundation.layout.PaddingValues,
    base: androidx.compose.foundation.layout.PaddingValues
): androidx.compose.foundation.layout.PaddingValues {
    if (state == null) return base
    val dir = androidx.compose.ui.platform.LocalLayoutDirection.current
    return androidx.compose.foundation.layout.PaddingValues(
        start = base.calculateStartPadding(dir),
        top = base.calculateTopPadding() + innerPadding.calculateTopPadding(),
        end = base.calculateEndPadding(dir),
        bottom = base.calculateBottomPadding()
    )
}

/**
 * Диалог под стекло: система размывает всё, что за окном диалога (в том числе видео в плеере -
 * размытие делает композитор, а не Compose), а сама карточка полупрозрачная. Подставляется вместо
 * material3.AlertDialog простой заменой импорта. Без стекла или если размытие окон выключено в
 * системе (энергосбережение) - обычный диалог.
 */
@Composable
fun AlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: @Composable (() -> Unit)? = null,
    icon: @Composable (() -> Unit)? = null,
    title: @Composable (() -> Unit)? = null,
    text: @Composable (() -> Unit)? = null,
    shape: Shape = androidx.compose.material3.AlertDialogDefaults.shape,
    containerColor: androidx.compose.ui.graphics.Color = androidx.compose.material3.AlertDialogDefaults.containerColor,
    iconContentColor: androidx.compose.ui.graphics.Color = androidx.compose.material3.AlertDialogDefaults.iconContentColor,
    titleContentColor: androidx.compose.ui.graphics.Color = androidx.compose.material3.AlertDialogDefaults.titleContentColor,
    textContentColor: androidx.compose.ui.graphics.Color = androidx.compose.material3.AlertDialogDefaults.textContentColor,
    tonalElevation: androidx.compose.ui.unit.Dp = androidx.compose.material3.AlertDialogDefaults.TonalElevation,
    properties: androidx.compose.ui.window.DialogProperties = androidx.compose.ui.window.DialogProperties()
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val glass = isGlassActive() && remember(context) {
        Build.VERSION.SDK_INT >= 31 &&
            context.getSystemService(android.view.WindowManager::class.java)?.isCrossWindowBlurEnabled == true
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = {
            if (glass) DialogBlurBehind()
            confirmButton()
        },
        modifier = modifier,
        dismissButton = dismissButton,
        icon = icon,
        title = title,
        text = text,
        shape = shape,
        containerColor = if (glass) containerColor.copy(alpha = 0.74f) else containerColor,
        iconContentColor = iconContentColor,
        titleContentColor = titleContentColor,
        textContentColor = textContentColor,
        tonalElevation = if (glass) 0.dp else tonalElevation,
        properties = properties
    )
}

/** Вызывается ВНУТРИ содержимого диалога: LocalView там - вью окна диалога, у него и берётся окно. */
@Composable
private fun DialogBlurBehind() {
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(view) {
        val window = (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
        if (window != null && Build.VERSION.SDK_INT >= 31) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            window.attributes = window.attributes.apply { blurBehindRadius = 48 }
        }
        onDispose { }
    }
}

/** Короткая запись для экранов: `with(GlassBars) { Modifier.top(glass) }` - стеклянная верхняя панель. */
object GlassBars {
    fun Modifier.top(state: GlassBackdropState?): Modifier = glassBar(state)
}

/**
 * Экран, у которого под верхней панелью закреплена своя шапка (поле поиска, фильтры), а ниже -
 * прокручиваемый список. Со стеклом панель и шапка становятся одной стеклянной плитой, а список
 * заходит под неё: [content] получает высоту плиты и сам отступает на неё (contentPadding списка
 * или обычный отступ для непрокручиваемых состояний). Без стекла - прежняя колонка: шапка, под
 * ней содержимое, отступ ноль.
 *
 * Верхняя панель Scaffold при этом должна быть прозрачной ([glassTopAppBarColors]) и БЕЗ своего
 * стекла - фон под ней рисует эта плита.
 */
@Composable
fun GlassHeaderLayout(
    state: GlassBackdropState?,
    innerPadding: androidx.compose.foundation.layout.PaddingValues,
    header: @Composable () -> Unit,
    content: @Composable (topInset: androidx.compose.ui.unit.Dp) -> Unit
) {
    if (state == null) {
        androidx.compose.foundation.layout.Column(
            modifier = Modifier.fillMaxSize().padding(innerPadding)
        ) {
            header()
            androidx.compose.foundation.layout.Box(modifier = Modifier.fillMaxSize()) { content(0.dp) }
        }
        return
    }
    val dir = androidx.compose.ui.platform.LocalLayoutDirection.current
    val side = Modifier.padding(
        start = innerPadding.calculateStartPadding(dir),
        end = innerPadding.calculateEndPadding(dir)
    )
    val tint = androidx.compose.material3.MaterialTheme.colorScheme.surface.copy(alpha = GLASS_TINT_ALPHA)
    // Высота плиты нужна содержимому в том же кадре, иначе список на первом кадре стоял бы под
    // шапкой и прыгал вниз - поэтому замер и раскладка в одном SubcomposeLayout.
    androidx.compose.ui.layout.SubcomposeLayout(modifier = Modifier.fillMaxSize()) { constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val headerPlaceable = subcompose("header") {
            androidx.compose.foundation.layout.Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .glassSurface(
                        state,
                        shape = androidx.compose.ui.graphics.RectangleShape,
                        blurRadiusPx = 48f,
                        refractionStrength = 0f,
                        rimHighlight = false,
                        fadeBottom = 20.dp,
                        tint = tint
                    )
                    // 14.dp снизу - место, где стекло сходит на нет, ниже самой шапки.
                    .padding(top = innerPadding.calculateTopPadding(), bottom = 14.dp)
                    .then(side)
            ) { header() }
        }.first().measure(loose)
        val topInset = (headerPlaceable.height - 14.dp.roundToPx()).coerceAtLeast(0).toDp()
        val bodyPlaceable = subcompose("body") {
            androidx.compose.foundation.layout.Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = innerPadding.calculateBottomPadding())
                    .glassBackdropSource(state)
                    .then(side)
            ) { content(topInset) }
        }.first().measure(constraints)
        layout(constraints.maxWidth, constraints.maxHeight) {
            bodyPlaceable.place(0, 0)
            headerPlaceable.place(0, 0)
        }
    }
}
