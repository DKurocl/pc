@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ua.olex.family.Accent
import ua.olex.family.AccentDisc
import ua.olex.family.FamilyChip
import ua.olex.family.FamilyNavBar
import ua.olex.family.FamilyRow
import ua.olex.family.Glyph
import ua.olex.family.GroupTitle
import ua.olex.family.HeaderAction
import ua.olex.family.MotionGlyph
import ua.olex.family.MotionSymbol
import ua.olex.family.NavItem
import ua.olex.family.RowPlace
import ua.olex.family.Surfaces
import ua.olex.family.Symbol
import ua.olex.family.SwitchRow
import ua.olex.family.rememberHaptics

@Composable
fun TopicList(topics: List<Topic>, verdict: Verdict, header: @Composable () -> Unit = {}) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(bottom = 24.dp)) {
        header()
        topics.groupBy { it.category }.forEach { (category, list) ->
            Text(category, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 16.dp, top = 8.dp))
            list.forEach { TopicCard(it, verdict) }
        }
    }
}

/** Every animated symbol: tap one to play it again. */
@Composable
fun GlyphGallery() {
    val scope = rememberCoroutineScope()
    Surface(shape = RoundedCornerShape(28.dp), color = Surfaces.card) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Symbols with their own gesture", style = MaterialTheme.typography.titleMedium)
            Text("Tap one to play it. Each part of the icon moves by itself, and the fill spreads from the centre.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MotionGlyph.entries.forEach { g ->
                    var on by remember { mutableStateOf(false) }
                    Surface(onClick = { scope.launch { on = false; delay(60); on = true } }, shape = RoundedCornerShape(20.dp), color = Surfaces.control, modifier = Modifier.width(96.dp)) {
                        Column(Modifier.padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            MotionSymbol(g, on, size = 40.dp, color = MaterialTheme.colorScheme.primary)
                            Text(g.name.lowercase().replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
}

/** Every haptic the family has, to feel one after another. */
@Composable
fun HapticsLab() {
    val h = rememberHaptics()
    Surface(shape = RoundedCornerShape(28.dp), color = Surfaces.card) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Haptics", style = MaterialTheme.typography.titleMedium)
            Text("Which of these feel right for what they say? Tell me in the verdict note.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf<Pair<String, () -> Unit>>("Tick" to h::tick, "Toggle on" to { h.toggle(true) }, "Toggle off" to { h.toggle(false) }, "Threshold" to h::threshold, "Long press" to h::longPress,
                    "Confirm" to h::confirm, "Play" to h::play, "Pause" to h::pause, "Skip next" to { h.skip(true) }, "Skip back" to { h.skip(false) }, "Like" to { h.like(true) },
                    "Unlike" to { h.like(false) }, "Spin" to h::spin, "Scrub slow" to { h.scrub(0f) }, "Scrub fast" to { h.scrub(1f) }, "Edge" to h::edge)
                    .forEach { (name, run) -> ua.olex.family.FamilyButton(name, run, kind = ua.olex.family.ButtonKind.TONAL) }
            }
        }
    }
}

private enum class Mock { HOME, SETTINGS, PLAYER, LIST }

/** Whole screens built from the parts, to judge the layout as a whole rather than piece by piece. */
@Composable
fun ScreensPage(verdict: Verdict) {
    var mock by remember { mutableStateOf(Mock.HOME) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(bottom = 24.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Mock.entries.forEach { FamilyChip(it.name.lowercase().replaceFirstChar { c -> c.uppercase() }, mock == it, { mock = it }) } }
        Surface(shape = RoundedCornerShape(32.dp), color = Surfaces.page, border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), modifier = Modifier.fillMaxWidth().height(620.dp)) {
            when (mock) {
                Mock.HOME -> HomeMock(); Mock.SETTINGS -> SettingsMock(); Mock.PLAYER -> PlayerMock(); Mock.LIST -> ListMock()
            }
        }
        TopicCard(Topic("screen.verdict", "Whole screens", "Does this whole screen feel like one family with Music, Earbuds and VPN?", listOf(Variant("Yes") { Text("Yes") }, Variant("Almost") { Text("Almost") }, Variant("No") { Text("No") })), verdict)
    }
}

