@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package ua.olex.lab

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.toShape
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ua.olex.family.Glyph
import ua.olex.family.MotionGlyph
import ua.olex.family.MotionSymbol
import ua.olex.family.Surfaces
import ua.olex.family.Symbol

private val covers = listOf(0xFF6750A4 to 0xFFF2B8B5, 0xFF00639B to 0xFF9ECAFF, 0xFF386A20 to 0xFFB8F397, 0xFF8B5000 to 0xFFFFDCBE, 0xFF984061 to 0xFFFFD9E2, 0xFF006A6A to 0xFF6FF7F6)

/** A generated cover, so layouts can be judged with realistic colour and no network. */
@Composable
fun Cover(seed: Int, size: Dp?, corner: Dp, modifier: Modifier = Modifier) {
    val (a, b) = covers[seed % covers.size]
    Box(modifier.let { if (size != null) it.size(size) else it }.clip(RoundedCornerShape(corner)).background(Brush.linearGradient(listOf(Color(a), Color(b)))), contentAlignment = Alignment.Center) {
        Symbol(Glyph.MUSIC_NOTE, size = ((size ?: 96.dp) / 2.5f), color = Color.White.copy(alpha = 0.7f), filled = true)
    }
}

private val songs = listOf("Afterimage" to "Noon Echo", "Silver Fold" to "Figure Eight", "Acid Print" to "Soft Circuit", "Night Drive" to "Blue Hour")

