package ua.olex.family

import android.os.SystemClock
import android.view.RoundedCorner
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalView
import kotlin.math.*
import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

// A capture can supply the device window geometry when running in a rectangular test window.
internal val LocalPageWindowRadius = staticCompositionLocalOf<Dp?> { null }
internal val LocalPageRefreshRate = staticCompositionLocalOf<Float?> { null }

private fun verticalBackOffset(delta: Float, height: Float, pull: Float, margin: Float): Float {
    if (height <= 0f) return 0f
    val fraction = (abs(delta) / (height / 2f)).coerceAtMost(1f)
    val decelerated = fraction * (2f - fraction)
    return sign(delta) * max(0f, height * .075f * pull - margin) * decelerated
}

/**
 * Where every owner app moves between places, as Google's apps do (one answer, built once).
 *
 * [page] is the page for a place; `null` is the root (the tabs). [current] is where the user is, [backFrom] says where Back leads from
 * a place (`null` is the root) and [depth] orders places so a deeper one slides in from the end and a shallower one from the start.
 *
 * - Settings Activity transitions move both pages on X. The top page fades and the underlying page stays opaque.
 * - During predictive Back the previous page is visible under a scrim. On commit both pages
 *   follow the Shell transition. The system handles Back from the root.
 * - Each place keeps its own saved state (scroll, open sections) while it is out of sight, so Back returns to it as it was left.
 *
 * Pages drawn here get [LocalBackHost] true (this host handles Back) and [LocalPageEnter] none (the host moves them). The root gets
 * [LocalBackHost] false so tab pages that open pages of their own keep their own Back.
 */
