package ua.olex.family

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * A pending summary only. Weather capture at 13.2 to 14.8 s shows one full-width period per second.
 * Both lines share a wavelength. The shorter one begins a third of a period ahead.
 */
@Composable
internal fun SummaryLines(label: String, modifier: Modifier = Modifier, animate: Boolean = true) {
    val phase = if (animate && !decorationOff) {
        rememberInfiniteTransition(label = "Summary").animateFloat(0f, 1f,
            infiniteRepeatable(tween(FamilyMotion.summaryPass, easing = LinearEasing)), label = "Summary sweep")
    } else null
    val blue = if (LocalFamilyDark.current) Color(0xFF435E84) else Color(0xFFA4C7F3)
    val violet = if (LocalFamilyDark.current) Color(0xFF73669A) else Color(0xFFD2C8FB)
    val colors = listOf(violet, blue, violet)
    Canvas(modifier.fillMaxWidth().height(44.dp).semantics {
        contentDescription = label
        progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
    }) {
        if (size.width <= 0f) return@Canvas
        val shift = phase?.value ?: 0f
        for (row in 0..1) {
            val x = size.width * (shift - row / 3f)
            drawRoundRect(
                brush = Brush.horizontalGradient(colors, startX = x, endX = x + size.width, tileMode = TileMode.Repeated),
                topLeft = Offset(0f, row * 24.dp.toPx()),
                size = Size(size.width * (if (row == 0) 1f else .6f), 20.dp.toPx()),
                cornerRadius = CornerRadius(4.dp.toPx()),
            )
        }
    }
}

/**
 * Paint the ready card at its natural height immediately. Only the space the list reserves
 * for it changes over time. Clipping the card to that space would cut off the last line.
 * The first measurement (including a restored page) never animates from zero.
 */
@Composable
internal fun Modifier.summaryReflow(details: Transition<Boolean>, animate: Boolean = true): Modifier {
    if (!animate || decorationOff || details.currentState || details.targetState) return this
    val scope = rememberCoroutineScope()
    // Keep the next heading visible even if a large font adds several extra lines.
    val travel = with(LocalDensity.current) { 26.dp.roundToPx() }
    val reserved = remember { Animatable(-1f) }
    return zIndex(1f).layout { measurable, constraints ->
        val card = measurable.measure(constraints)
        val space = reserved.value
        val height = if (space < 0f) card.height else
            constraints.constrainHeight(space.roundToInt().coerceAtLeast(card.height - travel))
        layout(card.width, height) { card.placeRelative(0, 0) }
    }.onSizeChanged { size ->
        scope.launch {
            val height = size.height.toFloat()
            if (reserved.value < 0f) reserved.snapTo(height)
            else {
                if (reserved.value < height - travel) reserved.snapTo(height - travel)
                reserved.animateTo(height, tween(FamilyMotion.summaryTravel, easing = FamilyMotion.summaryCurve))
            }
        }
    }
}

/** Only a deliberate expansion or collapse gets a small spring. Keep the rows during exit. */
@Composable
internal fun Transition<Boolean>.SummaryDetails(animate: Boolean = true, content: @Composable () -> Unit) {
    // Switching a running visibility transition to snap can leave a clipped frame.
    if (!animate || decorationOff) {
        if (targetState) content()
        return
    }
    val motion = FamilyMotion.summarySpring<IntSize>()
    AnimatedVisibility(visible = { it },
        enter = expandVertically(motion, expandFrom = Alignment.Top) +
            fadeIn(tween(FamilyMotion.detailsIn)),
        exit = shrinkVertically(motion, shrinkTowards = Alignment.Top) +
            fadeOut(tween(FamilyMotion.detailsOut))
    ) { content() }
}
