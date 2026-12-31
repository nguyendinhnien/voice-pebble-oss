package vn.voicepebble.notebook

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.unit.Dp

internal val Paper = Color(0xFFFAF5E9)
internal val Ink = Color(0xFF152F2C)
internal val Jade = Color(0xFF10584F)
internal val Muted = Color(0xFF4E635C)
internal val Line = Color(0xFFB6C6BE)
internal val Red = Color(0xFFA23424)

// Art 78ad07a, SVG viewBox 18 21 72 66. Never trim, rotate or stretch the contour.
@Composable
internal fun Pebble(width: Dp, start: Boolean = false, paused: Boolean = false,
    interrupted: Boolean = false, reading: Reading? = null, reduced: Boolean = false) {
    val body = remember {
        Path().apply {
            moveTo(24f, 59f)
            cubicTo(24f, 44f, 44f, 29f, 61f, 29f)
            cubicTo(75f, 29f, 84f, 45f, 84f, 59f)
            cubicTo(84f, 73f, 69f, 79f, 51f, 79f)
            cubicTo(36f, 79f, 24f, 72f, 24f, 59f)
            close()
        }
    }
    val path = remember { Path() }
    val jade = remember {
        Brush.radialGradient(0f to Color(0xFF478878), .52f to Color(0xFF176458), 1f to Color(0xFF083C39),
            center = Offset(40.2f, 36.2f), radius = 55.8f)
    }
    val shade = remember {
        Brush.radialGradient(listOf(Color(0x3B432E14), Color(0x00432E14)),
            center = Offset(54.533f, 82f), radius = 29.333f)
    }
    Canvas(Modifier.width(width).aspectRatio(72f / 66)) {
        val zoom = size.width / 72f
        scale(zoom, zoom, Offset.Zero) {
            translate(-18f, -21f) {
                if (start) {
                    scale(1f, 3.733f / 29.333f, Offset(54.533f, 82f)) {
                        drawCircle(shade, 29.333f, Offset(54.533f, 82f))
                    }
                    scale(1f, 50f / 60f, Offset(54f, 29f)) {
                        // Apply SVG objectBoundingBox gradient without scaling the body itself.
                        path.reset()
                        path.moveTo(24f, 65f)
                        path.cubicTo(24f, 47f, 44f, 29f, 61f, 29f)
                        path.cubicTo(75f, 29f, 84f, 48.2f, 84f, 65f)
                        path.cubicTo(84f, 81.8f, 69f, 89f, 51f, 89f)
                        path.cubicTo(36f, 89f, 24f, 80.6f, 24f, 65f)
                        path.close()
                        drawPath(path, jade)
                    }
                    drawRoundRect(Paper, Offset(49f, 40f), Size(10f, 19f), CornerRadius(5f))
                    drawArc(Paper, 0f, 180f, false, Offset(44f, 43f), Size(20f, 20f),
                        style = Stroke(2.6f, cap = StrokeCap.Round))
                    drawLine(Paper, Offset(54f, 63f), Offset(54f, 68f), 2.6f, StrokeCap.Round)
                    drawLine(Paper, Offset(50f, 68f), Offset(58f, 68f), 2.6f, StrokeCap.Round)
                } else {
                    drawPath(body, Color(0xFFD9DFD3))
                    when {
                        interrupted -> drawLine(Jade, Offset(46f, 62f), Offset(62f, 46f), 4.5f, StrokeCap.Round)
                        paused -> for (x in listOf(49f, 59f)) {
                            drawLine(Jade, Offset(x, 46f), Offset(x, 62f), 4.5f, StrokeCap.Round)
                        }
                        reading?.sound == Sound.Audible -> {
                            val e = if (reduced) 1.0 else reading.amplitude
                            path.reset()
                            path.moveTo(35f, 56f)
                            path.cubicTo(39f, waveY(39f,55f,e), 40f, waveY(40f,46f,e), 45f, waveY(45f,46f,e))
                            path.cubicTo(50f, waveY(50f,46f,e), 48f, waveY(48f,64f,e), 53f, waveY(53f,64f,e))
                            path.cubicTo(58f, waveY(58f,64f,e), 56f, waveY(56f,42f,e), 62f, waveY(62f,42f,e))
                            path.cubicTo(67f, waveY(67f,42f,e), 68f, waveY(68f,55f,e), 73f, 54f)
                            drawPath(path, Jade, style = Stroke(4.5f, cap = StrokeCap.Round))
                        }
                        reading?.sound == Sound.Quiet -> for (x in 44..60 step 8) {
                            drawRoundRect(Jade, Offset(x.toFloat(), 50f), Size(4f, 8f), CornerRadius(2f))
                        }
                    }
                }
            }
        }
    }
}
