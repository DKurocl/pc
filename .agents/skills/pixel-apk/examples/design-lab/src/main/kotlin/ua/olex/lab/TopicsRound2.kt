@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package ua.olex.lab

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ua.olex.family.Accent
import ua.olex.family.AccentDisc
import ua.olex.family.ButtonKind
import ua.olex.family.EntryIcon
import ua.olex.family.FamilyButton
import ua.olex.family.FamilyFab
import ua.olex.family.FamilyNavBar
import ua.olex.family.FamilyRow
import ua.olex.family.FamilyTopBar
import ua.olex.family.Glyph
import ua.olex.family.GroupTitle
import ua.olex.family.HeaderAction
import ua.olex.family.NavItem
import ua.olex.family.PixelSwitch
import ua.olex.family.RollingNumber
import ua.olex.family.RowPlace
import ua.olex.family.StatGrid
import ua.olex.family.Surfaces
import ua.olex.family.cardPress
import ua.olex.family.fabScroll
import ua.olex.family.rememberFabState

private val three = listOf(NavItem("Home", "home"), NavItem("Playlists", "queue_music"), NavItem("Search", "search"))
private val five = listOf(NavItem("Home", "home"), NavItem("Apps", "apps"), NavItem("Books", "menu_book"), NavItem("Files", "folder"), NavItem("Settings", "settings"))
private val alertsTabs = listOf(
    NavItem("Now", "notifications", true), NavItem("Map", "radar", true),
    NavItem("Power", "emoji_objects", true), NavItem("Classes", "school", true),
    NavItem("History", "bar_chart", true),
)

@Composable
private fun NavDemo(items: List<NavItem>, floating: Boolean) {
    var s by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxWidth()) { Text("Tap tabs, also very fast. Nothing should jump, pills never slide.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp))
        FamilyNavBar(items, s, { s = it }, floating = floating) }
}

@Composable
private fun FabDemo() {
    val fab = rememberFabState()
    Surface(shape = RoundedCornerShape(24.dp), color = Surfaces.page, modifier = Modifier.fillMaxWidth().height(300.dp)) {
        Column {
            LazyColumn(Modifier.weight(1f).fabScroll(fab), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(30) { i -> Surface(shape = RoundedCornerShape(16.dp), color = Surfaces.card) { Text("Playlist ${i + 1}", Modifier.fillMaxWidth().padding(16.dp)) } } }
        }
        androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.BottomEnd) { Column { } }
    }
    androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.CenterEnd) { FamilyFab("New playlist", Glyph.ADD, fab, {}) }
}

@Composable
private fun CardPressDemo(damping: Float, stiffness: Float) {
    var down by remember { mutableStateOf(false) }
    val scale by androidx.compose.animation.core.animateFloatAsState(if (down) 0.96f else 1f,
        if (down) androidx.compose.animation.core.spring(0.9f, 1400f) else androidx.compose.animation.core.spring(damping, stiffness), label = "press") // family-allow: MOT-1 Design Lab compares alternate motion specifications interactively.
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { repeat(2) { i -> Cover(i, 140.dp, 16.dp, Modifier.androidxScale(scale).pointerDown { down = it }) } }
}

