package com.illusion.app.ui.common

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * Место и нажатие круглой стеклянной кнопки, которая вытекает из капсулы вкладок. Сам экран
 * ставит только эту невидимую область 56dp: рисует каплю [GlassBudVisual] рядом с капсулой.
 * Так сделано, потому что экран вкладки целиком записывается в слой, который капсула размывает:
 * нарисованная внутри экрана капля была видна сквозь капсулу вторым контуром.
 */
@Composable
fun GlassBudAnchor(
    visible: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: @Composable () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    var origin by remember { mutableStateOf(Offset.Unspecified) }
    val owner = remember { Any() }
    // Положение читается здесь, в композиции, а не внутри SideEffect: иначе его появление не
    // вызывало бы повторной заявки, и кнопка, видимая с самого открытия экрана (возврат на
    // прокрученную вкладку), не появлялась вовсе.
    val place = origin
    SideEffect {
        if (place.isSpecified) GlassDock.budRequest = GlassDock.BudRequest(owner, visible, place, pressed, icon)
    }
    DisposableEffect(owner) {
        // Убираем только свою заявку: при смене вкладки новый экран уже мог поставить свою.
        onDispose { if (GlassDock.budRequest?.owner === owner) GlassDock.budRequest = null }
    }
    Box(
        modifier = modifier
            .size(56.dp)
            .onGloballyPositioned { origin = it.positionInRoot() }
            .clip(CircleShape)
            .clickable(interactionSource = interaction, indication = null, enabled = visible, onClick = onClick)
    )
}

/**
 * Капля из капсулы вкладок: на капсуле вырастает бугор, вытягивается в каплю на шейке, шейка
 * рвётся - и капля становится кнопкой; обратно - так же. Это одна стеклянная поверхность с общей
 * формой «круг + капсула со сглаженным стыком» ([GlassBlob]), а не две фигуры с анимацией
 * прозрачности. Ставится ПОД капсулой и вне слоя, который она размывает: всё, что ниже верхнего
 * края капсулы, закрыто самой капсулой. Где стоять и когда показываться - из заявки экрана
 * ([GlassBudAnchor]); в раскладке места не занимает.
 */
@Composable
fun GlassBudVisual(state: GlassBackdropState) {
    val density = LocalDensity.current
    val request = GlassDock.budRequest
    // Последняя заявка остаётся, пока капля втекает обратно после ухода экрана.
    val last = remember { arrayOfNulls<GlassDock.BudRequest>(1) }
    if (request != null) last[0] = request
    val shown = last[0]
    val progress by animateFloatAsState(
        targetValue = if (request?.visible == true) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.62f, stiffness = 130f),
        label = "glassBud"
    )
    val press by animateFloatAsState(
        targetValue = if (request?.pressed == true) 1.09f else 1f,
        animationSpec = spring(dampingRatio = 0.45f, stiffness = 600f),
        label = "glassBudPress"
    )
    var parent by remember { mutableStateOf(Offset.Unspecified) }
    val tone = rememberGlassTone(state)
    val tint = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = glassLiquidTintAlpha())
    val accent = MaterialTheme.colorScheme.primary
    DisposableEffect(Unit) {
        onDispose { GlassDock.bud = null }
    }
    Box(modifier = Modifier.size(0.dp).onGloballyPositioned { parent = it.positionInRoot() }) {
        if (progress <= 0.002f || shown == null || !parent.isSpecified) {
            SideEffect { GlassDock.bud = null }
        } else {
            val origin = shown.origin
            val sizePx = with(density) { 56.dp.toPx() }
            val radius = sizePx / 2f
            val dock = GlassDock.bounds.takeIf { it.width > 0f && it.top > origin.y }
            // Запас по бокам - под скругления у основания капли, сверху - под пружинный перелёт.
            val side = if (dock != null) with(density) { 36.dp.roundToPx() } else 0
            val head = with(density) { 8.dp.roundToPx() }
            val boxWidth = sizePx.roundToInt() + side * 2
            val boxHeight = if (dock != null) {
                (dock.center.y - origin.y + head + with(density) { 20.dp.toPx() }).roundToInt()
            } else {
                sizePx.roundToInt() + head * 2
            }
            val bar = dock?.translate(-(origin.x - side), -(origin.y - head))
            val restY = head + radius
            val startY = bar?.center?.y ?: restY
            val blob = GlassBlob(
                cx = side + radius,
                cy = startY + (restY - startY) * progress,
                // Из капсулы выходит маленькая капля и дорастает до кнопки к середине пути.
                r = radius * press * if (bar != null) {
                    0.45f + 0.55f * (progress * 1.7f).coerceIn(0f, 1f)
                } else {
                    progress.coerceAtMost(1.1f)
                },
                bar = bar,
                // Сглаживание стыка сходит на нет к концу пути: на месте кнопка - ровный круг,
                // а капсула под ней - ровная.
                k = with(density) { 28.dp.toPx() } * (1f - progress * progress * progress).coerceIn(0f, 1f) + 0.5f
            )
            // Пока капля в пути, капсула считает линзу от общей формы; на месте - снова от своей.
            // Тон до отрыва - капсулы, к концу пути плавно переходит в собственный.
            tone?.lead = GlassDock.tone.takeIf { bar != null }
            tone?.leadAmount = 1f - ((progress - 0.8f) / 0.2f).coerceIn(0f, 1f)
            SideEffect {
                GlassDock.bud = if (bar != null && progress < 0.999f) {
                    GlassDock.Bud(origin.x - side + blob.cx, origin.y - head + blob.cy, blob.r, blob.k)
                } else {
                    null
                }
            }
            val placeX = (origin.x - parent.x).roundToInt() - side
            val placeY = (origin.y - parent.y).roundToInt() - head
            Box(
                modifier = Modifier
                    .layout { measurable, _ ->
                        val placeable = measurable.measure(Constraints.fixed(boxWidth, boxHeight))
                        layout(0, 0) { placeable.place(placeX, placeY) }
                    }
                    .glassSurface(
                        state,
                        shape = blob,
                        blurRadiusPx = 22f,
                        refractionStrength = 0.42f,
                        tint = tint,
                        tone = tone,
                        blob = blob
                    )
            ) {
                Box(
                    modifier = Modifier
                        .offset { IntOffset(side, (blob.cy - radius).roundToInt()) }
                        .size(56.dp)
                        .graphicsLayer { alpha = ((progress - 0.55f) / 0.35f).coerceIn(0f, 1f) },
                    contentAlignment = Alignment.Center
                ) {
                    CompositionLocalProvider(LocalContentColor provides (tone?.accent(accent) ?: accent)) {
                        shown.icon()
                    }
                }
            }
        }
    }
}
