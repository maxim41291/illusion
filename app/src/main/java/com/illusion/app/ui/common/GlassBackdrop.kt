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
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.asAndroidBitmap
import kotlinx.coroutines.launch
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

/**
 * Тон одного стеклянного элемента: 0 - тёмное стекло со светлыми подписями, 1 - светлое с
 * тёмными. Элемент сам меряет яркость того, что под ним (см. [glassSurface]), и плавно
 * переходит между состояниями; подписи и значки внутри берут цвет отсюда, а не из темы.
 */
@androidx.compose.runtime.Stable
class GlassTone internal constructor(initialLight: Float) {
    /** Что намерил сам элемент под собой. */
    internal var measured by androidx.compose.runtime.mutableFloatStateOf(initialLight)

    /**
     * Тон, за которым этот элемент следует, и насколько (0..1): капля, пока не оторвалась от
     * капсулы, берёт тон капсулы - одна поверхность не может быть наполовину светлой.
     */
    var lead: GlassTone? by mutableStateOf(null)
    var leadAmount by androidx.compose.runtime.mutableFloatStateOf(0f)

    val light: Float
        get() {
            val other = lead ?: return measured
            return measured + (other.light - measured) * leadAmount.coerceIn(0f, 1f)
        }

    /** Цвет подписей и значков на этом стекле. */
    fun onGlass(): androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.lerp(
        androidx.compose.ui.graphics.Color(0xFFE6E0E9),
        androidx.compose.ui.graphics.Color(0xFF1D1B20),
        light
    )

    /** Акцентный цвет (выбранная вкладка), подтянутый так, чтобы читаться на текущем стекле. */
    fun accent(primary: androidx.compose.ui.graphics.Color): androidx.compose.ui.graphics.Color {
        val black = androidx.compose.ui.graphics.Color.Black
        val white = androidx.compose.ui.graphics.Color.White
        return if (primary.luminance() > 0.4f) {
            androidx.compose.ui.graphics.lerp(primary, androidx.compose.ui.graphics.lerp(primary, black, 0.38f), light)
        } else {
            androidx.compose.ui.graphics.lerp(androidx.compose.ui.graphics.lerp(primary, white, 0.58f), primary, light)
        }
    }
}

/**
 * Капсула вкладок как «док»: её границы на экране. Соседний стеклянный элемент ([GlassBudVisual])
 * по ним строит общую с капсулой форму. Панель вкладок в приложении одна, поэтому это объект,
 * а не состояние, которое пришлось бы протаскивать через все экраны вкладок.
 */
object GlassDock {
    var bounds by mutableStateOf(androidx.compose.ui.geometry.Rect.Zero)

    /**
     * Капля, которая сейчас вытекает из капсулы или втекает в неё (координаты экрана), либо null.
     * Капсула по ней считает свою линзу от общей с каплей формы: в месте стыка кромки нет, и
     * преломление там не должно втягивать внутрь капсулы саму каплю (был виден второй контур).
     */
    var bud by mutableStateOf<Bud?>(null)

    /** Тон самой капсулы - за ним следует капля, пока не оторвалась. */
    var tone: GlassTone? = null

    class Bud(val cx: Float, val cy: Float, val r: Float, val k: Float)

    /** Заявка экрана на кнопку-каплю: где она стоит (координаты экрана), видна ли, нажата ли. */
    var budRequest by mutableStateOf<BudRequest?>(null)

    class BudRequest(
        val owner: Any,
        val visible: Boolean,
        val origin: Offset,
        val pressed: Boolean,
        val icon: @Composable () -> Unit
    )
}

/**
 * Общая форма круга и капсулы со сглаженным стыком (гладкое объединение их функций расстояния):
 * пока круг близко к капсуле, между ними шейка и вогнутые скругления, как у капли на
 * поверхности; чем меньше [k], тем позже они сливаются. Координаты - в пикселях элемента.
 * Та же формула стоит в шейдере линзы, чтобы преломление шло по настоящему контуру.
 *
 * Как контур ([Shape]) отдаёт только видимое: всё, что глубже пары пикселей под краем капсулы,
 * вырезано - иначе сквозь стекло самой капсулы просвечивала бы вторая стеклянная плашка.
 */
