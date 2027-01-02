package com.illusion.app.ui.common

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.LocalIndication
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
 * Круглая стеклянная кнопка, которая ВЫТЕКАЕТ из капсулы вкладок под ней и втекает обратно:
 * на капсуле вырастает бугор, вытягивается в каплю на шейке, шейка рвётся - и капля становится
 * кнопкой. Это одна стеклянная поверхность с общей формой «круг + капсула со сглаженным
 * стыком» ([GlassBlob]), а не две фигуры с анимацией прозрачности.
 *
 * Сам элемент занимает в раскладке 56dp (как обычная кнопка), но рисуется шире и ниже - до
 * середины капсулы: ниже её верхнего края он всё равно закрыт самой капсулой, она лежит поверх.
 * Без капсулы рядом ([GlassDock] пуст) кнопка просто вырастает из точки.
 */
@Composable
fun GlassBudButton(
    state: GlassBackdropState,
    visible: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: @Composable () -> Unit
) {
    val density = LocalDensity.current
    val progress by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.62f, stiffness = 130f),
        label = "glassBud"
    )
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val press by animateFloatAsState(
        targetValue = if (pressed) 1.09f else 1f,
        animationSpec = spring(dampingRatio = 0.45f, stiffness = 600f),
        label = "glassBudPress"
    )
    var origin by remember { mutableStateOf(Offset.Unspecified) }
    val tone = rememberGlassTone(state)
    val tint = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = glassLiquidTintAlpha())
    val accent = MaterialTheme.colorScheme.primary
    Box(modifier = modifier.size(56.dp).onGloballyPositioned { origin = it.positionInRoot() }) {
        if (progress > 0.002f && origin.isSpecified) {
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
            Box(
                modifier = Modifier
                    .layout { measurable, _ ->
                        val placeable = measurable.measure(Constraints.fixed(boxWidth, boxHeight))
                        layout(sizePx.roundToInt(), sizePx.roundToInt()) { placeable.place(-side, -head) }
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
                        .graphicsLayer { alpha = ((progress - 0.55f) / 0.35f).coerceIn(0f, 1f) }
                        .clip(CircleShape)
                        .clickable(
                            interactionSource = interaction,
                            indication = LocalIndication.current,
                            enabled = visible,
                            onClick = onClick
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    CompositionLocalProvider(LocalContentColor provides (tone?.accent(accent) ?: accent)) {
                        icon()
                    }
                }
            }
        }
    }
}