@OptIn(ExperimentalLayoutApi::class)
fun round2Topics(): List<Topic> {
    val cat = "Round 2: the new parts"
    return listOf(
        Topic("r2.instruments", cat, "Instrument controls", listOf(
            Variant("Open the instrument and adjust the reading") { _ -> InstrumentControlsDemo() },
            Variant("Set a reference angle") { _ -> ReferenceMarkDemo() },
        )),
        Topic("r2.status", cat, "Status cards and their detail page", listOf(
            Variant("Open a status card, change its state and go back") { _ -> StatusPageDemo() },
        )),
        Topic("r2.button", cat, "One button for every screen, and the grid of readings", listOf(
            Variant("FamilyButton: four weights, with and without a symbol (52 dp with one)") { _ -> ButtonsDemo() },
            Variant("StatGrid: an even count, an odd count, one tile in alert") { _ -> StatGridDemo() },
        )),
        Topic("r2.nav", cat, "Bottom bar: does it behave like the updated Google Play bar?", listOf(
            Variant("Full width, 3 tabs") { _ -> NavDemo(three, false) },
            Variant("Floating, 3 tabs") { _ -> NavDemo(three, true) },
            Variant("Full width, 5 tabs") { _ -> NavDemo(five, false) },
            Variant("Floating, 5 tabs") { _ -> NavDemo(five, true) },
            Variant("Alerts: tap the selected icon again to reverse its gesture") { _ -> NavDemo(alertsTabs, false) },
        )),
        Topic("r2.top", cat, "Top bar: one component for every page", listOf(
            Variant("Root page: no back button") { _ -> FamilyTopBar("Home", null, actions = { HeaderAction(Glyph.SEARCH, "Search", {}) }, overflow = {}) },
            Variant("Sub-page: back, one action, overflow") { _ -> FamilyTopBar("Equalizer", {}, actions = { HeaderAction(Glyph.REFRESH, "Reset", {}) }, overflow = {}) },
            Variant("Long title") { _ -> FamilyTopBar("Library overview and storage", {}, actions = { HeaderAction(Glyph.SEARCH, "Search", {}) }, overflow = {}) },
        )),
        Topic("r2.fab", cat, "The main action button (scroll the list)", listOf(
            Variant("Extended; collapses on scroll down, expands on scroll up") { _ -> FabDemo() },
        )),
        Topic("r2.entries", cat, "Icons by level: discs, bare grey icon, none", listOf(
            Variant("Top level, sub-page entry, leaf settings") { _ ->
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Top level", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        FamilyRow(RowPlace(true, false), "Display", "Dark theme, font size", leading = { AccentDisc(Glyph.BRIGHTNESS_6, Accent.DISPLAY) }, onClick = {})
                        FamilyRow(RowPlace(false, false), "Battery", "72%", leading = { AccentDisc(Glyph.BATTERY_FULL, Accent.BATTERY) }, onClick = {})
                        FamilyRow(RowPlace(false, true), "Network", "Wi-Fi, SIM", leading = { AccentDisc(Glyph.WIFI, Accent.CONNECTION) }, onClick = {})
                    }
                    Text("Inside Network: entries that open a deeper page", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        FamilyRow(RowPlace(true, false), "Internet", "Home Wi-Fi", leading = { EntryIcon(Glyph.WIFI) }, onClick = {})
                        FamilyRow(RowPlace(false, true), "Hotspot and tethering", "Off", leading = { EntryIcon(Glyph.SMARTPHONE) }, onClick = {})
                    }
                    Text("Leaf settings: no icon", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        FamilyRow(RowPlace(true, false), "Wi-Fi calling", "Use Wi-Fi to make calls", trailing = { PixelSwitch(true) }, onClick = {})
                        FamilyRow(RowPlace(false, true), "Preferred network", "5G", onClick = {})
                    }
                }
            },
        )),
        Topic("r2.card", cat, "Press and release of a card: the end is softer now", listOf(
            Variant("Soft end", listOf(Tune("Damping", 0.3f, 1f, 0.66f, ""), Tune("Stiffness", 150f, 900f, 380f, ""))) { v -> CardPressDemo(v["Damping"], v["Stiffness"]) },
            Variant("Previous (the one that felt abrupt)") { _ -> CardPressDemo(0.48f, 520f) },
            Variant("No rebound") { _ -> CardPressDemo(1f, 500f) },
        )),
        Topic("r2.digits", cat, "Rolling numbers: the space between digits", listOf(
            Variant("Tight (new default)") { _ -> var n by remember { mutableIntStateOf(1280) }; Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                RollingNumber("$n", MaterialTheme.typography.displaySmall, spacing = -0.02f); ua.olex.family.FamilyButton("+37", { n += 37 }, kind = ua.olex.family.ButtonKind.TONAL) } },
            Variant("Tighter", listOf(Tune("Spacing %", -8f, 4f, -5f, "%"))) { v -> var n by remember { mutableIntStateOf(1280) }; Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                RollingNumber("$n", MaterialTheme.typography.displaySmall, spacing = v["Spacing %"] / 100f); ua.olex.family.FamilyButton("+37", { n += 37 }, kind = ua.olex.family.ButtonKind.TONAL) } },
            Variant("Old (equal-width digits)") { _ -> var n by remember { mutableIntStateOf(1280) }; Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                RollingNumber("$n", MaterialTheme.typography.displaySmall, spacing = 0f, tabular = true); ua.olex.family.FamilyButton("+37", { n += 37 }, kind = ua.olex.family.ButtonKind.TONAL) } },
        )),
        Topic("r2.shelf", cat, "How many cards of a shelf show at once?", listOf(
            Variant("2.2 cards") { _ -> ShelfDemo(2.2f) }, Variant("2.4 cards") { _ -> ShelfDemo(2.4f) }, Variant("2.7 cards") { _ -> ShelfDemo(2.7f) }, Variant("3.3 cards") { _ -> ShelfDemo(3.3f) },
        )),
        Topic("r2.progress", cat, "Progress: each in its own situation", listOf(
            Variant("All five situations") { _ ->
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text("Playback position: wavy line", style = MaterialTheme.typography.labelMedium); androidx.compose.material3.LinearWavyProgressIndicator(progress = { 0.55f }, modifier = Modifier.fillMaxWidth())
                    Text("File copy or download: flat line, round ends", style = MaterialTheme.typography.labelMedium); androidx.compose.material3.LinearProgressIndicator(progress = { 0.55f }, modifier = Modifier.fillMaxWidth())
                    Text("A page is loading: the loading shape", style = MaterialTheme.typography.labelMedium); androidx.compose.material3.LoadingIndicator()
                    Text("A button is busy: small circular", style = MaterialTheme.typography.labelMedium); androidx.compose.material3.CircularProgressIndicator(Modifier.padding(4.dp).width(28.dp).height(28.dp), strokeWidth = 3.dp)
                    Text("A list is loading: static skeleton rows", style = MaterialTheme.typography.labelMedium); Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { Cover(3, 48.dp, 12.dp); Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { androidx.compose.foundation.layout.Box(Modifier.width(160.dp).height(14.dp).androidxClipBg(Surfaces.control)); androidx.compose.foundation.layout.Box(Modifier.width(100.dp).height(12.dp).androidxClipBg(Surfaces.control)) } }
                }
            },
        )),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ButtonsDemo() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FamilyButton("Primary", {}, kind = ButtonKind.PRIMARY)
            FamilyButton("Tonal", {})
            FamilyButton("Outlined", {}, kind = ButtonKind.OUTLINED)
            FamilyButton("Text", {}, kind = ButtonKind.TEXT)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FamilyButton("Play", {}, kind = ButtonKind.PRIMARY, glyph = Glyph.PLAY_ARROW)
            FamilyButton("Shuffle", {}, glyph = Glyph.SHUFFLE)
            FamilyButton("Reset", {}, kind = ButtonKind.OUTLINED, glyph = Glyph.REFRESH)
            FamilyButton("Off", {}, enabled = false)
        }
    }
}