class GlassBlob(
    val cx: Float,
    val cy: Float,
    val r: Float,
    val bar: androidx.compose.ui.geometry.Rect?,
    val k: Float
) : Shape {
    private var cachedPath: androidx.compose.ui.graphics.Path? = null
    private var cachedSize = androidx.compose.ui.geometry.Size.Unspecified

    private fun barDistance(x: Float, y: Float): Float {
        val bar = bar ?: return Float.MAX_VALUE
        val halfX = bar.width / 2f
        val halfY = bar.height / 2f
        val rad = minOf(halfX, halfY)
        val qx = kotlin.math.abs(x - bar.center.x) - halfX + rad
        val qy = kotlin.math.abs(y - bar.center.y) - halfY + rad
        return kotlin.math.hypot(maxOf(qx, 0f), maxOf(qy, 0f)) + minOf(maxOf(qx, qy), 0f) - rad
    }

    private fun distance(x: Float, y: Float): Float {
        val circle = kotlin.math.hypot(x - cx, y - cy) - r
        val barD = barDistance(x, y)
        if (barD == Float.MAX_VALUE) return circle
        val h = maxOf(k - kotlin.math.abs(circle - barD), 0f) / k
        return minOf(circle, barD) - h * h * k * 0.25f
    }

    /** Граница между точкой снаружи и точкой внутри на строке [y]. */
    private inline fun edge(y: Float, outside: Float, inside: Float, isInside: (Float, Float) -> Boolean): Float {
        var out = outside
        var inn = inside
        repeat(12) {
            val mid = (out + inn) / 2f
            if (isInside(mid, y)) inn = mid else out = mid
        }
        return (out + inn) / 2f
    }

    override fun createOutline(
        size: androidx.compose.ui.geometry.Size,
        layoutDirection: androidx.compose.ui.unit.LayoutDirection,
        density: androidx.compose.ui.unit.Density
    ): androidx.compose.ui.graphics.Outline {
        cachedPath?.let { if (cachedSize == size) return androidx.compose.ui.graphics.Outline.Generic(it) }
        val path = scan(0f, size.width, 0, size.height.toInt(), 0f, cutBarInterior = true)
        cachedPath = path
        cachedSize = size
        return androidx.compose.ui.graphics.Outline.Generic(path)
    }

    /**
     * Внутренность общей формы рядом с каплей (глубже [inset] от её края). Капсула вырезает эту
     * область из своей обводки и тени: в месте стыка её собственный край лежит ВНУТРИ общей
     * формы, и обводка по нему читалась вторым контуром.
     */
    fun interiorPath(size: androidx.compose.ui.geometry.Size, inset: Float): androidx.compose.ui.graphics.Path {
        val reach = r + k + inset
        // С запасом за границы элемента: обводка идёт по самому его краю, и вырез ровно по
        // границе оставлял от неё половину.
        val over = inset * 3f
        return scan(
            maxOf(-over, cx - reach),
            minOf(size.width + over, cx + reach),
            maxOf(-over.toInt(), (cy - reach).toInt()),
            minOf((size.height + over).toInt(), (cy + reach).toInt() + 1),
            -inset,
            cutBarInterior = false
        )
    }

    /**
     * Контур по строкам: на каждой строке фигура - один отрезок вокруг оси круга. Подряд идущие
     * непустые строки дают замкнутый многоугольник; после разрыва шейки их два - капля и остаток
     * бугра на капсуле.
     */
    private fun scan(
        xLo: Float,
        xHi: Float,
        rowFrom: Int,
        rowTo: Int,
        level: Float,
        cutBarInterior: Boolean
    ): androidx.compose.ui.graphics.Path {
        val path = androidx.compose.ui.graphics.Path()
        val count = rowTo - rowFrom
        if (count <= 0 || cx <= xLo || cx >= xHi) return path
        val lefts = FloatArray(count)
        val rights = FloatArray(count)
        val keep = 2f
        var runStart = -1
        for (n in 0..count) {
            val y = rowFrom + n + 0.5f
            var filled = false
            if (n < count && distance(cx, y) < level) {
                var left = if (distance(xLo, y) < level) xLo else edge(y, xLo, cx) { px, py -> distance(px, py) < level }
                val right = if (distance(xHi, y) < level) xHi else edge(y, xHi, cx) { px, py -> distance(px, py) < level }
                if (cutBarInterior && barDistance(cx, y) < -keep) {
                    // Строка уже под капсулой: от неё остаётся только полоска у края капсулы.
                    val inner = if (barDistance(xHi, y) < -keep) {
                        xHi
                    } else {
                        edge(y, xHi, cx) { px, py -> barDistance(px, py) < -keep }
                    }
                    left = maxOf(left, inner)
                }
                if (right - left > 0.5f) {
                    lefts[n] = left
                    rights[n] = right
                    filled = true
                }
            }
            if (filled) {
                if (runStart < 0) runStart = n
            } else if (runStart >= 0) {
                val last = n - 1
                // Вершины сверху и снизу - на полстроки дальше крайних строк, чтобы у круга не
                // было срезанной макушки.
                path.moveTo((lefts[runStart] + rights[runStart]) / 2f, (rowFrom + runStart).toFloat())
                for (row in runStart..last) path.lineTo(lefts[row], rowFrom + row + 0.5f)
                path.lineTo((lefts[last] + rights[last]) / 2f, rowFrom + last + 1f)
                for (row in last downTo runStart) path.lineTo(rights[row], rowFrom + row + 0.5f)
                path.close()
                runStart = -1
            }
        }
        return path
    }
}

