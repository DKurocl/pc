package ua.olex.family

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * A setting that is a number changed in place, in a settings group: the title and the value on one line, the slider
 * under it, in the row's own shape (outer corners round, joins tight). For a live control such as a remote's volume;
 * a number that is set once and left goes on its own page instead (FAMILY-STYLE section 4).
 */
@Composable
fun SliderRow(
    place: RowPlace, title: String, reading: String, value: Float, onChange: (Float) -> Unit,
    modifier: Modifier = Modifier, range: ClosedFloatingPointRange<Float> = 0f..1f, steps: Int = 0, enabled: Boolean = true,
    onChangeFinished: (() -> Unit)? = null,
) {
    val outer = UiTokens.rowOuterCorner; val inner = UiTokens.innerCorner
    val shape = RoundedCornerShape(if (place.first) outer else inner, if (place.first) outer else inner, if (place.last) outer else inner, if (place.last) outer else inner)
    val cs = MaterialTheme.colorScheme
    Surface(modifier.fillMaxWidth(), shape = shape, color = Surfaces.card) {
        Column(Modifier.heightIn(min = UiTokens.rowMinHeight).padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 20.sp, letterSpacing = 0.sp, fontWeight = FontWeight.Medium),
                    color = if (enabled) cs.onSurface else cs.onSurfaceVariant)
                RollingNumber(reading, MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, tabular = true)
            }
            androidx.compose.material3.Slider(value, onChange, Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = title },
                enabled = enabled, valueRange = range, steps = steps, onValueChangeFinished = onChangeFinished)
        }
    }
}

/**
 * Media transport, as Google's players lay it out: Previous and Next plain, Play or Pause a big tonal button between
 * them. Each reports the family haptic (skip, play, pause); a control the player does not offer is shown disabled.
 */
@Composable
fun MediaTransport(
    playing: Boolean, onPrevious: () -> Unit, onPlayPause: () -> Unit, onNext: () -> Unit, modifier: Modifier = Modifier,
    canPrevious: Boolean = true, canPlayPause: Boolean = true, canNext: Boolean = true,
) {
    val haptics = rememberHaptics()
    val ink = MaterialTheme.colorScheme.onSurface
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
        IconButton({ haptics.skip(false); onPrevious() }, Modifier.size(56.dp).semantics { contentDescription = "Previous" }, enabled = canPrevious) {
            Symbol(Glyph.SKIP_PREVIOUS, size = 28.dp, color = if (canPrevious) ink else ink.copy(alpha = .38f), filled = true)
        }
        FilledTonalIconButton(onClick = { if (playing) haptics.pause() else haptics.play(); onPlayPause() },
            modifier = Modifier.size(width = 96.dp, height = 64.dp).semantics { contentDescription = if (playing) "Pause" else "Play" },
            enabled = canPlayPause, shapes = IconButtonDefaults.shapes()) {
            Symbol(if (playing) Glyph.PAUSE else Glyph.PLAY_ARROW, size = 32.dp, filled = true,
                color = if (canPlayPause) MaterialTheme.colorScheme.onSecondaryContainer else ink.copy(alpha = .38f))
        }
        IconButton({ haptics.skip(true); onNext() }, Modifier.size(56.dp).semantics { contentDescription = "Next" }, enabled = canNext) {
            Symbol(Glyph.SKIP_NEXT, size = 28.dp, color = if (canNext) ink else ink.copy(alpha = .38f), filled = true)
        }
    }
}
