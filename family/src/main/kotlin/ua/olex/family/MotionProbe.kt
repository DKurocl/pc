package ua.olex.family

import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.Transition
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.IntOffset

/** Optional draw inspection. Only a film host installs readers; apps allocate no frame records. */
internal interface MotionProbe {
    fun register(key: String, sample: () -> Map<String, Number>)
    fun remove(key: String)
}

internal val LocalMotionProbe = staticCompositionLocalOf<MotionProbe?> { null }

@Composable
internal fun MotionProbe.observe(key: String, sample: () -> Map<String, Number>) {
    val latest = rememberUpdatedState(sample)
    DisposableEffect(this, key) {
        register(key) { latest.value() }
        onDispose { remove(key) }
    }
}

/** Compose owns the AnimatedVisibility alpha and slide. Read the running child transition itself. */
internal fun Transition<EnterExitState>.layerValues(density: Float): Map<String, Number> {
    val slide = animations.firstNotNullOfOrNull { it.value as? IntOffset } ?: IntOffset.Zero
    val alpha = animations.firstOrNull { it.label.contains("alpha", ignoreCase = true) }?.value as? Float ?: 1f
    return mapOf("opacity" to alpha, "offsetXdp" to slide.x / density, "offsetYdp" to slide.y / density, "scale" to 1f)
}