/** Тон для стеклянного элемента - или null, когда стекла нет. Начальное состояние берётся из темы. */
@Composable
fun rememberGlassTone(state: GlassBackdropState?): GlassTone? {
    if (state == null) return null
    val themeDark = androidx.compose.material3.MaterialTheme.colorScheme.background.luminance() < 0.5f
    return remember(state) { GlassTone(if (themeDark) 0f else 1f) }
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
    tint: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Transparent,
    tone: GlassTone? = null,
    blob: GlassBlob? = null
): Modifier = composed {
    if (Build.VERSION.SDK_INT < 31) return@composed this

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
    val tilt = if (rimHighlight) rememberGlassTilt() else null
    // Размер элемента и тон, с которым собран текущий эффект: по ним отрисовка понимает, что
    // эффект пора пересобрать (тон - uniform шейдера).
    val built = remember { floatArrayOf(0f, 0f, -1f) }
    val builtBlob = remember { arrayOfNulls<Any>(1) }
    if (tone != null && Build.VERSION.SDK_INT >= 33) {
        val blobNow by androidx.compose.runtime.rememberUpdatedState(blob?.takeIf { it === shape })
        GlassToneProbe(tone, state, backdropFill) {
            // У элемента с общей формой яркость меряется под самим кругом, а не под всей областью.
            blobNow?.let { b ->
                androidx.compose.ui.geometry.Rect(
                    myPositionInRoot + Offset(b.cx - b.r, b.cy - b.r),
                    androidx.compose.ui.geometry.Size(b.r * 2f, b.r * 2f)
                )
            } ?: androidx.compose.ui.geometry.Rect(myPositionInRoot, androidx.compose.ui.geometry.Size(built[0], built[1]))
        }
    }
    val rimPx = with(density) { 16.dp.toPx() }
    // Линза у кромки берёт картинку ИЗ-ЗА границы элемента (сжатие, а не растяжение: растянутая
    // картинка читается как мыло), поэтому кусок экрана пишется с запасом по краям. Запас кратен
    // масштабу, чтобы уменьшенный буфер ложился обратно без дробного сдвига.
    val marginPx = if (Build.VERSION.SDK_INT >= 33 && refractionStrength > 0f) {
        kotlin.math.ceil(refractionStrength * rimPx * 1.3f / scale) * scale
    } else {
        0f
    }
    // Именно `this` (пустой Modifier внутри composed), а не this@glassSurface: composed и так
    // дописывает результат к цепочке, и с this@glassSurface всё, что стояло ПЕРЕД glassSurface,
    // применялось дважды - отступы удваивались, а реакция на нажатие увеличивала элемент
    // два раза, вторым контуром поверх первого.
    this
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
                    rimPx / scale,
                    marginPx / scale,
                    tone?.light?.let { 1f - it } ?: if (darkGlass) 1f else 0f,
                    blob,
                    scale
                )
                builtBlob[0] = blob
                built[0] = size.width.toFloat()
                built[1] = size.height.toFloat()
                built[2] = tone?.light ?: -1f
            }
        }
        .drawWithContent {
            val offset = state.sourcePositionInRoot - myPositionInRoot
            val fullSize = size
            // Тон или общая форма сменились - пересобрать эффект с новыми значениями; чтение
            // tone.light здесь же и вызывает перерисовку на каждом шаге перехода.
            val light = tone?.light ?: -1f
            if ((light != built[2] || blob !== builtBlob[0]) && built[0] > 0f) {
                    localLayer.renderEffect = buildGlassRenderEffect(
                        built[0] / scale,
                        built[1] / scale,
                        blurRadiusPx / scale,
                        refractionStrength,
                        (cornerPx ?: (minOf(built[0], built[1]) / 2f)) / scale,
                        rimPx / scale,
                        marginPx / scale,
                        if (tone != null) 1f - light else if (darkGlass) 1f else 0f,
                        blob,
                        scale
                    )
                    built[2] = light
                    builtBlob[0] = blob
            }
            val tintNow = if (tone != null) {
                androidx.compose.ui.graphics.lerp(GLASS_TINT_DARK, GLASS_TINT_LIGHT, light).copy(alpha = tint.alpha)
            } else {
                tint
            }
            val paddedSize = androidx.compose.ui.geometry.Size(
                size.width + 2 * marginPx,
                size.height + 2 * marginPx
            )
            val smallSize = androidx.compose.ui.unit.IntSize(
                kotlin.math.ceil(paddedSize.width / scale).toInt().coerceAtLeast(1),
                kotlin.math.ceil(paddedSize.height / scale).toInt().coerceAtLeast(1)
            )
            localLayer.record(smallSize) {
                scale(1f / scale, 1f / scale, pivot = Offset.Zero) {
                    drawRect(backdropFill, size = paddedSize)
                    translate(offset.x + marginPx, offset.y + marginPx) {
                        drawLayer(state.layer)
                    }
                }
            }
            bufferLayer.record(smallSize) {
                drawLayer(localLayer)
                drawRect(tintNow)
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
            // Запас по краям остаётся за пределами элемента и срезается clip(shape) выше.
            translate(-marginPx, -marginPx) {
                scale(paddedSize.width / smallSize.width, paddedSize.height / smallSize.height, pivot = Offset.Zero) {
                    drawLayer(bufferLayer)
                }
            }
            drawContent()
            if (rimHighlight) {
                // Блик - яркое пятно на контуре там, куда «светит» источник сверху-слева, и пятно
                // послабее напротив, снизу. При наклоне телефона оба ездят вдоль контура: широкий
                // градиент на весь контур (как было) при повороте почти не менялся на глаз.
                // Под бликом - внутренняя тень у нижнего края: она даёт стеклу толщину.
                val white = androidx.compose.ui.graphics.Color.White
                val black = androidx.compose.ui.graphics.Color.Black
                val lean = tilt?.value ?: Offset.Zero
                val slide = (-0.22f + lean.x * 1.3f).coerceIn(-0.5f, 0.5f)
                // У капли блик привязан к самому кругу и едет вместе с ним: от краёв всей области
                // (она тянется до середины капсулы) до бугра он не доставал.
                val own = blob?.takeIf { it === shape }
                val lit = if (own != null) {
                    Offset(own.cx + slide * own.r * 2f, own.cy - own.r)
                } else {
                    Offset(center.x + slide * size.width, 0f)
                }
                val far = if (own != null) {
                    Offset(own.cx - slide * own.r * 2f, own.cy + own.r)
                } else {
                    Offset(center.x - slide * size.width, size.height)
                }
                val spot = if (own != null) own.r * 2f else maxOf(size.width * 0.32f, size.height)
                val outline = shape.createOutline(size, layoutDirection, this)
                val drawRim: androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit = {
                    drawOutline(
                        outline = outline,
                        brush = androidx.compose.ui.graphics.Brush.verticalGradient(
                            0f to black.copy(alpha = 0f),
                            0.6f to black.copy(alpha = 0.03f),
                            1f to black.copy(alpha = 0.24f)
                        ),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 5.dp.toPx())
                    )
                    drawOutline(
                        outline = outline,
                        color = white.copy(alpha = 0.1f),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.dp.toPx())
                    )
                    drawOutline(
                        outline = outline,
                        brush = androidx.compose.ui.graphics.Brush.radialGradient(
                            0f to white.copy(alpha = 0.85f),
                            0.5f to white.copy(alpha = 0.28f),
                            1f to white.copy(alpha = 0f),
                            center = lit,
                            radius = spot
                        ),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.75.dp.toPx())
                    )
                    drawOutline(
                        outline = outline,
                        brush = androidx.compose.ui.graphics.Brush.radialGradient(
                            0f to white.copy(alpha = 0.45f),
                            0.5f to white.copy(alpha = 0.14f),
                            1f to white.copy(alpha = 0f),
                            center = far,
                            radius = spot * 0.8f
                        ),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.5.dp.toPx())
                    )
                }
                // Капля в пути (общая форма, но контур - свой): там, где край этого элемента
                // оказался внутри общей формы, обводка и тень не рисуются.
                val seam = blob?.takeIf { it !== shape }
                if (seam != null) {
                    clipPath(
                        seam.interiorPath(size, 1.5.dp.toPx()),
                        clipOp = androidx.compose.ui.graphics.ClipOp.Difference
                    ) { drawRim() }
                } else {
                    drawRim()
                }
            }
        }
}

