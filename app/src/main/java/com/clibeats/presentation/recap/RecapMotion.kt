@file:Suppress("FunctionNaming", "ktlint:standard:function-naming", "MagicNumber")

package com.clibeats.presentation.recap

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.floor

internal object RecapColors {
    val Ink = Color(0xFF0A0A0A)
    val Surface = Color(0xFF16181F)
    val Lime = Color(0xFFD8FF42)
    val Pink = Color(0xFFFF4FB0)
    val Lavender = Color(0xFFC9B3FF)
    val Orange = Color(0xFFFF6B1F)
    val Blue = Color(0xFF2D3CFF)
    val Cream = Color(0xFFFFF1DE)
    val Muted = Color(0xFF9AA0AE)
}

/**
 * Drives a page's animation. Every value is a lambda so it is read in the layout/draw phase only
 * and scrolling or animating never recomposes the cards.
 */
@Stable
internal class RecapMotion(
    /** Distance of this page from the pager's current position, in pages (0 when centred). */
    val offset: () -> Float,
    /** 0 to 1 once when the recap opens. */
    val intro: () -> Float,
    /** 0 to 1 after the page settles; drives bars and counters. */
    val grow: () -> Float,
) {
    companion object {
        val Static = RecapMotion({ 0f }, { 1f }, { 1f })
    }
}

internal val LocalRecapMotion = staticCompositionLocalOf { RecapMotion.Static }

/** Pops a tile in with a stagger as its page scrolls into view, and drifts at a per-tile speed while swiping. */
@Composable
internal fun Modifier.recapTile(index: Int): Modifier {
    val motion = LocalRecapMotion.current
    return graphicsLayer {
        val offset = motion.offset()
        val visible = (1f - abs(offset).coerceAtMost(1f)) * motion.intro()
        val raw = (visible * 1.7f - index * 0.14f).coerceIn(0f, 1f)
        val eased = 1f - (1f - raw) * (1f - raw) * (1f - raw)
        val pop = 0.8f + 0.2f * eased
        alpha = eased
        scaleX = pop
        scaleY = pop
        translationY = (1f - eased) * 48.dp.toPx()
        translationX = offset * size.width * (0.08f + 0.05f * (index % 5))
        rotationZ = offset * (2f + index % 3)
    }
}

private val PoseX = floatArrayOf(0.86f, 0.08f, 0.92f, 0.18f)
private val PoseY = floatArrayOf(0.16f, 0.72f, 0.32f, 0.84f)
private val PoseScale = floatArrayOf(0.85f, 1.25f, 1.0f, 1.45f)
private val PoseColor = listOf(RecapColors.Lime, RecapColors.Pink, RecapColors.Lavender, RecapColors.Orange)

/**
 * One piece of art behind every card. It slides, scales, spins and changes colour as the pager moves,
 * so swiping to the next card morphs the same record into its new pose instead of cutting.
 */
@Composable
internal fun RecapBackdrop(
    position: () -> Float,
    modifier: Modifier = Modifier,
) {
    val spin =
        rememberInfiniteTransition(label = "Backdrop").animateFloat(
            0f,
            360f,
            infiniteRepeatable(tween(60000, easing = LinearEasing)),
            label = "Spin",
        )
    Canvas(modifier) {
        val at = position().coerceIn(0f, PoseX.lastIndex.toFloat())
        val from = floor(at).toInt()
        val to = (from + 1).coerceAtMost(PoseX.lastIndex)
        val raw = at - from
        val t = raw * raw * (3f - 2f * raw)
        val cx = size.width * (PoseX[from] + (PoseX[to] - PoseX[from]) * t)
        val cy = size.height * (PoseY[from] + (PoseY[to] - PoseY[from]) * t)
        val radius = size.width * (PoseScale[from] + (PoseScale[to] - PoseScale[from]) * t)
        val color = lerp(PoseColor[from], PoseColor[to], t)
        val center = Offset(cx, cy)
        val stroke = Stroke(1.5.dp.toPx())
        for (ring in 1..3) {
            drawCircle(color.copy(alpha = 0.16f), radius * ring * 0.3f, center, style = stroke)
        }
        val petals = 16
        repeat(petals) { i ->
            rotate(i * 360f / petals + spin.value + at * 90f, center) {
                drawOval(
                    color.copy(alpha = 0.2f),
                    center - Offset(radius, radius * 0.2f),
                    Size(radius * 2, radius * 0.4f),
                    style = stroke,
                )
            }
        }
        drawCircle(color.copy(alpha = 0.3f), radius * 0.1f, center)
    }
}
