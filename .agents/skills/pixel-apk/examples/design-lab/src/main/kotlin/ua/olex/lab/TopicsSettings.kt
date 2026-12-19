@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package ua.olex.lab

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.toShape
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ua.olex.family.Accent
import ua.olex.family.AccentDisc
import ua.olex.family.FamilyRow
import ua.olex.family.Glyph
import ua.olex.family.GroupTitle
import ua.olex.family.MainSwitchBar
import ua.olex.family.PixelSwitch
import ua.olex.family.RowPlace
import ua.olex.family.Surfaces
import ua.olex.family.Symbol
import ua.olex.family.SwitchRow

/** A group of rows built from numbers, so a corner, a gap or a height can be felt before it is chosen. */
@Composable
fun RowsDemo(
    outer: Dp, inner: Dp, gap: Dp, minHeight: Dp = 72.dp, container: Color = Surfaces.card,
    leading: (@Composable (Int) -> Unit)? = null, trailing: @Composable (Int) -> Unit = {},
    titles: List<Pair<String, String>> = listOf("Smooth pause and play" to "Fade in and out", "Battery saver" to "Audio chip plays while the screen is off", "Sound delay" to "Automatic"),
) {
    Column(verticalArrangement = Arrangement.spacedBy(gap)) {
        titles.forEachIndexed { i, (t, s) ->
            val first = i == 0; val last = i == titles.lastIndex
            Surface(shape = RoundedCornerShape(if (first) outer else inner, if (first) outer else inner, if (last) outer else inner, if (last) outer else inner),
                color = container, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.heightIn(min = minHeight).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    leading?.invoke(i)
                    Column(Modifier.weight(1f)) {
                        Text(t, style = MaterialTheme.typography.bodyLarge)
                        Text(s, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    trailing(i)
                }
            }
        }
    }
}

private val accents = listOf(Accent.SOUND to Glyph.TUNE, Accent.BATTERY to Glyph.BATTERY_FULL, Accent.CONNECTION to Glyph.WIFI)

fun settingsTopics(): List<Topic> {
    val cat = "Settings rows"
    return listOf(
        Topic("rows.corners", cat, "How round are the groups of settings rows?", listOf(
            Variant("28 / 4", listOf(Tune("Outer corner", 8f, 40f, 28f), Tune("Inner corner", 0f, 16f, 4f), Tune("Gap", 0f, 12f, 2f))) { v ->
                RowsDemo(v["Outer corner"].dp, v["Inner corner"].dp, v["Gap"].dp, trailing = { PixelSwitch(it != 1) })
            },
            Variant("20 / 6", listOf(Tune("Outer corner", 8f, 40f, 20f), Tune("Inner corner", 0f, 16f, 6f), Tune("Gap", 0f, 12f, 3f))) { v ->
                RowsDemo(v["Outer corner"].dp, v["Inner corner"].dp, v["Gap"].dp, trailing = { PixelSwitch(it != 1) })
            },
            Variant("Full pills", listOf(Tune("Gap", 0f, 12f, 4f))) { v -> RowsDemo(36.dp, 36.dp, v["Gap"].dp, trailing = { PixelSwitch(it != 1) }) },
            Variant("One card, hairlines") { _ ->
                Surface(shape = RoundedCornerShape(28.dp), color = Surfaces.card) {
                    Column { listOf("Smooth pause and play", "Battery saver", "Sound delay").forEachIndexed { i, t ->
                        if (i > 0) androidx.compose.material3.HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(t, Modifier.weight(1f)); PixelSwitch(i != 1) }
                    } }
                }
            },
        )),
        Topic("rows.height", cat, "How tall is a settings row?", listOf(
            Variant("Settings-like", listOf(Tune("Min height", 48f, 96f, 72f))) { v -> RowsDemo(28.dp, 4.dp, 2.dp, v["Min height"].dp, trailing = { PixelSwitch(true) }) },
            Variant("Compact", listOf(Tune("Min height", 48f, 96f, 56f))) { v -> RowsDemo(20.dp, 4.dp, 2.dp, v["Min height"].dp, trailing = { PixelSwitch(true) }) },
            Variant("Roomy", listOf(Tune("Min height", 48f, 120f, 88f))) { v -> RowsDemo(28.dp, 4.dp, 4.dp, v["Min height"].dp, trailing = { PixelSwitch(true) }) },
        )),
        Topic("rows.tone", cat, "Which tone do rows have on the page?", listOf(
            Variant("Page container, rows bright/high") { _ -> Surface(color = Surfaces.page) { RowsDemo(28.dp, 4.dp, 2.dp) } },
            Variant("Page surface, rows container high") { _ ->
                Surface(color = MaterialTheme.colorScheme.surface) { RowsDemo(28.dp, 4.dp, 2.dp, container = MaterialTheme.colorScheme.surfaceContainerHigh) } },
            Variant("Page container low, rows highest") { _ ->
                Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) { RowsDemo(28.dp, 4.dp, 2.dp, container = MaterialTheme.colorScheme.surfaceContainerHighest) } },
            Variant("Tinted rows (secondary container)") { _ -> RowsDemo(28.dp, 4.dp, 2.dp, container = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f)) },
        )),
        Topic("rows.leading", cat, "Icons on rows: where, and in what?", listOf(
            Variant("Text only inside, discs on entries") { _ ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    FamilyRow(RowPlace(true, false), "Equalizer", "EQ per output", leading = { AccentDisc(Glyph.TUNE, Accent.SOUND) }, onClick = {})
                    FamilyRow(RowPlace(false, true), "Smooth pause", "Fade in and out", onClick = {})
                }
            },
            Variant("Coloured discs on every row") { _ -> RowsDemo(28.dp, 4.dp, 2.dp, leading = { AccentDisc(accents[it % 3].second, accents[it % 3].first) }) },
            Variant("Plain tonal icons") { _ ->
                RowsDemo(28.dp, 4.dp, 2.dp, leading = { Symbol(accents[it % 3].second, color = MaterialTheme.colorScheme.primary) }) },
            Variant("Icons in tonal squircles") { _ ->
                RowsDemo(28.dp, 4.dp, 2.dp, leading = { Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.size(40.dp)) {
                    Box(contentAlignment = Alignment.Center) { Symbol(accents[it % 3].second, color = MaterialTheme.colorScheme.onSecondaryContainer, filled = true) } } })
            },
            Variant("Bare icons, no container") { _ -> RowsDemo(28.dp, 4.dp, 2.dp, leading = { Symbol(accents[it % 3].second, color = MaterialTheme.colorScheme.onSurfaceVariant) }) },
        )),
        Topic("rows.disc", cat, "The coloured disc of a section entry", listOf(
            Variant("Fixed Settings hues", listOf(Tune("Disc size", 32f, 56f, 40f))) { v ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Accent.entries.forEach { a -> Surface(shape = CircleShape, color = Color(a.disc), modifier = Modifier.size(v["Disc size"].dp)) {
                        Box(contentAlignment = Alignment.Center) { Symbol(Glyph.SETTINGS, color = Color(a.ink), filled = true) } } }
                }
            },
            Variant("Wallpaper tones") { _ ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    listOf(MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer,
                        MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer,
                        MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer,
                        MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer).forEach { (bg, fg) ->
                        Surface(shape = CircleShape, color = bg, modifier = Modifier.size(40.dp)) { Box(contentAlignment = Alignment.Center) { Symbol(Glyph.SETTINGS, color = fg, filled = true) } } }
                }
            },
            Variant("Cookie shapes") { _ ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    listOf(androidx.compose.material3.MaterialShapes.Cookie9Sided, androidx.compose.material3.MaterialShapes.Clover4Leaf,
                        androidx.compose.material3.MaterialShapes.Sunny, androidx.compose.material3.MaterialShapes.Pill).forEach { s ->
                        Surface(shape = s.toShape(), color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(44.dp)) {
                            Box(contentAlignment = Alignment.Center) { Symbol(Glyph.SETTINGS, color = MaterialTheme.colorScheme.onPrimaryContainer, filled = true) } } }
                }
            },
        )),
        Topic("rows.summary", cat, "What does a row say under its title?", listOf(
            Variant("One line, grey") { _ -> RowsDemo(28.dp, 4.dp, 2.dp) },
            Variant("Value on the right, grey") { _ ->
                RowsDemo(28.dp, 4.dp, 2.dp, titles = listOf("Screen timeout" to "", "Language" to "", "Dark theme" to ""),
                    trailing = { Text(listOf("30 s", "English", "Auto")[it], color = MaterialTheme.colorScheme.onSurfaceVariant) }) },
            Variant("Value as a tonal pill") { _ ->
                RowsDemo(28.dp, 4.dp, 2.dp, titles = listOf("Screen timeout" to "", "Language" to "", "Dark theme" to ""),
                    trailing = { Surface(shape = CircleShape, color = Surfaces.control) { Text(listOf("30 s", "English", "Auto")[it], Modifier.padding(horizontal = 12.dp, vertical = 6.dp), style = MaterialTheme.typography.labelLarge) } }) },
        )),
        Topic("rows.disclosure", cat, "How do details open and close?", listOf(
            Variant("One reversible motion") { _ ->
                var open by remember { mutableStateOf(false) }
                val disclosure = ua.olex.family.rememberDisclosure(open)
                Column(verticalArrangement = Arrangement.spacedBy(ua.olex.family.UiTokens.rowGap)) {
                    FamilyRow(RowPlace(true, !open), "Details", null,
                        trailing = { disclosure.Chevron() }) { open = !open }
                    disclosure.Content {
                        FamilyRow(RowPlace(false, true), "Display size", "Default")
                    }
                }
            },
        )),
        Topic("rows.press", cat, "What happens to a row under the finger?", listOf(
            Variant("Rounds toward a pill (family)") { _ ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    FamilyRow(RowPlace(true, false), "Press and hold me", "My corners round while pressed", onClick = {})
                    FamilyRow(RowPlace(false, true), "And me", "Same spring", onClick = {})
                }
            },
            Variant("Ripple only") { _ ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    listOf("Press and hold me" to "Ripple, nothing else", "And me" to "").forEachIndexed { i, (t, s) ->
                        Surface(onClick = {}, shape = RoundedCornerShape(if (i == 0) 28.dp else 4.dp, if (i == 0) 28.dp else 4.dp, if (i == 1) 28.dp else 4.dp, if (i == 1) 28.dp else 4.dp),
                            color = Surfaces.card, modifier = Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp)) { Text(t); if (s.isNotEmpty()) Text(s, color = MaterialTheme.colorScheme.onSurfaceVariant) } } }
                }
            },
            Variant("Shrinks a little") { _ ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    listOf("Press and hold me", "And me").forEach { t ->
                        var down by remember { mutableStateOf(false) }
                        val scale by androidx.compose.animation.core.animateFloatAsState(if (down) 0.97f else 1f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "s")
                        Surface(shape = RoundedCornerShape(20.dp), color = Surfaces.card, modifier = Modifier.fillMaxWidth()
                            .androidxScale(scale).pointerDown { down = it }) { Text(t, Modifier.padding(20.dp)) }
                    }
                }
            },
        )),
        Topic("switch.style", cat, "Which switch?", listOf(
            Variant("Pixel: check on, cross off") { _ -> Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) { PixelSwitch(true); PixelSwitch(false) } },
            Variant("Material default") { _ -> Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) { Switch(true, null); Switch(false, null) } }, // family-allow: MOT-5 Comparison specimen preserves the selected Material control and shape.
            Variant("Check on, empty off") { _ ->
                Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    Switch(true, null, thumbContent = { Symbol(Glyph.CHECK, size = 16.dp, color = MaterialTheme.colorScheme.primary) }); Switch(false, null) } // family-allow: MOT-5 Comparison specimen preserves the selected Material control and shape.
            },
            Variant("Live: tap me") { _ ->
                var on by remember { mutableStateOf(true) }
                SwitchRow(RowPlace.Alone, "Smooth pause and play", "Fade in and out", on) { on = it }
            },
        )),
        Topic("switch.align", cat, "Where does the switch sit in a tall row?", listOf(
            Variant("Always the vertical centre") { _ ->
                Surface(shape = RoundedCornerShape(28.dp), color = Surfaces.card) { Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text("Feel the music"); Text("The phone taps with the beat and the bass, in time with what you hear. Pauses in Battery Saver", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    PixelSwitch(true) } } },
            Variant("Top aligned") { _ ->
                Surface(shape = RoundedCornerShape(28.dp), color = Surfaces.card) { Row(Modifier.padding(16.dp), verticalAlignment = Alignment.Top) {
                    Column(Modifier.weight(1f)) { Text("Feel the music"); Text("The phone taps with the beat and the bass, in time with what you hear. Pauses in Battery Saver", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    PixelSwitch(true) } } },
        )),
        Topic("main.switch", cat, "The page's main on/off", listOf(
            Variant("Main switch bar (Android)") { _ -> var on by remember { mutableStateOf(true) }; MainSwitchBar("Use charging optimisation", on) { on = it } },
            Variant("A normal row at the top") { _ -> var on by remember { mutableStateOf(true) }; SwitchRow(RowPlace.Alone, "Use charging optimisation", null, on) { on = it } },
            Variant("Large tonal card with state words") { _ ->
                var on by remember { mutableStateOf(true) }
                Surface(onClick = { on = !on }, shape = RoundedCornerShape(32.dp), color = if (on) MaterialTheme.colorScheme.primaryContainer else Surfaces.control, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) { Text(if (on) "On" else "Off", style = MaterialTheme.typography.headlineSmall); Text("Charging optimisation", style = MaterialTheme.typography.bodyMedium) }
                        PixelSwitch(on) } }
            },
        )),
        Topic("choice.how", cat, "How does a setting with a few options let you choose?", listOf(
            Variant("Row shows value, opens a page of radio rows") { _ -> ChoiceDemoPage() },
            Variant("Radio rows right in the group") { _ ->
                var sel by remember { mutableStateOf(1) }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) { listOf("15 seconds", "30 seconds", "1 minute").forEachIndexed { i, t ->
                    Surface(onClick = { sel = i }, shape = RoundedCornerShape(if (i == 0) 28.dp else 4.dp, if (i == 0) 28.dp else 4.dp, if (i == 2) 28.dp else 4.dp, if (i == 2) 28.dp else 4.dp), color = Surfaces.card, modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) { RadioButton(sel == i, null); Text(t) } } } }
            },
            Variant("Segmented buttons (2 to 4 options)") { _ ->
                var sel by remember { mutableStateOf(1) }
                Row(horizontalArrangement = Arrangement.spacedBy(androidx.compose.material3.ButtonGroupDefaults.ConnectedSpaceBetween)) {
                    listOf("15 s", "30 s", "1 min").forEachIndexed { i, t ->
                        androidx.compose.material3.ToggleButton(checked = sel == i, onCheckedChange = { sel = i }, modifier = Modifier.weight(1f), shapes = when (i) {
                            0 -> androidx.compose.material3.ButtonGroupDefaults.connectedLeadingButtonShapes()
                            2 -> androidx.compose.material3.ButtonGroupDefaults.connectedTrailingButtonShapes()
                            else -> androidx.compose.material3.ButtonGroupDefaults.connectedMiddleButtonShapes() }) { Text(t) } }
                }
            },
            Variant("Dropdown menu") { _ ->
                var open by remember { mutableStateOf(false) }; var sel by remember { mutableStateOf("30 seconds") }
                Box { Surface(onClick = { open = true }, shape = RoundedCornerShape(28.dp), color = Surfaces.card, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text("Screen timeout"); Text(sel, color = MaterialTheme.colorScheme.onSurfaceVariant) }; Symbol(Glyph.EXPAND_MORE) } }
                    androidx.compose.material3.DropdownMenu(open, { open = false }) { listOf("15 seconds", "30 seconds", "1 minute").forEach { t -> androidx.compose.material3.DropdownMenuItem({ Text(t) }, { sel = t; open = false }) } } }
            },
        )),
        Topic("section.title", cat, "Section titles over groups", listOf(
            Variant("Primary, small title") { _ -> Column { GroupTitle("Playback"); RowsDemo(28.dp, 4.dp, 2.dp, titles = listOf("Smooth pause and play" to "")) } },
            Variant("Grey, label") { _ -> Column { Text("Playback", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 8.dp)); RowsDemo(28.dp, 4.dp, 2.dp, titles = listOf("Smooth pause and play" to "")) } },
            Variant("Large emphasized") { _ -> Column { Text("Playback", style = MaterialTheme.typography.titleLargeEmphasized, modifier = Modifier.padding(start = 4.dp, top = 12.dp, bottom = 8.dp)); RowsDemo(28.dp, 4.dp, 2.dp, titles = listOf("Smooth pause and play" to "")) } },
            Variant("CAPS small") { _ -> Column { Text("PLAYBACK", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = androidx.compose.ui.unit.TextUnit(1.2f, androidx.compose.ui.unit.TextUnitType.Sp)), color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 8.dp)); RowsDemo(28.dp, 4.dp, 2.dp, titles = listOf("Smooth pause and play" to "")) } },
        )),
    )
}

@Composable
private fun ChoiceDemoPage() {
    var open by remember { mutableStateOf(false) }; var sel by remember { mutableStateOf(1) }
    val options = listOf("15 seconds", "30 seconds", "1 minute")
    if (!open) FamilyRow(RowPlace.Alone, "Screen timeout", options[sel], onClick = { open = true })
    else Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("(a page of its own; picking goes back)", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        options.forEachIndexed { i, t -> FamilyRow(RowPlace(i == 0, i == options.lastIndex), t, null, selected = sel == i,
            leading = { RadioButton(sel == i, null) }, onClick = { sel = i; open = false }) }
    }
}
