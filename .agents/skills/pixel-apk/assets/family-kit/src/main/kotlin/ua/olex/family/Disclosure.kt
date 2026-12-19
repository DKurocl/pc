package ua.olex.family

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.constrainHeight
import kotlin.math.roundToInt

/** One reversible clock for the indicator, clipped rows and optional viewport adjustment. */
@Composable
fun rememberDisclosure(open: Boolean): Disclosure {
    val progress = animateFloatAsState(if (open) 1f else 0f,
        if (decorationOff) snap() else MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "Disclosure")
    return remember(open, progress) { Disclosure(open, progress) }
}

@Stable
class Disclosure internal constructor(private val open: Boolean, private val fraction: State<Float>) {
    val progress: Float get() = fraction.value.coerceIn(0f, 1f)

    @Composable
    fun Chevron(color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
        Symbol(Glyph.EXPAND_MORE, Modifier.graphicsLayer { rotationZ = 180f * progress }, color = color)
    }

    /** Keep the real rows on screen throughout exit. A second tap reverses from their current height. */
    @Composable
    fun Content(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
        val movingOrOpen by remember(fraction) { derivedStateOf { fraction.value > 0f } }
        if (open || movingOrOpen) {
            val semantics = if (open) Modifier else Modifier.clearAndSetSemantics {}
            Box(modifier.then(semantics).clipToBounds().layout { measurable, constraints ->
                val child = measurable.measure(constraints)
                val height = constraints.constrainHeight((child.height * progress).roundToInt())
                layout(child.width, height) { child.placeRelative(0, 0) }
            }) { content() }
        }
    }
}
