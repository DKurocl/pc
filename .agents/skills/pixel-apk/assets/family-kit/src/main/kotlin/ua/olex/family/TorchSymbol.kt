package ua.olex.family

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp

/** A stationary torch body with a sliding thumb switch and three rays opening from the lens. */
@Composable
internal fun TorchSymbol(on: Boolean, ink: Color, size: Dp) {
    val body = remember { Path().apply {
        moveTo(7.4f, 7.6f)
        lineTo(16.6f, 7.6f)
        lineTo(16.6f, 9.7f)
        lineTo(14.2f, 13f)
        lineTo(14.2f, 20.7f)
        quadraticTo(14.2f, 21.5f, 13.4f, 21.5f)
        lineTo(10.6f, 21.5f)
        quadraticTo(9.8f, 21.5f, 9.8f, 20.7f)
        lineTo(9.8f, 13f)
        lineTo(7.4f, 9.7f)
        close()
    } }
    StateSymbol(on, size = size, ink = ink) { phase, color ->
        drawPath(body, color, style = Stroke(1.5f, join = StrokeJoin.Round))
        drawLine(color, Offset(7.8f, 10f), Offset(16.2f, 10f), 1.2f)
        drawCircle(color, radius = .86f, center = Offset(12f, 17.2f - 2f * phase))
        val spread = ((phase - .18f) / .82f).coerceIn(0f, 1f)
        if (spread > 0f) {
            val light = color.copy(alpha = color.alpha * spread)
            for (ray in -1..1) {
                val root = Offset(12f + ray * 3.5f, 4.8f)
                val tip = root + Offset(ray * 1.5f, if (ray == 0) -3.3f else -2.3f) * spread
                drawLine(light, root, tip, 1.5f, cap = StrokeCap.Round)
            }
        }
    }
}