/**
 * Наклон телефона для блика: x - влево/вправо, y - от себя/к себе, в долях g. Датчик даёт только
 * ЦЕЛЬ (он приходит десятки раз в секунду, и блик, привязанный прямо к нему, двигался рывками),
 * а показанное значение догоняет её каждый кадр экрана. Кадры идут, лишь пока есть куда ехать:
 * движение начинается, когда наклон ушёл от показанного заметно (дрожь руки не в счёт), и
 * останавливается, как только догнал - неподвижный телефон перерисовок не вызывает. Датчик
 * слушается только пока экран на переднем плане.
 */
@Composable
private fun rememberGlassTilt(): androidx.compose.runtime.State<Offset> {
    val context = androidx.compose.ui.platform.LocalContext.current
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val tilt = remember { mutableStateOf(Offset.Zero) }
    val target = remember { floatArrayOf(0f, 0f) }
    val wake = remember { kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED) }
    androidx.compose.runtime.LaunchedEffect(wake) {
        for (signal in wake) {
            var last = 0L
            while (true) {
                val dx = target[0] - tilt.value.x
                val dy = target[1] - tilt.value.y
                if (kotlin.math.abs(dx) < 0.003f && kotlin.math.abs(dy) < 0.003f) break
                androidx.compose.runtime.withFrameNanos { now ->
                    val dt = if (last == 0L) 0.016f else ((now - last) / 1e9f).coerceIn(0f, 0.05f)
                    last = now
                    val k = 1f - kotlin.math.exp(-dt / 0.09f)
                    val shown = tilt.value
                    tilt.value = Offset(
                        shown.x + (target[0] - shown.x) * k,
                        shown.y + (target[1] - shown.y) * k
                    )
                }
            }
        }
    }
    DisposableEffect(context, lifecycleOwner) {
        val manager = context.getSystemService(android.content.Context.SENSOR_SERVICE) as? android.hardware.SensorManager
        val sensor = manager?.getDefaultSensor(android.hardware.Sensor.TYPE_GRAVITY)
            ?: manager?.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER)
        val listener = object : android.hardware.SensorEventListener {
            override fun onSensorChanged(event: android.hardware.SensorEvent) {
                target[0] = (event.values[0] / 9.81f).coerceIn(-1f, 1f)
                target[1] = (event.values[1] / 9.81f).coerceIn(-1f, 1f)
                val shown = tilt.value
                if (kotlin.math.abs(target[0] - shown.x) > 0.015f || kotlin.math.abs(target[1] - shown.y) > 0.015f) {
                    wake.trySend(Unit)
                }
            }
            override fun onAccuracyChanged(sensor: android.hardware.Sensor?, accuracy: Int) = Unit
        }
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (manager == null || sensor == null) return@LifecycleEventObserver
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_RESUME ->
                    manager.registerListener(listener, sensor, android.hardware.SensorManager.SENSOR_DELAY_GAME)
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> manager.unregisterListener(listener)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            manager?.unregisterListener(listener)
        }
    }
    return tilt
}

