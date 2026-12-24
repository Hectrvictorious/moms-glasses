package com.macedonga.visor.josh

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import androidx.compose.ui.graphics.Path as ComposePath

/** Josh's Glasses' own colour: a warm amber, for the spark and the home card. */
val SPARK = Color(0xFFF2A541)

/**
 * Our own mark for Claude in Josh's Glasses: an eight-pointed spark, long points on the axes and short ones between.
 * Drawn here, not anyone's logo. Points as fractions of the radius, from the top, clockwise.
 */
private fun sparkPoints(cx: Float, cy: Float, r: Float): List<Pair<Float, Float>> = (0 until 16).map { i ->
    val a = -PI / 2 + i * PI / 8
    val reach = when {
        i % 4 == 0 -> 1f // the four long points
        i % 2 == 0 -> 0.55f // the four short ones
        else -> 0.2f // the waist between points
    }
    (cx + r * reach * cos(a).toFloat()) to (cy + r * reach * sin(a).toFloat())
}

/** The spark on the phone, breathing while [pulsing]. */
@Composable
fun SparkMark(modifier: Modifier, color: Color = SPARK, pulsing: Boolean = true) {
    val t = rememberInfiniteTransition(label = "spark")
    val beat by t.animateFloat(
        initialValue = 0.82f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(PULSE_MS.toInt(), easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "beat",
    )
    Canvas(modifier) {
        val s = if (pulsing) beat else 1f
        scale(s, Offset(size.width / 2, size.height / 2)) {
            val pts = sparkPoints(size.width / 2, size.height / 2, size.minDimension / 2)
            val path = ComposePath().apply {
                moveTo(pts[0].first, pts[0].second)
                pts.drop(1).forEach { (x, y) -> lineTo(x, y) }
                close()
            }
            drawPath(path, color.copy(alpha = if (pulsing) 0.55f + 0.45f * (s - 0.82f) / 0.18f else 1f))
        }
    }
}

/** One beat of the pulse. */
const val PULSE_MS = 700L