fun contentTopics(): List<Topic> = listOf(
    Topic("cover.corner", "Cards and lists", "How round are covers?", listOf(
        Variant("Soft", listOf(Tune("Radius", 0f, 40f, 16f))) { v -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { repeat(3) { Cover(it, 96.dp, v["Radius"].dp) } } },
        Variant("Squircle large", listOf(Tune("Radius", 0f, 40f, 28f))) { v -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { repeat(3) { Cover(it, 96.dp, v["Radius"].dp) } } },
        Variant("Circle (artists)") { _ -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { repeat(3) { Cover(it, 96.dp, 48.dp) } } },
    )),
    Topic("song.row", "Cards and lists", "A song row", listOf(
        Variant("Cover, two lines, more", listOf(Tune("Cover", 40f, 64f, 52f))) { v ->
            Column { songs.take(3).forEachIndexed { i, (t, a) -> Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Cover(i, v["Cover"].dp, 12.dp); Column(Modifier.weight(1f)) { Text(t, style = MaterialTheme.typography.titleSmall); Text(a, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                Symbol(Glyph.MORE_VERT, color = MaterialTheme.colorScheme.onSurfaceVariant) } } }
        },
        Variant("On a tonal block") { _ ->
            Surface(shape = RoundedCornerShape(24.dp), color = Surfaces.card) { Column(Modifier.padding(8.dp)) { songs.take(3).forEachIndexed { i, (t, a) ->
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Cover(i, 48.dp, 12.dp); Column(Modifier.weight(1f)) { Text(t, style = MaterialTheme.typography.titleSmall); Text(a, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } } } } }
        },
        Variant("Numbered, duration, quality") { _ ->
            Column { songs.take(3).forEachIndexed { i, (t, a) -> Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("${i + 1}", Modifier.width(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Column(Modifier.weight(1f)) { Text(t, style = MaterialTheme.typography.titleSmall); Text("$a  -  FLAC 24/96", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                Text("3:2$i", color = MaterialTheme.colorScheme.onSurfaceVariant) } } }
        },
        Variant("Playing row highlighted") { _ ->
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) { songs.take(3).forEachIndexed { i, (t, a) ->
                Surface(shape = RoundedCornerShape(16.dp), color = if (i == 1) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent) {
                    Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Cover(i, 48.dp, 12.dp); Column(Modifier.weight(1f)) { Text(t, style = MaterialTheme.typography.titleSmall, color = if (i == 1) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface); Text(a, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        if (i == 1) Symbol(Glyph.GRAPHIC_EQ, color = MaterialTheme.colorScheme.primary) } } } }
        },
    )),
    Topic("shelf", "Cards and lists", "A horizontal shelf of albums", listOf(
        Variant("148 dp cards, 12 dp apart", listOf(Tune("Card", 100f, 200f, 148f), Tune("Gap", 4f, 24f, 12f))) { v ->
            LazyRow(horizontalArrangement = Arrangement.spacedBy(v["Gap"].dp)) { items(songs.size) { i -> Column(Modifier.width(v["Card"].dp)) {
                Cover(i, v["Card"].dp, 16.dp); Text(songs[i].first, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(songs[i].second, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } } }
        },
        Variant("Wide cards with the title inside") { _ ->
            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) { items(songs.size) { i -> Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.width(264.dp).height(116.dp)) {
                Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) { Cover(i, 92.dp, 16.dp)
                    Column { Text(songs[i].first, style = MaterialTheme.typography.titleMedium); Text("Personal radio", style = MaterialTheme.typography.bodySmall) } } } } }
        },
        Variant("Quick picks: pages of three rows") { _ ->
            Column { songs.take(3).forEachIndexed { i, (t, a) -> Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Cover(i, 52.dp, 12.dp); Column { Text(t, style = MaterialTheme.typography.titleSmall); Text(a, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } } } }
        },
    )),
    Topic("section.header", "Cards and lists", "A section header with its action", listOf(
        Variant("Title + chevron (tap = see all)") { _ -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Text("Quick picks", Modifier.weight(1f), style = MaterialTheme.typography.titleLargeEmphasized); Symbol(Glyph.CHEVRON_RIGHT) } },
        Variant("Title + text button") { _ -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Text("Quick picks", Modifier.weight(1f), style = MaterialTheme.typography.titleLargeEmphasized); androidx.compose.material3.TextButton({}) { Text("See all") } } }, // family-allow: MOT-5 Comparison specimen preserves the selected Material control and shape.
        Variant("Small caps over a rule") { _ -> Column { Text("QUICK PICKS", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary); androidx.compose.material3.HorizontalDivider(Modifier.padding(top = 6.dp)) } },
        Variant("Large with subtitle") { _ -> Column { Text("Mixed for you", style = MaterialTheme.typography.headlineSmall); Text("Based on what you play", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) } },
    )),
    Topic("mini.player", "Player", "The mini player", listOf(
        Variant("Floating card, cover left") { _ -> MiniPlayerDemo(24.dp, true) },
        Variant("Full-width bar, flat") { _ -> MiniPlayerDemo(0.dp, false) },
        Variant("Pill") { _ -> MiniPlayerDemo(40.dp, true) },
    )),
    Topic("seek.bar", "Player", "The seek bar", listOf(
        Variant("Wavy while playing") { _ -> var p by remember { mutableFloatStateOf(0.4f) }; Column { androidx.compose.material3.Slider(p, { p = it }); androidx.compose.material3.LinearWavyProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth()) } },
        Variant("Classic slider") { _ -> var p by remember { mutableFloatStateOf(0.4f) }; Slider(p, { p = it }) },
        Variant("Thin line, thumb on touch", listOf(Tune("Thickness", 2f, 12f, 4f))) { v -> var p by remember { mutableFloatStateOf(0.4f) }
            Column { Box(Modifier.fillMaxWidth().height(v["Thickness"].dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest)) { Box(Modifier.fillMaxWidth(p).height(v["Thickness"].dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary)) }
                Slider(p, { p = it }, modifier = Modifier.height(24.dp)) } },
    )),
    Topic("transport", "Player", "Transport buttons", listOf(
        Variant("Big tonal play, others plain") { _ ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                Symbol(Glyph.SHUFFLE); Symbol(Glyph.SKIP_PREVIOUS, size = 32.dp, filled = true)
                Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(width = 96.dp, height = 64.dp)) { Box(contentAlignment = Alignment.Center) { Symbol(Glyph.PLAY_ARROW, size = 36.dp, filled = true) } }
                Symbol(Glyph.SKIP_NEXT, size = 32.dp, filled = true); Symbol(Glyph.REPEAT) }
        },
        Variant("Round play, squares when pressed") { _ ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                FilledTonalIconButton({}, shapes = IconButtonDefaults.shapes()) { Symbol(Glyph.SKIP_PREVIOUS, filled = true) }
                androidx.compose.material3.FilledIconButton({}, shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(72.dp)) { Symbol(Glyph.PLAY_ARROW, size = 36.dp, filled = true) }
                FilledTonalIconButton({}, shapes = IconButtonDefaults.shapes()) { Symbol(Glyph.SKIP_NEXT, filled = true) } }
        },
        Variant("Row of five tonal squares") { _ ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf(Glyph.SHUFFLE, Glyph.SKIP_PREVIOUS, Glyph.PLAY_ARROW, Glyph.SKIP_NEXT, Glyph.REPEAT).forEach {
                Surface(shape = RoundedCornerShape(16.dp), color = Surfaces.control, modifier = Modifier.weight(1f).height(56.dp)) { Box(contentAlignment = Alignment.Center) { Symbol(it, filled = true) } } } }
        },
    )),
    Topic("dialog", "Dialogs and sheets", "Dialogs", listOf(
        Variant("Large corner (32), tonal") { _ -> DialogDemo(32.dp) },
        Variant("Standard corner (28)") { _ -> DialogDemo(28.dp) },
        Variant("Small corner (16)") { _ -> DialogDemo(16.dp) },
    )),
    Topic("sheet", "Dialogs and sheets", "Bottom sheet", listOf(
        Variant("Drag handle, 28 corners") { _ ->
            Surface(shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) { Column(Modifier.padding(top = 12.dp, bottom = 16.dp)) {
                Box(Modifier.align(Alignment.CenterHorizontally).size(32.dp, 4.dp).clip(CircleShape).background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)))
                Text("Sleep timer", Modifier.padding(16.dp), style = MaterialTheme.typography.titleLarge)
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf("15", "30", "45", "60").forEach { Surface(shape = RoundedCornerShape(16.dp), color = Surfaces.control, modifier = Modifier.weight(1f).height(56.dp)) { Box(contentAlignment = Alignment.Center) { Text(it) } } } } } }
        },
        Variant("Full-screen page instead") { _ -> Text("(opens as a page with a back circle, like a choice)", color = MaterialTheme.colorScheme.onSurfaceVariant) },
    )),
    Topic("empty", "States", "An empty page", listOf(
        Variant("Cookie shape, icon, title, one line, action") { _ ->
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(shape = androidx.compose.material3.MaterialShapes.Cookie9Sided.toShape(), color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(96.dp)) { Box(contentAlignment = Alignment.Center) { Symbol(Glyph.FOLDER_OPEN, size = 40.dp, filled = true, color = MaterialTheme.colorScheme.onPrimaryContainer) } }
                Text("No music yet", style = MaterialTheme.typography.headlineSmallEmphasized); Text("Add a folder to start listening.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                androidx.compose.material3.Button({}, shapes = androidx.compose.material3.ButtonDefaults.shapes()) { Text("Choose folder") } } // family-allow: MOT-5 Comparison specimen preserves the selected Material control and shape.
        },
        Variant("Just text") { _ -> Text("No music yet. Add a folder to start listening.", color = MaterialTheme.colorScheme.onSurfaceVariant) },
        Variant("Loading shape while it waits") { _ -> Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) { androidx.compose.material3.LoadingIndicator(Modifier.size(80.dp)); Text("Finding your music") } },
    )),
)