@androidx.annotation.RequiresApi(31)
private fun buildGlassRenderEffect(
    widthPx: Float,
    heightPx: Float,
    blurRadiusPx: Float,
    refractionStrength: Float,
    cornerRadiusPx: Float,
    rimWidthPx: Float,
    marginPx: Float,
    darkness: Float,
    blob: GlassBlob? = null,
    scale: Float = 1f
): androidx.compose.ui.graphics.RenderEffect {
    // Два слоя: матовая середина (сильное размытие) и поверх неё - кромка-линза. Кромка берётся
    // из почти резкой картинки (размытие в несколько раз слабее), изгибается шейдером и гаснет к
    // середине собственной альфой. Раньше преломление шло ДО общего размытия, и изгиб у края
    // замыливался вместе со всем остальным - линзы почти не было видно.
    val liquid = Build.VERSION.SDK_INT >= 33 && refractionStrength > 0f
    // У «жидкого» стекла середина почти прозрачная: размытие в разы слабее матового, фон под ним
    // узнаётся. Читаемость подписей держит не муть, а тон по фону (GLASS_TONE_AGSL ниже).
    val centerBlurPx = if (liquid) (blurRadiusPx * 0.5f).coerceAtLeast(1f) else blurRadiusPx
    val frosted = RenderEffect.createBlurEffect(centerBlurPx, centerBlurPx, Shader.TileMode.CLAMP)
    val blur = if (liquid) {
        val shader = RuntimeShader(GLASS_REFRACTION_AGSL)
        shader.setFloatUniform("size", widthPx, heightPx)
        shader.setFloatUniform("origin", marginPx, marginPx)
        shader.setFloatUniform("radius", cornerRadiusPx)
        shader.setFloatUniform("rim", rimWidthPx)
        shader.setFloatUniform("strength", refractionStrength)
        val bar = blob?.bar
        if (blob != null) {
            // Всё в координатах уменьшенного буфера, как и остальные размеры здесь.
            shader.setFloatUniform("blobCircle", blob.cx / scale, blob.cy / scale, blob.r / scale)
            shader.setFloatUniform("blobK", blob.k / scale)
        } else {
            shader.setFloatUniform("blobCircle", 0f, 0f, 0f)
            shader.setFloatUniform("blobK", 1f)
        }
        if (bar != null) {
            shader.setFloatUniform("blobBar", bar.center.x / scale, bar.center.y / scale, bar.width / 2f / scale, bar.height / 2f / scale)
        } else {
            // Капсулы рядом нет - уносим её далеко, остаётся один круг.
            shader.setFloatUniform("blobBar", 0f, 1e6f, 1f, 1f)
        }
        val rimBlurPx = (blurRadiusPx * 0.15f).coerceAtLeast(1f)
        val lens = RenderEffect.createChainEffect(
            RenderEffect.createRuntimeShaderEffect(shader, "content"),
            RenderEffect.createBlurEffect(rimBlurPx, rimBlurPx, Shader.TileMode.CLAMP)
        )
        RenderEffect.createBlendModeEffect(frosted, lens, android.graphics.BlendMode.SRC_OVER)
    } else {
        frosted
    }
    // Сочнее оригинала, а яркость сжата в середину диапазона: чёрное приподнято (иначе на чёрной
    // теме стекло неотличимо от тёмной панели), а белое приглушено - над светлым постером или
    // снегом светлые подписи на стекле иначе терялись. В светлой теме - зеркально: всё уводится
    // к светлому, под тёмные подписи.
    if (Build.VERSION.SDK_INT >= 33 && liquid) {
        val tone = RuntimeShader(GLASS_TONE_AGSL)
        tone.setFloatUniform("dark", darkness)
        return RenderEffect.createChainEffect(RenderEffect.createRuntimeShaderEffect(tone, "content"), blur)
            .asComposeRenderEffect()
    }
    val gain = 0.66f
    val lift = if (darkness > 0.5f) 18f else 82f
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
 * шириной rim от края выборка сдвигается НАРУЖУ по нормали к контуру, тем сильнее, чем ближе к
 * краю - в кромку втягивается и сжимается то, что лежит за границей элемента, как в толстом стекле
 * (origin - запас слоя по краям, элемент начинается с этого отступа). Каналы сдвигаются на
 * разную величину (дисперсия). Результат - только кромка: альфа падает до нуля к середине, где
 * остаётся матовый слой, поверх которого этот накладывается.
 */
private const val GLASS_REFRACTION_AGSL = """
uniform shader content;
uniform float2 size;
uniform float2 origin;
uniform float radius;
uniform float rim;
uniform float strength;
uniform float3 blobCircle;
uniform float4 blobBar;
uniform float blobK;

float sdRoundRect(float2 p, float2 halfSize, float r) {
    float2 q = abs(p) - halfSize + float2(r, r);
    return length(max(q, float2(0.0, 0.0))) + min(max(q.x, q.y), 0.0) - r;
}

// Расстояние до контура элемента; p - от его левого верхнего угла. Обычно это скруглённый
// прямоугольник, а у элемента, сливающегося с капсулой (blobCircle.z > 0) - гладкое
// объединение круга и капсулы, та же формула, что в GlassBlob.
float sd(float2 p) {
    if (blobCircle.z > 0.0) {
        float dc = length(p - blobCircle.xy) - blobCircle.z;
        float db = sdRoundRect(p - blobBar.xy, blobBar.zw, min(blobBar.z, blobBar.w));
        float h = max(blobK - abs(dc - db), 0.0) / blobK;
        return min(dc, db) - h * h * blobK * 0.25;
    }
    return sdRoundRect(p - size * 0.5, size * 0.5, radius);
}

half4 main(float2 coord) {
    float2 p = coord - origin;
    float inside = -sd(p);
    float t = clamp(1.0 - inside / rim, 0.0, 1.0);
    float2 g = float2(
        sd(p + float2(1.0, 0.0)) - sd(p - float2(1.0, 0.0)),
        sd(p + float2(0.0, 1.0)) - sd(p - float2(0.0, 1.0))
    );
    float len = length(g);
    float2 n = len > 0.0001 ? g / len : float2(0.0, 0.0);
    // Профиль - «валик»: сдвиг нулевой и на внутренней границе полосы, и на самой кромке, а
    // максимум посередине. С максимумом на кромке (как было) всё, что лежит сразу за границей,
    // виделось дважды - само и его копия внутри, с резким швом между ними.
    float2 shift = n * sin(3.14159265 * t) * 0.6 * strength * rim;
    // Дисперсия: красный преломляется слабее, синий сильнее - у самой кромки цветная кайма.
    half4 cr = content.eval(coord + shift * 0.93);
    half4 cg = content.eval(coord + shift);
    half4 cb = content.eval(coord + shift * 1.07);
    // Альфа - маска кромки: у края линза целиком, к середине уступает матовому слою под ней.
    // Цвет премультиплицирован (подложка непрозрачная), поэтому умножается на ту же маску.
    float m = smoothstep(0.0, 1.0, t) * 0.92;
    return half4(cr.r, cg.g, cb.b, 1.0) * m;
}
"""

/**
 * Тон по фону для «жидкого» стекла. Вместо одной матрицы на всё (она делала серым и тёмное, и
 * светлое) - кривая по яркости каждой точки: в тёмной теме тёмное и среднее проходят как есть,
 * а светлое плавно прижимается к потолку, под которым светлые подписи ещё читаются. В светлой
 * теме - зеркально: светлое как есть, тёмное поднимается до пола. Цвет слегка насыщается.
 */
private const val GLASS_TONE_AGSL = """
uniform shader content;
uniform float dark;

half4 main(float2 coord) {
    half4 c = content.eval(coord);
    float3 rgb = c.rgb;
    float l = dot(rgb, float3(0.2126, 0.7152, 0.0722));
    rgb = clamp(mix(float3(l, l, l), rgb, 1.3), 0.0, 1.0);
    l = dot(rgb, float3(0.2126, 0.7152, 0.0722));
    float knee = 0.2;
    float cap = 0.38;
    // Тёмное стекло: светлое прижато к потолку. Светлое стекло: тёмное поднято до пола.
    // dark между 0 и 1 - переход между ними, пока стекло перекрашивается.
    float xd = l;
    float yd = xd < knee ? xd : knee + (cap - knee) * (1.0 - exp(-(xd - knee) / (cap - knee)));
    float3 darkGlass = rgb * (yd / max(l, 0.001)) + float3(0.03, 0.03, 0.03);
    float xl = 1.0 - l;
    float yl = xl < knee ? xl : knee + (cap - knee) * (1.0 - exp(-(xl - knee) / (cap - knee)));
    float3 lightGlass = rgb + float3(xl - yl, xl - yl, xl - yl);
    rgb = mix(lightGlass, darkGlass, clamp(dark, 0.0, 1.0));
    return half4(clamp(rgb, 0.0, 1.0), 1.0) * c.a;
}
"""

/**
 * Прозрачность тонировки для «жидких» элементов (капсула вкладок, кнопка «наверх»): там, где
 * работает тон по фону (Android 13+), плотная тонировка не нужна и только мутит стекло.
 */
fun glassLiquidTintAlpha(): Float = if (Build.VERSION.SDK_INT >= 33) 0.16f else 0.46f

private val GLASS_TINT_DARK = androidx.compose.ui.graphics.Color(0xFF2B2930)
private val GLASS_TINT_LIGHT = androidx.compose.ui.graphics.Color(0xFFF3EDF7)

/**
 * Проба яркости под стеклянным элементом. Несколько раз в секунду кусок общего снимка экрана
 * под элементом пишется в маленький слой (в 8 раз меньше по стороне), читается обратно и
 * усредняется. Над светлым стекло уходит в светлое, над тёмным - в тёмное; между порогами
 * остаётся как было, чтобы не мигать на границе. На неподвижном экране пробы редеют.
 */
@Composable
private fun GlassToneProbe(
    tone: GlassTone,
    state: GlassBackdropState,
    backdropFill: androidx.compose.ui.graphics.Color,
    bounds: () -> androidx.compose.ui.geometry.Rect
) {
    val graphicsContext = LocalGraphicsContext.current
    val probe = remember { graphicsContext.createGraphicsLayer() }
    DisposableEffect(probe) {
        onDispose { graphicsContext.releaseGraphicsLayer(probe) }
    }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val layoutDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
    androidx.compose.runtime.LaunchedEffect(tone, state) {
        val animated = androidx.compose.animation.core.Animatable(tone.measured)
        var target = tone.measured
        var lastLuminance = -1f
        var quiet = 0
        var pixels = IntArray(0)
        while (true) {
            // Пока картинка под стеклом меняется - проба каждые 150 мс; после полутора секунд без
            // изменений - раз в 600 мс. Узнать о прокрутке иначе нельзя: общий снимок хранит
            // ссылки на слои содержимого, и при прокрутке сам не перезаписывается.
            kotlinx.coroutines.delay(if (quiet >= 10) 600 else 150)
            val rect = bounds()
            if (rect.width < 8f || rect.height < 8f) continue
            val w = (rect.width / 8f).toInt().coerceAtLeast(1)
            val h = (rect.height / 8f).toInt().coerceAtLeast(1)
            val offset = state.sourcePositionInRoot - rect.topLeft
            probe.record(density, layoutDirection, androidx.compose.ui.unit.IntSize(w, h)) {
                drawRect(backdropFill)
                scale(w / rect.width, h / rect.height, pivot = Offset.Zero) {
                    translate(offset.x, offset.y) {
                        drawLayer(state.layer)
                    }
                }
            }
            val luminance = runCatching {
                val shot = probe.toImageBitmap()
                val raw = shot.asAndroidBitmap()
                val bitmap = if (raw.config == android.graphics.Bitmap.Config.HARDWARE) {
                    raw.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                } else {
                    raw
                }
                val count = bitmap.width * bitmap.height
                if (pixels.size < count) pixels = IntArray(count)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                var sum = 0.0
                for (i in 0 until count) {
                    val p = pixels[i]
                    sum += 0.2126 * ((p shr 16) and 0xFF) + 0.7152 * ((p shr 8) and 0xFF) + 0.0722 * (p and 0xFF)
                }
                (sum / count / 255.0).toFloat()
            }.getOrNull() ?: continue
            quiet = if (kotlin.math.abs(luminance - lastLuminance) < 0.004f) quiet + 1 else 0
            lastLuminance = luminance
            val next = when {
                luminance > 0.6f -> 1f
                luminance < 0.46f -> 0f
                else -> target
            }
            if (next != target) {
                target = next
                launch {
                    animated.animateTo(next, androidx.compose.animation.core.tween(320)) { tone.measured = value }
                }
            }
        }
    }
}

/**
 * Стеклянная капсула с кнопками для верхней панели: стекло, реакция на палец и цвет значков,
 * который следует за тоном стекла. Без стекла ([state] == null) - обычная строка без отступов.
 */
@Composable
fun GlassControl(
    state: GlassBackdropState?,
    start: androidx.compose.ui.unit.Dp = 0.dp,
    end: androidx.compose.ui.unit.Dp = 0.dp,
    spacing: androidx.compose.ui.unit.Dp = 0.dp,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit
) {
    val tone = rememberGlassTone(state)
    androidx.compose.foundation.layout.Row(
        modifier = Modifier.glassControl(state, start, end, tone),
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(spacing),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
    ) {
        if (tone != null) {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.material3.LocalContentColor provides tone.onGlass()
            ) { content() }
        } else {
            content()
        }
    }
}