@Composable
private fun HomeMock() {
    var chip by remember { mutableIntStateOf(0) }; var tab by remember { mutableIntStateOf(0) }
    Column {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) { Text("Home", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall.copy(fontSize = androidx.compose.ui.unit.TextUnit(28f, androidx.compose.ui.unit.TextUnitType.Sp)))
            HeaderAction(Glyph.SETTINGS, "Settings", {}) }
        LazyRow(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val labels = listOf("For you" to MotionGlyph.SMART, "Energize" to MotionGlyph.ENERGY, "Relax" to MotionGlyph.RELAX, "Party" to MotionGlyph.PARTY, "Sad" to MotionGlyph.RAIN)
            items(labels.size) { i -> FamilyChip(labels[i].first, chip == i, { chip = i }, motion = labels[i].second) } }
        Column(Modifier.weight(1f).androidxVerticalScroll().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Listen again", Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleLargeEmphasized)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) { items(4) { i -> Column(Modifier.width(148.dp)) { Cover(i, 148.dp, 16.dp); Text("Album ${i + 1}", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall); Text("Artist", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } } }
            Text("Quick picks", Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleLargeEmphasized)
            repeat(3) { i -> Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) { Cover(i + 1, 52.dp, 12.dp)
                Column { Text("Song ${i + 1}", style = MaterialTheme.typography.titleSmall); Text("Artist", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } } }
        }
        FamilyNavBar(listOf(NavItem("Home", "home"), NavItem("Playlists", "queue_music"), NavItem("Search", "search")), tab, { tab = it })
    }
}

@Composable
private fun SettingsMock() {
    var a by remember { mutableStateOf(true) }; var b by remember { mutableStateOf(false) }
    Column {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) { HeaderAction(Glyph.ARROW_BACK, "Back", {}); Text("Settings", style = MaterialTheme.typography.headlineSmall.copy(fontSize = androidx.compose.ui.unit.TextUnit(28f, androidx.compose.ui.unit.TextUnitType.Sp))) }
        Column(Modifier.androidxVerticalScroll().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            FamilyRow(RowPlace(true, false), "Equalizer", "EQ per output, ReplayGain", leading = { AccentDisc(Glyph.TUNE, Accent.SOUND) }, onClick = {})
            FamilyRow(RowPlace(false, true), "Library overview", "Files, duplicates and storage", leading = { AccentDisc(Glyph.FOLDER, Accent.STORAGE) }, onClick = {})
            GroupTitle("Playback")
            SwitchRow(RowPlace(true, false), "Smooth pause and play", "Fade in and out on play and pause", a) { a = it }
            SwitchRow(RowPlace(false, false), "Battery saver", "Audio chip plays while the screen is off", b) { b = it }
            FamilyRow(RowPlace(false, true), "Sound delay", "Phone speaker: automatic", onClick = {})
            GroupTitle("Storage")
            FamilyRow(RowPlace(true, false), "Cache limit", "4 GB", onClick = {}); FamilyRow(RowPlace(false, true), "Clear cache", "Streams and covers. Your files stay", onClick = {})
        }
    }
}