@Composable
private fun StatGridDemo() {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        StatGrid("Average" to "42 lx", "Peak" to "380 lx", "Samples" to "1 204", "Since" to "12:04")
        StatGrid("Voltage" to "4.21 V", "Current" to "-420 mA", "Cycles" to "212")
        StatGrid("Temperature" to "47 \u00B0C", "Health" to "Overheating", alert = "Health")
    }
}

@Composable
private fun ShelfDemo(visible: Float) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val card = ((maxWidth - 12.dp * (visible.toInt())) / visible)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) { items(6) { i -> Column(Modifier.width(card).cardPress()) {
            Cover(i, card, 16.dp); Text("Album ${i + 1}", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall); Text("Artist", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } } }
    }
}

/** Every morph icon: tap to play it, then mark it good or not. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MorphGallery(verdict: Verdict) {
    Surface(shape = RoundedCornerShape(28.dp), color = Surfaces.card) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Navigation icons that morph", style = MaterialTheme.typography.titleMedium)
            Text("Tap to switch one on and off. Each has its own morph. Mark every one: does it look right and feel right?", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ua.olex.family.MorphIcons.names.forEach { name ->
                    var on by remember { mutableStateOf(false) }
                    val mark = verdict.choice["icon.$name"]
                    Surface(shape = RoundedCornerShape(20.dp), color = Surfaces.control, modifier = Modifier.width(150.dp)) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 10.dp)) {
                            Surface(onClick = { on = !on }, shape = RoundedCornerShape(16.dp), color = if (on) MaterialTheme.colorScheme.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent) {
                                androidx.compose.foundation.layout.Box(Modifier.width(72.dp).height(48.dp), contentAlignment = Alignment.Center) {
                                    ua.olex.family.MorphSymbol(ua.olex.family.MorphIcons.of(name), on, size = 32.dp, color = if (on) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant) } }
                            Text(name, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                ua.olex.family.FamilyChip("ok", mark == "ok", { verdict.choose("icon.$name", "ok") }); ua.olex.family.FamilyChip("bad", mark == "bad", { verdict.choose("icon.$name", "bad") }) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusPageDemo() {
    var place by remember { mutableStateOf<String?>(null) }
    var severity by remember { mutableStateOf(0) }
    val labels = listOf("Good", "Partial", "Attention")
    ua.olex.family.PageHost(place, { null }, { if (it == null) 0 else 1 }, { place = null },
        Modifier.fillMaxWidth().height(300.dp)) { shown ->
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val tone = when (severity) {
                0 -> ua.olex.family.Status.good()
                1 -> ua.olex.family.Status.warn()
                else -> ua.olex.family.Status.bad()
            }
            ua.olex.family.HeroCard(container = tone.paper) {
                Text(labels[severity], color = tone.ink)
                ua.olex.family.StatTile("Readings", "12", rolling = true)
            }
            if (shown == null) FamilyRow(RowPlace.Alone, "Status details", labels[severity]) { place = "details" }
            else {
                ua.olex.family.ConnectedChoice(labels, severity, { severity = it })
                FamilyRow(RowPlace.Alone, "Back", null) { place = null }
            }
        }
    }
}

@Composable
internal fun InstrumentControlsDemo() {
    var open by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var on by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(true) }
    var level by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableFloatStateOf(2f) }
    if (!open) {
        ua.olex.family.DestinationTile("Light", "Adjust the lamp", Glyph.LIGHT_MODE, ua.olex.family.Accent.DISPLAY, { open = true })
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ua.olex.family.FamilyIconSwitch("Lamp", on, if (on) Glyph.FLASHLIGHT_ON else Glyph.FLASHLIGHT_OFF, { on = !on })
            val reading = if (on) "${level.toInt()} of 5" else "Off"
            ua.olex.family.FamilyReading(reading, if (on) "Lamp on" else "Lamp off", good = on)
            ua.olex.family.FamilySlider("Brightness", reading, level, { level = it }, range = 1f..5f, steps = 3)
            var filter by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableIntStateOf(0) }
            ua.olex.family.ConnectedChoice(listOf("Normal", "High contrast", "Inverted"), filter, { filter = it })
            ua.olex.family.FamilyButton("Back", { open = false })
        }
    }
}