@Composable
fun <K : Any> PageHost(
    current: K?,
    backFrom: (K?) -> K?,
    depth: (K?) -> Int,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    page: @Composable (K?) -> Unit,
) {
    val holder = rememberSaveableStateHolder()
    val pageFor: @Composable (K?) -> Unit = { shown ->
        holder.SaveableStateProvider(shown?.let { "page:$it" } ?: "root") {
            CompositionLocalProvider(LocalBackHost provides (shown != null)) { page(shown) }
        }
    }
    val drag = remember { Animatable(0f) }
    val lift = remember { Animatable(0f) }
    val gestureCurve = FamilyMotion.backGestureCurve
    val positionCurve = FamilyMotion.positionCurve
    var easedTime by remember { mutableStateOf(0f) }
    var launchSpeed by remember { mutableStateOf(0f) }
    var flingScale by remember { mutableStateOf(1f) }
    val view = LocalView.current
    val captureRefreshRate = LocalPageRefreshRate.current
    val insets = view.rootWindowInsets
    val captureRadius = LocalPageWindowRadius.current
    val pixels = LocalDensity.current
    val radiusPx = captureRadius?.let { with(pixels) { it.toPx() } } ?: listOf(RoundedCorner.POSITION_TOP_LEFT, RoundedCorner.POSITION_TOP_RIGHT,
        RoundedCorner.POSITION_BOTTOM_LEFT, RoundedCorner.POSITION_BOTTOM_RIGHT)
        .maxOf { insets?.getRoundedCorner(it)?.radius ?: 0 }.toFloat()
    val scrim = if (LocalFamilyDark.current) .8f else .2f
    var fromRight by remember { mutableStateOf(false) }
    var committedFrom by remember { mutableStateOf<K?>(null) }
    var navigationGeneration by remember { mutableIntStateOf(0) }
    val probe = LocalMotionProbe.current
    val layer = if (probe == null) null else remember { mutableMapOf<String, Number>() }
    probe?.observe("foreground") { layer!!.toMap() }
    val density = LocalDensity.current
    val still = decorationOff
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    PredictiveBackHandler(enabled = current != null) { events ->
        val tracker = VelocityTracker()
        launchSpeed = 0f
        var lastVsync = 0L
        var startY = Float.NaN
        try {
            coroutineScope {
                val clock = launch {
                    while (isActive) withFrameNanos { lastVsync = it }
                }
                try {
                    events.collect { e ->
                        fromRight = e.swipeEdge == BackEventCompat.EDGE_RIGHT
                        if (startY.isNaN()) startY = e.touchY
                        lift.snapTo(e.touchY - startY)
                        val pull = gestureCurve.getInterpolation(e.progress.coerceIn(0f, 1f))
                        val time = e.frameTimeMillis.takeIf { it > 0 } ?: SystemClock.uptimeMillis()
                        tracker.addPosition(time, Offset(pull, 0f))
                        drag.snapTo(if (still) 0f else pull)
                    }
                } finally {
                    clock.cancel()
                }
            }
            if (!still && drag.value > 0f) {
                val minimum = if (drag.value < .1f) 120f else 0f
                val speed = (tracker.calculateVelocity().x * 30f).coerceIn(minimum, 1000f)
                launchSpeed = speed
                // Shell primes SpringAnimation at the previous vsync; ValueAnimator
                // starts on the following display pulse. They share the frame clock.
                val hz = (captureRefreshRate ?: view.display?.refreshRate)?.takeIf { it > 0f } ?: 60f
                val period = (1_000_000_000.0 / hz).roundToLong()
                var springStart = lastVsync
                var atRest = false
                do {
                    val now = withFrameNanos { it }
                    if (springStart == 0L) springStart = now - period
                    val seconds = (now - springStart) / 1_000_000_000.0
                    val t = ((now - springStart - period) / (FamilyMotion.commitDurationMs * 1_000_000.0)).coerceIn(0.0, 1.0)
                    easedTime = ((1.0 - cos(PI * t)) / 2.0).toFloat()
                    if (!atRest) {
                        val decay = FamilyMotion.commitDamping * sqrt(FamilyMotion.commitStiffness)
                        val frequency = sqrt(FamilyMotion.commitStiffness - decay * decay)
                        val envelope = -speed * exp(-decay * seconds)
                        val d = envelope * sin(frequency * seconds) / frequency
                        val v = envelope * cos(frequency * seconds) - decay * d
                        atRest = abs(d) < .75 && abs(v) < 46.875
                        flingScale = if (atRest) 1f else min(1f, (1.0 + d / 100.0).toFloat())
                    }
                } while (t < 1.0)
            }
            // Start a settled transition at the destination. Reusing the old transition could
            // draw the outgoing child for one frame after the parent was already visible.
            committedFrom = current
            onBack()
            navigationGeneration++
        } catch (c: CancellationException) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                easedTime = 0f
                flingScale = 1f
                launch { drag.animateTo(0f, FamilyMotion.backCancel) }
                launch { lift.animateTo(0f, FamilyMotion.backCancel) }
            }
            throw c
        }
    }
    val arrived = committedFrom != null && current != committedFrom
    LaunchedEffect(arrived) {
        if (arrived) {
            drag.snapTo(0f)
            lift.snapTo(0f)
            easedTime = 0f
            flingScale = 1f
            committedFrom = null
        }
    }
    val navigation = key(navigationGeneration) { updateTransition(current, label = "page") }
    // The outgoing parent owns its saved state until AnimatedContent finishes removing it.
    val peeking = !arrived && drag.value > 0f && navigation.currentState == current && !navigation.isRunning
    val slide = with(density) { FamilyMotion.activityOffset.roundToPx() }
    val margin = with(density) { 8.dp.toPx() }
    Box(modifier.fillMaxSize().background(Surfaces.page)) {
        CompositionLocalProvider(LocalPageEnter provides PageEnter.NONE) {
            // Under the page being pulled away: the one Back leads to.
            if (peeking) Box(Modifier.fillMaxSize()) {
                val under = if (probe == null) null else remember { mutableMapOf<String, Number>() }
                probe?.observe("under:" + (backFrom(current) ?: "root")) { under!!.toMap() }
                Box(Modifier.fillMaxSize().graphicsLayer {
                    val travel = positionCurve.getInterpolation(easedTime)
                    val initial = min(.95f, (1f - 2f * radiusPx / size.height).coerceAtLeast(0f))
                    val startScale = initial * (1f - .15f * drag.value)
                    scaleX = (startScale + (1f - startScale) * travel) * flingScale
                    scaleY = scaleX
                    translationX = -max(96.dp.toPx(), size.width * initial * .15f) * (1f - travel)
                    shape = RoundedCornerShape(with(density) { radiusPx.toDp() })
                    clip = radiusPx > 0f
                    translationY = verticalBackOffset(lift.value, size.height, drag.value, margin) * (1f - travel)
                    under?.put("offsetYdp", translationY / density.density)
                    under?.put("scale", scaleX)
                    under?.put("offsetXdp", translationX / density.density)
                    under?.put("shadeOpacity", scrim * (1f - easedTime))
                    under?.put("opacity", 1f)
                }) { pageFor(backFrom(current)) }
                Box(Modifier.fillMaxSize().graphicsLayer { alpha = scrim * (1f - easedTime) }
                    .background(Color.Black))
            }
            Box(Modifier.fillMaxSize().graphicsLayer {
                val pull = if (arrived) 0f else drag.value.coerceIn(0f, 1f)
                val travel = if (arrived) 0f else positionCurve.getInterpolation(easedTime)
                val startScale = 1f - .15f * pull
                scaleX = (startScale + (1f - startScale) * travel) * flingScale
                scaleY = scaleX
                val startX = if (fromRight) 0f else pull * (size.width * .075f - margin)
                val targetX = startX + size.width * (1f - startScale) / 2f + 96.dp.toPx()
                translationX = startX + (targetX - startX) * travel
                translationY = verticalBackOffset(lift.value, size.height, pull, margin) * (1f - travel)
                alpha = if (arrived) 1f else (1f - 5f * easedTime).coerceAtLeast(0f)
                val corner = with(density) { radiusPx.toDp() }
                shape = RoundedCornerShape(corner)
                clip = pull > 0f
                if (layer != null) {
                    layer["launchSpeed"] = launchSpeed
                    layer["windowRadiusDp"] = radiusPx / density.density
                    layer["progress"] = pull
                    layer["scale"] = scaleX
                    layer["offsetXdp"] = translationX / density.density
                    layer["offsetYdp"] = translationY / density.density
                    layer["opacity"] = alpha
                    layer["cornerDp"] = corner.value
                }
            }.background(Surfaces.page)) {
                navigation.AnimatedContent(
                    modifier = Modifier.fillMaxSize(),
                    transitionSpec = {
                        val forward = depth(targetState) > depth(initialState)
                        val sign = if (rtl) -1 else 1
                        if (still || depth(targetState) == depth(initialState)) EnterTransition.None togetherWith ExitTransition.None
                        else {
                            val distance = if (forward) sign * slide else -sign * slide
                            val travel = tween<androidx.compose.ui.unit.IntOffset>(FamilyMotion.activityTravel, easing = if (forward) FamilyMotion.openPosition else FamilyMotion.activityEasing)
                            val entering = slideInHorizontally(travel) { distance }
                            val leaving = slideOutHorizontally(travel) { -distance }
                            if (forward) {
                                (entering + fadeIn(tween(FamilyMotion.activityFade, FamilyMotion.activityOpenFadeDelay, LinearEasing))) togetherWith leaving
                            } else {
                                (entering togetherWith (leaving + fadeOut(tween(FamilyMotion.activityFade, FamilyMotion.activityCloseFadeDelay, LinearEasing)))).apply {
                                    targetContentZIndex = -1f
                                }
                            }
                        }
                    },
                ) { shown ->
                    probe?.observe("page:" + (shown ?: "root")) { transition.layerValues(density.density) }
                    val transitioning = navigation.isRunning || navigation.currentState != navigation.targetState
                    val paper = if (transitioning) Modifier.background(Surfaces.page) else Modifier
                    Box(Modifier.fillMaxSize().then(paper)) { pageFor(shown) }
                }
            }
        }
    }
}
