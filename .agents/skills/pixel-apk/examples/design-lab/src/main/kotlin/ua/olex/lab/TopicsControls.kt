@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package ua.olex.lab

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ElevatedButton
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LargeFloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ua.olex.family.FamilyChip
import ua.olex.family.Glyph
import ua.olex.family.HeaderAction
import ua.olex.family.MotionGlyph
import ua.olex.family.Surfaces
import ua.olex.family.Symbol


@OptIn(ExperimentalLayoutApi::class)
fun controlTopics(): List<Topic> {
    return listOf(
        Topic("top.bar", "Navigation", "The top of a page", listOf(
            Variant("Family bar with 40 dp actions") { _ ->
                ua.olex.family.FamilyTopBar("Settings", onBack = {}, actions = {
                    HeaderAction(Glyph.SEARCH, "Search", {})
                }, overflow = {})
            },
            Variant("Plain back arrow, medium title") { _ ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.IconButton({}) { Symbol(Glyph.ARROW_BACK) }; Text("Settings", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    androidx.compose.material3.IconButton({}) { Symbol(Glyph.SEARCH) }; androidx.compose.material3.IconButton({}) { Symbol(Glyph.MORE_VERT) } }
            },
            Variant("Large title below the bar") { _ ->
                Column { Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { androidx.compose.material3.IconButton({}) { Symbol(Glyph.ARROW_BACK) }; Box(Modifier.weight(1f))
                    androidx.compose.material3.IconButton({}) { Symbol(Glyph.MORE_VERT) } }
                    Text("Settings", style = MaterialTheme.typography.displaySmall, modifier = Modifier.padding(start = 16.dp, top = 8.dp)) }
            },
            Variant("Centered title") { _ ->
                Box(Modifier.fillMaxWidth().height(48.dp), contentAlignment = Alignment.Center) { Text("Settings", style = MaterialTheme.typography.titleLarge)
                    Box(Modifier.align(Alignment.CenterStart)) { HeaderAction(Glyph.ARROW_BACK, "Back", {}) } }
            },
        )),
        Topic("chip.style", "Chips and groups", "Mood and filter chips", listOf(
            Variant("Pill that squares when chosen (family)") { _ ->
                var s by remember { mutableIntStateOf(0) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf("For you", "Energize", "Relax").forEachIndexed { i, t -> FamilyChip(t, s == i, { s = i }, glyph = listOf(Glyph.AUTO_AWESOME, Glyph.BOLT, Glyph.SPA)[i]) } }
            },
            Variant("With symbols that play gestures") { _ ->
                var s by remember { mutableIntStateOf(0) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf("For you", "Energize", "Relax").forEachIndexed { i, t -> FamilyChip(t, s == i, { s = i }, motion = listOf(MotionGlyph.SMART, MotionGlyph.ENERGY, MotionGlyph.RELAX)[i]) } }
            },
            Variant("Material filter chips") { _ ->
                var s by remember { mutableIntStateOf(0) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf("For you", "Energize", "Relax").forEachIndexed { i, t -> androidx.compose.material3.FilterChip(s == i, { s = i }, { Text(t) }) } }
            },
            Variant("Connected button group") { _ ->
                var s by remember { mutableIntStateOf(0) }
                Row(horizontalArrangement = Arrangement.spacedBy(androidx.compose.material3.ButtonGroupDefaults.ConnectedSpaceBetween)) {
                    listOf("Today", "Week", "Month").forEachIndexed { i, t -> androidx.compose.material3.ToggleButton(checked = s == i, onCheckedChange = { s = i }, modifier = Modifier.weight(1f), shapes = when (i) {
                        0 -> androidx.compose.material3.ButtonGroupDefaults.connectedLeadingButtonShapes(); 2 -> androidx.compose.material3.ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> androidx.compose.material3.ButtonGroupDefaults.connectedMiddleButtonShapes() }) { Text(t) } } }
            },
            Variant("Tabs with underline") { _ ->
                var s by remember { mutableIntStateOf(0) }
                androidx.compose.material3.PrimaryTabRow(selectedTabIndex = s) { listOf("Today", "Week", "Month").forEachIndexed { i, t -> androidx.compose.material3.Tab(s == i, { s = i }, text = { Text(t) }) } }
            },
        )),
        Topic("button.kinds", "Buttons", "Button shapes and weights", listOf(
            Variant("Expressive: round, squares when pressed") { _ ->
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({}, shapes = ButtonDefaults.shapes()) { Text("Play") }; FilledTonalButton({}, shapes = ButtonDefaults.shapes()) { Text("Shuffle") } // family-allow: MOT-5 Comparison specimen preserves the selected Material control and shape.
                    OutlinedButton({}, shapes = ButtonDefaults.shapes()) { Text("Queue") }; TextButton({}, shapes = ButtonDefaults.shapes()) { Text("More") } } // family-allow: MOT-5 Comparison specimen preserves the selected Material control and shape.
            },
            Variant("Classic rounded rectangles") { _ ->
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({}, shape = RoundedCornerShape(12.dp)) { Text("Play") }; FilledTonalButton({}, shape = RoundedCornerShape(12.dp)) { Text("Shuffle") } // family-allow: MOT-5 Comparison specimen preserves the selected Material control and shape.
                    OutlinedButton({}, shape = RoundedCornerShape(12.dp)) { Text("Queue") }; ElevatedButton({}, shape = RoundedCornerShape(12.dp)) { Text("More") } } // family-allow: MOT-5 Comparison specimen preserves the selected Material control and shape.
            },
            Variant("Icon + label", listOf(Tune("Height", 40f, 72f, 52f))) { v ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({}, shapes = ButtonDefaults.shapes(), modifier = Modifier.weight(1f).height(v["Height"].dp)) { Symbol(Glyph.PLAY_ARROW, size = 20.dp, filled = true); Text("  Play") } // family-allow: MOT-5 Comparison specimen preserves the selected Material control and shape.
                    FilledTonalButton({}, shapes = ButtonDefaults.shapes(), modifier = Modifier.weight(1f).height(v["Height"].dp)) { Symbol(Glyph.SHUFFLE, size = 20.dp); Text("  Shuffle") } } // family-allow: MOT-5 Comparison specimen preserves the selected Material control and shape.
            },
            Variant("Round icon buttons") { _ ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf(Glyph.FAVORITE_BORDER, Glyph.SHARE, Glyph.DOWNLOAD, Glyph.MORE_VERT).forEach {
                    FilledTonalIconButton({}, shapes = IconButtonDefaults.shapes()) { Symbol(it) } } }
            },
        )),
        Topic("fab", "Buttons", "The main floating action", listOf(
            Variant("Large FAB") { _ -> LargeFloatingActionButton({}) { Symbol(Glyph.PLAY_ARROW, size = 36.dp, filled = true) } },
            Variant("Standard FAB") { _ -> FloatingActionButton({}) { Symbol(Glyph.ADD) } },
            Variant("Extended") { _ -> ExtendedFloatingActionButton(onClick = {}) { Symbol(Glyph.ADD); Text("  New playlist") } },
            Variant("No FAB: a button in the header") { _ -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Text("Playlists", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge); FilledTonalButton({}, shapes = ButtonDefaults.shapes()) { Symbol(Glyph.ADD, size = 20.dp); Text(" New") } } }, // family-allow: MOT-5 Comparison specimen preserves the selected Material control and shape.
        )),
        Topic("field", "Fields", "Search and text fields", listOf(
            Variant("Filled pill (family)") { _ ->
                var t by remember { mutableStateOf("") }
                TextField(t, { t = it }, Modifier.fillMaxWidth(), placeholder = { Text("Search your music") }, shape = CircleShape, singleLine = true, leadingIcon = { Symbol(Glyph.SEARCH) },
                    colors = TextFieldDefaults.colors(focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent, unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                        unfocusedContainerColor = Surfaces.control, focusedContainerColor = Surfaces.control))
            },
            Variant("Outlined") { _ -> var t by remember { mutableStateOf("") }; OutlinedTextField(t, { t = it }, Modifier.fillMaxWidth(), placeholder = { Text("Search your music") }, leadingIcon = { Symbol(Glyph.SEARCH) }, shape = RoundedCornerShape(16.dp)) },
            Variant("Search bar with mic") { _ ->
                Surface(shape = CircleShape, color = Surfaces.control, modifier = Modifier.fillMaxWidth().height(56.dp)) { Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Symbol(Glyph.SEARCH); Text("Search your music", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant); Symbol(Glyph.MIC) } }
            },
        )),
        Topic("progress.kind", "Progress", "Progress and loading", listOf(
            Variant("Wavy line + loading shape") { _ ->
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) { androidx.compose.material3.LinearWavyProgressIndicator(progress = { 0.6f }, modifier = Modifier.fillMaxWidth()); androidx.compose.material3.LoadingIndicator() }
            },
            Variant("Flat line + circular") { _ ->
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) { androidx.compose.material3.LinearProgressIndicator(progress = { 0.6f }, modifier = Modifier.fillMaxWidth()); androidx.compose.material3.CircularProgressIndicator() }
            },
            Variant("Wavy circular") { _ -> androidx.compose.material3.CircularWavyProgressIndicator(progress = { 0.7f }) },
            Variant("On-device brief") { _ ->
                var options by remember { mutableStateOf(false) }
                ua.olex.family.FamilyBrief("Daily brief", "Two classes today. Your next break starts at 14:20.",
                    "demo", pending = false, visible = true, source = "Sample timetable", modelPicked = false,
                    onNano = { options = !options }) {
                    Text(if (options) "Demo only. On-device AI is off." else "Next class at 15:00.")
                }
            },
            Variant("Skeleton rows (static)") { _ ->
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { repeat(3) { Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(48.dp).let { m -> m }.background12(Surfaces.control)); Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { Box(Modifier.width(160.dp).height(14.dp).background12(Surfaces.control)); Box(Modifier.width(100.dp).height(12.dp).background12(Surfaces.control)) } } } }
            },
        )),
    )
}

private fun Modifier.background12(color: androidx.compose.ui.graphics.Color): Modifier =
    this.then(Modifier.androidxClipBg(color))