/**
 * Реакция стекла на палец: под касанием элемент с пружиной подрастает и светлеет, при отпускании
 * возвращается. Нажатие отслеживается на первом проходе и ничего не поглощает - кнопки внутри
 * получают свои нажатия как раньше. Ставится ПЕРЕД [glassSurface]; [shape] - его же форма.
 */
fun Modifier.glassPress(shape: Shape = CircleShape): Modifier = composed {
    var pressed by remember { mutableStateOf(false) }
    val scale by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (pressed) 1.09f else 1f,
        animationSpec = androidx.compose.animation.core.spring(0.45f, 600f),
        label = "glassPressScale"
    )
    val glow by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (pressed) 0.12f else 0f,
        animationSpec = androidx.compose.animation.core.tween(140),
        label = "glassPressGlow"
    )
    this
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
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .drawWithContent {
            drawContent()
            if (glow > 0f) {
                drawOutline(
                    outline = shape.createOutline(size, layoutDirection, this),
                    color = androidx.compose.ui.graphics.Color.White.copy(alpha = glow)
                )
            }
        }
}

/**
 * Стеклянная капсула под кнопки верхней панели (назад, действия): с линзой у кромки и бликом,
 * как панель вкладок. Сама панель остаётся мягкой дымкой, стекло - это элементы управления
 * поверх неё. Без стекла ([state] == null) ничего не меняет, в том числе отступы.
 */
fun Modifier.glassControl(
    state: GlassBackdropState?,
    start: androidx.compose.ui.unit.Dp = 0.dp,
    end: androidx.compose.ui.unit.Dp = 0.dp,
    tone: GlassTone? = null
): Modifier = composed {
    if (state == null) {
        this
    } else {
        padding(start = start, end = end).glassPress().glassSurface(
            state,
            blurRadiusPx = 22f,
            refractionStrength = 0.42f,
            tint = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = glassLiquidTintAlpha()),
            tone = tone
        )
    }
}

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

    fun Modifier.press(): Modifier = glassPress()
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
