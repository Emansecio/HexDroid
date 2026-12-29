package io.emansec.hex.ui.bubble

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.emansec.hex.ui.theme.HexPalette
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

enum class HexRuneVisualMode {
    IDLE,
    RECORDING,
    TRANSCRIBING,
    SUCCESS_CHECK,
    CLIPBOARD_SAVED,
    ERROR_CANCEL
}

// Precomputed pointy-top hexagon unit coordinates (-90 deg start) -> zero trig calls per frame
private val HEX_COS = FloatArray(6) { i -> cos((-90.0 + i * 60.0) * (PI / 180.0)).toFloat() }
private val HEX_SIN = FloatArray(6) { i -> sin((-90.0 + i * 60.0) * (PI / 180.0)).toFloat() }

/**
 * Brand hexagonal rune optimized with drawWithCache + Path.rewind() and deferred draw-phase
 * state reads (zero allocations per frame and 0 fps in IDLE/static confirmation modes).
 */
@Composable
fun HexRuneMark(
    mode: HexRuneVisualMode,
    voiceEnergyProvider: () -> Float = { 0f },
    size: Dp = 26.dp,
    modifier: Modifier = Modifier
) {
    val isAnimatedMode = mode == HexRuneVisualMode.RECORDING || mode == HexRuneVisualMode.TRANSCRIBING
    val breatheState = if (isAnimatedMode) {
        val infinite = rememberInfiniteTransition(label = "hex_rune_loop")
        infinite.animateFloat(
            initialValue = 0.95f,
            targetValue = 1.055f,
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = if (mode == HexRuneVisualMode.TRANSCRIBING) 780 else 1100,
                    easing = FastOutSlowInEasing
                ),
                repeatMode = RepeatMode.Reverse
            ),
            label = "breathe"
        )
    } else {
        null
    }
    val orbitalState = if (isAnimatedMode) {
        val infinite = rememberInfiniteTransition(label = "hex_rune_orbit")
        infinite.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = if (mode == HexRuneVisualMode.TRANSCRIBING) 850 else 1900,
                    easing = LinearEasing
                ),
                repeatMode = RepeatMode.Restart
            ),
            label = "orbital_deg"
        )
    } else {
        null
    }

    Spacer(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val cx = this.size.width / 2f
                val cy = this.size.height / 2f
                val maxR = minOf(cx, cy) * 0.90f
                val hexPath = Path()
                val glyphPath = Path()

                val strokeOuter = Stroke(
                    width = 1.85.dp.toPx(),
                    join = StrokeJoin.Round,
                    cap = StrokeCap.Round
                )
                val strokeMid = Stroke(
                    width = 1.5.dp.toPx(),
                    join = StrokeJoin.Round,
                    cap = StrokeCap.Round
                )
                val strokeCheck = Stroke(
                    width = 2.25.dp.toPx(),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round
                )
                val strokeClip = Stroke(
                    width = 1.75.dp.toPx(),
                    join = StrokeJoin.Round
                )

                onDrawBehind {
                    when (mode) {
                        HexRuneVisualMode.SUCCESS_CHECK -> {
                            glyphPath.rewind()
                            glyphPath.moveTo(cx - maxR * 0.44f, cy + maxR * 0.04f)
                            glyphPath.lineTo(cx - maxR * 0.12f, cy + maxR * 0.36f)
                            glyphPath.lineTo(cx + maxR * 0.48f, cy - maxR * 0.30f)
                            drawPath(
                                path = glyphPath,
                                color = HexPalette.EmeraldInjected,
                                style = strokeCheck
                            )
                        }

                        HexRuneVisualMode.CLIPBOARD_SAVED -> {
                            val w = maxR * 0.72f
                            val h = maxR * 0.86f
                            glyphPath.rewind()
                            glyphPath.moveTo(cx - w / 2f, cy - h * 0.34f)
                            glyphPath.lineTo(cx + w / 2f, cy - h * 0.34f)
                            glyphPath.lineTo(cx + w / 2f, cy + h / 2f)
                            glyphPath.lineTo(cx - w / 2f, cy + h / 2f)
                            glyphPath.close()
                            drawPath(
                                path = glyphPath,
                                color = HexPalette.InkPrimary,
                                style = strokeClip
                            )
                            drawLine(
                                color = HexPalette.AmberClipboard,
                                start = Offset(cx - w * 0.24f, cy - h * 0.50f),
                                end = Offset(cx + w * 0.24f, cy - h * 0.50f),
                                strokeWidth = 2.1.dp.toPx(),
                                cap = StrokeCap.Round
                            )
                        }

                        HexRuneVisualMode.ERROR_CANCEL -> {
                            val d = maxR * 0.36f
                            drawLine(
                                color = HexPalette.CrimsonCancel,
                                start = Offset(cx - d, cy - d),
                                end = Offset(cx + d, cy + d),
                                strokeWidth = 2.1.dp.toPx(),
                                cap = StrokeCap.Round
                            )
                            drawLine(
                                color = HexPalette.CrimsonCancel,
                                start = Offset(cx + d, cy - d),
                                end = Offset(cx - d, cy + d),
                                strokeWidth = 2.1.dp.toPx(),
                                cap = StrokeCap.Round
                            )
                        }

                        else -> {
                            val breathe = breatheState?.value ?: 1f
                            val orbitalDeg = orbitalState?.value ?: 0f
                            val voiceEnergy = if (mode == HexRuneVisualMode.RECORDING) {
                                voiceEnergyProvider()
                            } else {
                                0f
                            }

                            val energyBoost = (voiceEnergy * 0.16f).coerceIn(0f, 0.18f)
                            val outerScale = when (mode) {
                                HexRuneVisualMode.RECORDING -> 1.0f + energyBoost
                                HexRuneVisualMode.TRANSCRIBING -> 0.98f
                                else -> 1.0f
                            }
                            val outerColor = when (mode) {
                                HexRuneVisualMode.RECORDING -> HexPalette.InkPrimary
                                HexRuneVisualMode.TRANSCRIBING -> HexPalette.AccentBright
                                else -> HexPalette.InkPrimary.copy(alpha = 0.92f)
                            }
                            val midColor = when (mode) {
                                HexRuneVisualMode.RECORDING -> HexPalette.AccentBright
                                HexRuneVisualMode.TRANSCRIBING -> HexPalette.VioletPolish
                                else -> HexPalette.AccentPrimary.copy(alpha = 0.88f)
                            }

                            val outerRot = when (mode) {
                                HexRuneVisualMode.RECORDING -> orbitalDeg * 0.85f
                                HexRuneVisualMode.TRANSCRIBING -> orbitalDeg
                                else -> 0f
                            }
                            val midRot = when (mode) {
                                HexRuneVisualMode.RECORDING -> -orbitalDeg * 1.35f
                                HexRuneVisualMode.TRANSCRIBING -> -orbitalDeg * 1.65f
                                else -> 0f
                            }

                            rotate(degrees = outerRot, pivot = Offset(cx, cy)) {
                                drawCachedHex(hexPath, cx, cy, maxR * outerScale, outerColor, strokeOuter)
                            }
                            rotate(degrees = midRot, pivot = Offset(cx, cy)) {
                                drawCachedHex(
                                    hexPath,
                                    cx,
                                    cy,
                                    maxR * 0.64f * (1f + energyBoost * 0.6f),
                                    midColor,
                                    strokeMid
                                )
                            }

                            val coreScale = when (mode) {
                                HexRuneVisualMode.RECORDING -> (0.31f + voiceEnergy * 0.13f).coerceIn(0.28f, 0.44f)
                                HexRuneVisualMode.TRANSCRIBING -> 0.30f * breathe
                                else -> 0.30f
                            }
                            drawCachedHex(
                                hexPath,
                                cx,
                                cy,
                                maxR * coreScale,
                                if (mode == HexRuneVisualMode.RECORDING) HexPalette.AccentBright else HexPalette.InkPrimary,
                                null
                            )
                        }
                    }
                }
            }
    )
}

private fun DrawScope.drawCachedHex(
    path: Path,
    cx: Float,
    cy: Float,
    radius: Float,
    color: Color,
    stroke: Stroke?
) {
    path.rewind()
    for (i in 0 until 6) {
        val x = cx + radius * HEX_COS[i]
        val y = cy + radius * HEX_SIN[i]
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    path.close()
    drawPath(
        path = path,
        color = color,
        style = stroke ?: Fill
    )
}
