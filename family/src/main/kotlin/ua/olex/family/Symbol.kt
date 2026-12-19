package ua.olex.family

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private object SymbolFont {
    @Volatile private var typeface: Typeface? = null
    fun get(ctx: android.content.Context): Typeface = typeface ?: ctx.resources.getFont(R.font.material_symbols).also { typeface = it }
}

private class SymbolPaint(context: android.content.Context) : Paint(ANTI_ALIAS_FLAG) {
    private var lastFill = -1
    private var lastWeight = -1
    init { typeface = SymbolFont.get(context); textAlign = Align.CENTER }
    fun setAxes(fill: Float, weight: Float) {
        val f = (fill.coerceIn(0f, 1f) * 32f).toInt(); val w = weight.toInt()
        if (f == lastFill && w == lastWeight) return
        fontVariationSettings = "'FILL' ${f / 32f}, 'wght' $w"; lastFill = f; lastWeight = w
    }
}

/**
 * A Material Symbol on the font's own FILL and wght axes: [filled] grows the fill, [bold] thickens
 * the stroke, [pressed] presses the glyph in. Animates only when one of those changes (never idle),
 * and snaps in Battery Saver.
 */
@Composable
fun Symbol(
    glyph: Glyph, modifier: Modifier = Modifier, size: Dp = 24.dp, color: Color = LocalContentColor.current,
    filled: Boolean = false, bold: Boolean = false, pressed: Boolean = false,
) {
    val ctx = LocalContext.current
    val motion = MaterialTheme.motionScheme
    val still = decorationOff
    val fill by animateFloatAsState(if (filled) 1f else 0f, if (still) snap() else motion.defaultEffectsSpec(), label = "fill")
    val weight by animateFloatAsState(if (bold) 600f else 400f, if (still) snap() else motion.fastSpatialSpec(), label = "weight")
    val press by animateFloatAsState(if (pressed && !still) 0.92f else 1f, if (still) snap() else motion.fastSpatialSpec(), label = "press")
    val paint = remember(ctx) { SymbolPaint(ctx) }
    Canvas(modifier.size(size).graphicsLayer { scaleX = press; scaleY = press }) {
        val em = this.size.minDimension
        paint.textSize = em; paint.color = color.toArgb(); paint.setAxes(fill, weight)
        drawContext.canvas.nativeCanvas.drawText(glyph.text, this.size.width / 2, (this.size.height + em) / 2, paint)
    }
}
