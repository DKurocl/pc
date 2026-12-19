package ua.olex.family

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlin.math.abs
import kotlin.math.roundToInt

/** Draw original artwork in a centred 24-unit square. The parent owns the action and its accessible name. */
typealias SymbolDrawing = DrawScope.(progress: Float, ink: Color) -> Unit

/** A persistent state. A restored control starts at its endpoint and rapid changes retarget from its current pose. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun StateSymbol(active: Boolean, modifier: Modifier = Modifier, size: Dp = 24.dp,
    ink: Color = LocalContentColor.current, draw: SymbolDrawing) {
    val target = if (active) 1f else 0f
    val progress = if (decorationOff) null else animateFloatAsState(target,
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(), label = "Symbol state")
    SymbolCanvas(modifier, size, ink, { progress?.value?.coerceIn(0f, 1f) ?: target }, draw)
}

/** One committed action. Both ends of the drawing should have the same resting pose.
 * Reverse from the current pose when the next event interrupts a gesture. */
@Composable
fun ActionSymbol(event: Int, modifier: Modifier = Modifier, size: Dp = 24.dp,
    ink: Color = LocalContentColor.current, durationMillis: Int = FamilyMotion.actionGesture, draw: SymbolDrawing) {
    require(durationMillis > 0)
    val latestEvent by rememberUpdatedState(event)
    val duration by rememberUpdatedState(durationMillis)
    if (decorationOff) {
        SymbolCanvas(modifier, size, ink, { 1f }, draw)
        return
    }
    val phase = remember { Animatable(1f) }
    LaunchedEffect(phase) {
        var target = 1f
        snapshotFlow { latestEvent }.drop(1).collectLatest {
            if (phase.value == target) {
                phase.snapTo(0f)
                target = 1f
            } else {
                target = 1f - target
            }
            val remaining = (duration * abs(target - phase.value)).roundToInt().coerceAtLeast(1)
            phase.animateTo(target, tween(remaining, easing = FamilyMotion.actionEasing))
        }
    }
    SymbolCanvas(modifier, size, ink, { phase.value }, draw)
}

@Composable
private fun SymbolCanvas(modifier: Modifier, extent: Dp, ink: Color, progress: () -> Float, draw: SymbolDrawing) {
    Canvas(modifier.size(extent)) {
        val side = size.minDimension
        withTransform({
            translate((size.width - side) / 2f, (size.height - side) / 2f)
            scale(side / 24f, side / 24f, Offset.Zero)
        }) { draw(progress(), ink) }
    }
}
