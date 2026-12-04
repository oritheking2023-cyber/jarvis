package com.zenn.jarvis

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import kotlin.math.cos
import kotlin.math.sin

val Cyan = Color(0xFF2EC5FF)

/** The glowing Iron Man–style Jarvis orb. Reacts to your voice and his. */
@Composable
fun Orb(status: JarvisState.Status, level: Float, modifier: Modifier = Modifier) {
    val inf = rememberInfiniteTransition(label = "orb")
    val spin by inf.animateFloat(
        0f, 360f, infiniteRepeatable(tween(9000, easing = LinearEasing)), label = "spin"
    )
    val breathe by inf.animateFloat(
        0f, 1f, infiniteRepeatable(tween(1600), RepeatMode.Reverse), label = "breathe"
    )
    val talk by inf.animateFloat(
        0f, 1f, infiniteRepeatable(tween(240), RepeatMode.Reverse), label = "talk"
    )
    val target = when (status) {
        JarvisState.Status.OFF -> 0f
        JarvisState.Status.SPEAKING -> 0.35f + 0.45f * talk
        JarvisState.Status.HEARING -> level.coerceIn(0f, 1f)
        JarvisState.Status.THINKING -> 0.25f + 0.25f * breathe
        JarvisState.Status.LISTENING -> 0.08f * breathe + level * 0.5f
    }
    val energy by animateFloatAsState(target, tween(90), label = "energy")
    val a = if (status == JarvisState.Status.OFF) 0.35f else 1f
    val spinSpeed = if (status == JarvisState.Status.THINKING) 2.5f else 1f

    Canvas(modifier) {
        val c = center
        val r = size.minDimension / 2f

        // Outer glow
        val glowR = r * (0.55f + 0.3f * energy)
        drawCircle(
            Brush.radialGradient(listOf(Cyan.copy(alpha = 0.45f * a), Color.Transparent), c, glowR),
            radius = glowR, center = c
        )

        // Faint outer circle
        drawCircle(Cyan.copy(alpha = 0.18f * a), radius = r * 0.95f, center = c, style = Stroke(1.5f))

        // Thin counter-rotating ring
        val outR = r * 0.62f
        rotate(-spin * 0.6f, c) {
            drawArc(
                Cyan.copy(alpha = 0.6f * a), 0f, 290f, false,
                Offset(c.x - outR, c.y - outR), Size(outR * 2, outR * 2), style = Stroke(3f)
            )
        }

        // Thick segmented ring
        val ringR = r * 0.45f
        val stroke = r * 0.075f
        rotate(spin * spinSpeed, c) {
            for (k in 0 until 6) {
                drawArc(
                    Cyan.copy(alpha = (0.55f + 0.45f * energy) * a),
                    k * 60f + 6f, 36f + 12f * energy, false,
                    Offset(c.x - ringR, c.y - ringR), Size(ringR * 2, ringR * 2),
                    style = Stroke(stroke, cap = StrokeCap.Round)
                )
            }
        }

        // Dotted inner ring
        val dots = 48
        val dotR = r * 0.32f
        for (i in 0 until dots) {
            val ang = Math.toRadians(i * 360.0 / dots - spin * 0.5)
            drawCircle(
                Cyan.copy(alpha = 0.5f * a), radius = 2.5f,
                center = Offset(c.x + dotR * cos(ang).toFloat(), c.y + dotR * sin(ang).toFloat())
            )
        }

        // Bright core
        val coreR = r * (0.17f + 0.07f * energy)
        drawCircle(
            Brush.radialGradient(
                listOf(Color.White.copy(alpha = a), Cyan.copy(alpha = 0.9f * a), Color.Transparent), c, coreR
            ),
            radius = coreR, center = c
        )
    }
}
