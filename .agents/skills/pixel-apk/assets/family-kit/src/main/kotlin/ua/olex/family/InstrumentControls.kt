package ua.olex.family

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** A section in a launcher grid. Text wraps and the whole card opens one destination. */
@Composable
fun DestinationTile(title: String, summary: String, glyph: Glyph, accent: Accent, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val haptics = rememberHaptics()
    Surface(onClick = { haptics.tick(); onClick() }, shape = RoundedCornerShape(UiTokens.outerCorner),
        color = Surfaces.card, modifier = modifier.cardPress().semantics { role = Role.Button }) {
        Column(Modifier.padding(UiTokens.pageGutter), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AccentDisc(glyph, accent)
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A live value with one spoken reading. Long values and words reflow at the user's font size. */
@Composable
fun FamilyReading(value: String, caption: String?, modifier: Modifier = Modifier, good: Boolean = false) {
    val type = MaterialTheme.typography
    val measurer = rememberTextMeasurer()
    val tone = if (good) Status.good() else null
    val ink = tone?.ink ?: MaterialTheme.colorScheme.onSurface
    HeroCard(modifier, container = tone?.paper ?: Surfaces.card) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                val style = listOf(type.displayLarge, type.displaySmall, type.headlineMedium).firstOrNull {
                    measurer.measure(value, it, softWrap = false).size.width <= constraints.maxWidth
                }
                if (style != null && value.any { it.isDigit() }) RollingNumber(value, style, color = ink)
                else Text(value, style = style ?: type.titleLarge, color = ink, textAlign = TextAlign.Center,
                    modifier = Modifier.clearAndSetSemantics { contentDescription = value })
            }
            if (caption != null) Text(caption, style = type.bodyLarge,
                color = tone?.ink ?: MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
    }
}

/** Announce the physical unit or device setting associated with the slider's numeric progress. */
@Composable
fun FamilySlider(label: String, reading: String, value: Float, onChange: (Float) -> Unit,
    modifier: Modifier = Modifier, range: ClosedFloatingPointRange<Float> = 0f..1f, steps: Int = 0) {
    Slider(value, onChange, modifier.fillMaxWidth().heightIn(min = 48.dp).semantics {
        contentDescription = label
        stateDescription = reading
    }, valueRange = range, steps = steps)
}

/** A page's primary on/off control, labelled even when the visual consists of one symbol. */
@Composable
fun FamilyIconSwitch(label: String, checked: Boolean, glyph: Glyph, onChange: () -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Surface(checked = checked, onCheckedChange = { onChange() }, shape = CircleShape,
        color = if (checked) cs.primary else cs.surfaceContainerHighest,
        modifier = modifier.size(144.dp).semantics { role = Role.Switch; contentDescription = label }) {
        androidx.compose.foundation.layout.Box(contentAlignment = Alignment.Center) {
            val ink = if (checked) cs.onPrimary else cs.onSurfaceVariant
            if (glyph == Glyph.FLASHLIGHT_ON || glyph == Glyph.FLASHLIGHT_OFF) {
                TorchSymbol(glyph == Glyph.FLASHLIGHT_ON, ink, 64.dp)
            } else {
                Symbol(glyph, size = 64.dp, filled = checked, color = ink)
            }
        }
    }
}