@Composable
private fun PlayerMock() {
    var p by remember { mutableStateOf(0.4f) }; var playing by remember { mutableStateOf(true) }; var like by remember { mutableStateOf(false) }
    Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { HeaderAction(Glyph.EXPAND_MORE, "Close", {}); Text("PLAYING FROM\nDiscovery", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center); HeaderAction(Glyph.MORE_VERT, "More", {}) }
        Cover(0, null, 32.dp, Modifier.fillMaxWidth().height(280.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text("Subterranean", style = MaterialTheme.typography.headlineSmallEmphasized); Text("Daft Punk", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            androidx.compose.material3.IconButton({ like = !like }) { MotionSymbol(MotionGlyph.FAVOURITE, like, size = 28.dp, color = if (like) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant) } }
        androidx.compose.material3.LinearWavyProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
        androidx.compose.material3.Slider(p, { p = it })
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            Symbol(Glyph.SHUFFLE); Symbol(Glyph.SKIP_PREVIOUS, size = 32.dp, filled = true)
            androidx.compose.material3.FilledIconButton({ playing = !playing }, shapes = androidx.compose.material3.IconButtonDefaults.shapes(), modifier = Modifier.size(width = 96.dp, height = 64.dp)) { Symbol(if (playing) Glyph.PAUSE else Glyph.PLAY_ARROW, size = 36.dp, filled = true) }
            Symbol(Glyph.SKIP_NEXT, size = 32.dp, filled = true); Symbol(Glyph.REPEAT) }
    }
}

@Composable
private fun ListMock() {
    Column {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) { HeaderAction(Glyph.ARROW_BACK, "Back", {}); Text("OK Computer", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall.copy(fontSize = androidx.compose.ui.unit.TextUnit(28f, androidx.compose.ui.unit.TextUnitType.Sp))); HeaderAction(Glyph.SEARCH, "Search", {}) }
        Column(Modifier.androidxVerticalScroll().padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Cover(1, 160.dp, 28.dp); Text("OK Computer", style = MaterialTheme.typography.headlineSmall); Text("Radiohead  -  1997  -  12 songs", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Button({}, shapes = androidx.compose.material3.ButtonDefaults.shapes()) { Symbol(Glyph.PLAY_ARROW, size = 20.dp, filled = true); Text("  Play") }; FilledTonalButton({}, shapes = androidx.compose.material3.ButtonDefaults.shapes()) { Symbol(Glyph.SHUFFLE, size = 20.dp); Text("  Shuffle") }; OutlinedButton({}, shapes = androidx.compose.material3.ButtonDefaults.shapes()) { Symbol(Glyph.DOWNLOAD, size = 20.dp) } } // family-allow: MOT-5 Comparison specimen preserves the selected Material control and shape.
            Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) { listOf("Airbag", "Paranoid Android", "Subterranean Homesick Alien", "Exit Music", "Let Down").forEachIndexed { i, t ->
                FamilyRow(RowPlace(i == 0, i == 4), t, "3:${10 + i * 7}  -  FLAC 16/44.1", trailing = { Symbol(Glyph.MORE_VERT, color = MaterialTheme.colorScheme.onSurfaceVariant) }, onClick = {}) } }
        }
    }
}

@Composable
fun VerdictPage(topics: List<Topic>, verdict: Verdict, settings: LabSettings) {
    val context = LocalContext.current
    val answered = topics.count { it.id in verdict.choice }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(bottom = 24.dp)) {
        Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.primaryContainer) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("$answered of ${topics.size} answered", style = MaterialTheme.typography.headlineSmall)
                Text("Send me the verdict as text: every choice, the numbers you tuned and your notes. Unanswered topics are listed too, so I know what you did not mind.", style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ua.olex.family.FamilyButton("Send", { shareVerdict(context, verdict.report(topics, settings), false) }, kind = ua.olex.family.ButtonKind.PRIMARY)
                    ua.olex.family.FamilyButton("Copy", { shareVerdict(context, verdict.report(topics, settings), true) }, kind = ua.olex.family.ButtonKind.TONAL)
                    ua.olex.family.FamilyButton("Reset", { verdict.clear() }, kind = ua.olex.family.ButtonKind.OUTLINED)
                }
            }
        }
        topics.groupBy { it.category }.forEach { (category, list) ->
            GroupTitle(category)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) { list.forEachIndexed { i, t ->
                FamilyRow(RowPlace(i == 0, i == list.lastIndex), t.question, verdict.choice[t.id] ?: "Not answered") } }
        }
    }
}