@Composable
private fun DialogDemo(corner: Dp) {
    Surface(shape = RoundedCornerShape(corner), color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 3.dp) {
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Sign out of YouTube Music?", style = MaterialTheme.typography.headlineSmall)
            Text("Home and mixes go back to everyone's. Your music stays as it is.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { androidx.compose.material3.TextButton({}) { Text("Cancel") }; androidx.compose.material3.TextButton({}) { Text("Sign out") } } // family-allow: MOT-5 Comparison specimen preserves the selected Material control and shape.
        }
    }
}

@Composable
private fun MiniPlayerDemo(corner: Dp, floating: Boolean) {
    var playing by remember { mutableStateOf(true) }
    Surface(shape = RoundedCornerShape(corner), color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = if (floating) 3.dp else 0.dp, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Cover(0, 48.dp, 14.dp); Column(Modifier.weight(1f)) { Text("Midnight Transit", style = MaterialTheme.typography.titleSmall); Text("Still Lines", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            FilledTonalIconButton({ playing = !playing }, shapes = IconButtonDefaults.shapes()) { Symbol(if (playing) Glyph.PAUSE else Glyph.PLAY_ARROW, filled = true) }
            androidx.compose.material3.IconButton({}) { Symbol(Glyph.SKIP_NEXT, filled = true) } }
    }
}
