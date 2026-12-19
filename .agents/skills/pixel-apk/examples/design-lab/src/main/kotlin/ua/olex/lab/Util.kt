package ua.olex.lab

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput

fun Modifier.androidxScale(scale: Float): Modifier = graphicsLayer { scaleX = scale; scaleY = scale }

/** Reports whether a finger is down on this element, without consuming it. */
fun Modifier.pointerDown(onChange: (Boolean) -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false); onChange(true)
        try { waitForUpOrCancellation() } finally { onChange(false) }
    }
}

fun Modifier.androidxClipBg(color: androidx.compose.ui.graphics.Color): Modifier =
    this.clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).background(color)

@androidx.compose.runtime.Composable
fun Modifier.androidxVerticalScroll(): Modifier = this.verticalScroll(androidx.compose.foundation.rememberScrollState())
