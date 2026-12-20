package ua.olex.pc

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import ua.olex.family.*

/** A shortcut on the PC: [mods] as [Input] bits and a Windows key code. */
data class Hotkey(val label: String, val mods: Int, val vk: Int) {
    fun keys() = keyLabel(mods, vk)
    fun json(): JSONObject = JSONObject().put("label", label).put("mods", mods).put("vk", vk)
}

/** The keys a shortcut can end in, by name; letters and digits are their own characters. */
val namedKeys: List<Pair<String, Int>> = listOf("Space" to 0x20, "`" to 0xc0, "-" to 0xbd, "=" to 0xbb, "[" to 0xdb, "]" to 0xdd) +
    PcKey.editing.map { it.label to it.vk } + PcKey.arrows.map { it.label to it.vk } + PcKey.function

fun keyLabel(mods: Int, vk: Int): String {
    val key = when (vk) {
        in 0x30..0x39, in 0x41..0x5a -> vk.toChar().toString()
        0x5b -> "Win"
        else -> namedKeys.firstOrNull { it.second == vk }?.first ?: "Key %02X".format(vk)
    }
    return (modifierKeys.filter { mods and it.second != 0 }.map { it.first } + key).joinToString("+")
}

/**
 * Panels of shortcuts for the app in front (docs/IDEAS.md 12): a few apps the owner uses get theirs built in, every
 * app gets the common ones, and the owner adds their own for any app (kept on this phone, by program file name).
 */
object Hotkeys {
    private val browsers = setOf("chrome.exe", "msedge.exe", "firefox.exe", "brave.exe", "opera.exe", "vivaldi.exe")
    private fun k(label: String, mods: Int, vk: Int) = Hotkey(label, mods, vk)
    private const val C = Input.CTRL; private const val A = Input.ALT; private const val S = Input.SHIFT; private const val W = Input.WIN

    val anyApp = listOf(k("Close", A, 0x73), k("Maximise", W, 0x26), k("Minimise", W, 0x28), k("Save", C, 0x53), k("Find", C, 0x46),
        k("Select all", C, 0x41), k("Snip", W or S, 0x53), k("Clipboard history", W, 0x56), k("Explorer", W, 0x45), k("Emoji", W, 0xbe))

    /** The built-in panel for [exe] and its title, or null. */
    fun builtIn(exe: String): Pair<String, List<Hotkey>>? = when (exe) {
        in browsers -> "Browser" to listOf(k("New tab", C, 0x54), k("Close tab", C, 0x57), k("Reopen tab", C or S, 0x54),
            k("Back", A, 0x25), k("Forward", A, 0x27), k("Reload", 0, 0x74), k("Address bar", C, 0x4c), k("Next tab", C, 0x09),
            k("Previous tab", C or S, 0x09), k("Full screen", 0, 0x7a), k("Zoom in", C, 0xbb), k("Zoom out", C, 0xbd), k("Actual size", C, 0x30))
        "explorer.exe" -> "Explorer" to listOf(k("New window", C, 0x4e), k("Up a folder", A, 0x26), k("Back", A, 0x25), k("Rename", 0, 0x71),
            k("Properties", A, 0x0d), k("New folder", C or S, 0x4e), k("Address bar", A, 0x44))
        "code.exe" -> "Visual Studio Code" to listOf(k("Commands", C or S, 0x50), k("Go to file", C, 0x50), k("Terminal", C, 0xc0),
            k("Sidebar", C, 0x42), k("Find in files", C or S, 0x46), k("Comment", C, 0xbf), k("Format", A or S, 0x46))
        "vlc.exe", "mpv.exe", "mpc-hc64.exe" -> "Player" to listOf(k("Play or pause", 0, 0x20), k("Full screen", 0, 0x46),
            k("Back 10 s", 0, 0x25), k("Forward 10 s", 0, 0x27), k("Louder", 0, 0x26), k("Quieter", 0, 0x28), k("Mute", 0, 0x4d))
        "powerpnt.exe" -> "PowerPoint" to listOf(k("Start the show", 0, 0x74), k("From this slide", S, 0x74), k("End the show", 0, 0x1b),
            k("Black screen", 0, 0x42), k("Next", 0, 0x22), k("Previous", 0, 0x21))
        "winword.exe", "excel.exe" -> "Office" to listOf(k("Save", C, 0x53), k("Print", C, 0x50), k("Bold", C, 0x42), k("Undo", C, 0x5a),
            k("Redo", C, 0x59), k("Find", C, 0x46))
        "discord.exe" -> "Discord" to listOf(k("Mute", C or S, 0x4d), k("Deafen", C or S, 0x44), k("Search", C, 0x4b), k("Mark read", 0, 0x1b))
        "steam.exe", "steamwebhelper.exe" -> "Steam" to listOf(k("Big Picture", A, 0x0d), k("Overlay", S, 0x09))
        else -> null
    }

    /** The owner's own: program file name, or [ANY] for every app, to shortcuts. */
    const val ANY = "*"

    fun encode(own: Map<String, List<Hotkey>>): String = JSONObject().apply {
        for ((exe, list) in own) put(exe, JSONArray().apply { list.forEach { put(it.json()) } })
    }.toString()

    fun decode(text: String?): Map<String, List<Hotkey>> {
        if (text.isNullOrEmpty()) return emptyMap()
        return runCatching {
            val o = JSONObject(text)
            o.keys().asSequence().associateWith { exe ->
                val a = o.getJSONArray(exe)
                (0 until a.length()).map { a.getJSONObject(it) }.map { Hotkey(it.getString("label"), it.getInt("mods"), it.getInt("vk")) }
            }
        }.getOrDefault(emptyMap())
    }
}

/** Modifiers as chips, then the key: a letter or digit typed, or a named key picked. */
@Composable
internal fun KeyPicker(mods: Int, vk: Int, change: (Int, Int) -> Unit) {
    var letter by remember { mutableStateOf(TextFieldValue(if (vk in 0x30..0x39 || vk in 0x41..0x5a) vk.toChar().toString() else "")) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((label, bit) in modifierKeys) FamilyChip(label, mods and bit != 0, { change(mods xor bit, vk) })
        }
        FamilyTextField(letter, { v ->
            val c = v.text.lastOrNull()?.uppercaseChar()
            if (c != null && (c in 'A'..'Z' || c in '0'..'9')) { letter = TextFieldValue(c.toString()); change(mods, c.code) }
            else if (v.text.isEmpty()) letter = v
        }, "A letter or digit", singleLine = true, autoCorrect = false)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((label, code) in namedKeys) FamilyChip(label, code == vk, { letter = TextFieldValue(""); change(mods, code) })
        }
    }
}

/** The panel for the app in front; a button presses its shortcut on the PC. */
@Composable
internal fun HotkeysPage(ui: Ui, actions: Actions, open: (String) -> Unit, back: () -> Unit) {
    DisposableEffect(Unit) { actions.openInput(); actions.openForeground(); onDispose { actions.closeForeground(); actions.closeInput() } }
    var editing by remember { mutableStateOf(false) }
    val ready = ui.input == InputStatus.Ready
    val front = ui.foreground
    val press = { h: Hotkey -> actions.input(Input.Key(h.mods, h.vk)) }
    @Composable
    fun buttons(list: List<Hotkey>) = FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (h in list) FamilyButton(h.label, { press(h) }, kind = ButtonKind.TONAL, enabled = ready)
    }
    PageScaffold("Shortcuts", back) {
        if (ui.input != InputStatus.Ready || ui.inputRefused) InputStatusCard(ui, actions)
        HeroCard(container = Surfaces.card) {
            Text(front?.name ?: "Looking at the PC", style = MaterialTheme.typography.titleLarge)
            Text(front?.title?.ifEmpty { null } ?: "The app in front on the PC; its shortcuts show here.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
        }
        val exe = front?.exe
        exe?.let(Hotkeys::builtIn)?.let { (title, list) -> GroupTitle(title); buttons(list) }
        for (scope in listOfNotNull(exe, Hotkeys.ANY)) {
            val mine = ui.hotkeys[scope].orEmpty()
            if (mine.isEmpty()) continue
            GroupTitle(if (scope == Hotkeys.ANY) "Yours for any app" else "Yours for ${front?.name ?: scope}")
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (h in mine) FamilyButton(if (editing) "Remove ${h.label}" else h.label, {
                    if (editing) actions.saveHotkeys(scope, mine - h) else press(h)
                }, kind = if (editing) ButtonKind.OUTLINED else ButtonKind.TONAL, glyph = if (editing) Glyph.DELETE else null, enabled = editing || ready)
            }
        }
        GroupTitle("Any app")
        buttons(Hotkeys.anyApp)
        FamilyGroup(null, listOfNotNull(
            { place: RowPlace -> FamilyRow(place, "Add a shortcut", "For this app or any app", leading = { EntryIcon(Glyph.ADD) }) { open("hotkey-add") } },
            if (ui.hotkeys.values.any { it.isNotEmpty() }) { place: RowPlace ->
                SwitchRow(place, "Remove shortcuts", "Tap one of yours to remove it", editing) { editing = it } } else null,
        ))
    }
}

@Composable
internal fun HotkeyAddPage(ui: Ui, actions: Actions, back: () -> Unit) {
    val front = ui.foreground
    var name by remember { mutableStateOf(TextFieldValue("")) }
    var mods by rememberSaveable { mutableIntStateOf(Input.CTRL) }
    var vk by rememberSaveable { mutableIntStateOf(0) }
    var anyApp by rememberSaveable { mutableStateOf(front == null) }
    PageScaffold("Add a shortcut", back) {
        FamilyTextField(name, { name = it }, "Name, as the button says it", singleLine = true)
        GroupTitle("Keys")
        KeyPicker(mods, vk) { m, k -> mods = m; vk = k }
        Text(if (vk == 0) "Pick the key." else keyLabel(mods, vk), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleMedium)
        GroupTitle("For")
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (front != null) FamilyChip(front.name, !anyApp, { anyApp = false })
            FamilyChip("Any app", anyApp, { anyApp = true })
        }
        FamilyButton("Save", {
            val scope = if (anyApp || front == null) Hotkeys.ANY else front.exe
            val label = name.text.trim().ifEmpty { keyLabel(mods, vk) }
            actions.saveHotkeys(scope, ui.hotkeys[scope].orEmpty() + Hotkey(label, mods, vk))
            back()
        }, Modifier.padding(horizontal = 16.dp), kind = ButtonKind.PRIMARY, glyph = Glyph.CHECK, enabled = vk != 0)
    }
}

/** The most steps one recording keeps. */
const val MAX_RECORDED = 60

/**
 * A macro being recorded (docs/IDEAS.md 95): what the phone sends from Keyboard and Shortcuts, as a scene's steps.
 * Typing runs into one Type step, and Backspace takes back its last character.
 */
fun recordInto(steps: List<Step>, input: Input): List<Step> {
    val last = steps.lastOrNull()
    return when {
        input is Input.Text && last is Step.Type -> steps.dropLast(1) + Step.Type(last.text + input.text)
        input is Input.Key && input.mods == 0 && input.vk == PcKey.BACKSPACE.vk && last is Step.Type ->
            steps.dropLast(1) + listOfNotNull(Step.Type(last.text.dropLast(1)).takeIf { it.text.isNotEmpty() })
        steps.size >= MAX_RECORDED -> steps
        input is Input.Text -> steps + Step.Type(input.text)
        input is Input.Key -> steps + Step.Keys(input.mods, input.vk)
        else -> steps
    }
}

/** Big buttons for scenes and the owner's shortcuts (docs/IDEAS.md 94), two to a row, like a Stream Deck. */
@Composable
internal fun DeckPage(ui: Ui, actions: Actions, open: (String) -> Unit, back: () -> Unit) {
    DisposableEffect(Unit) { actions.openInput(); actions.openForeground(); onDispose { actions.closeForeground(); actions.closeInput() } }
    data class Tile(val title: String, val summary: String, val glyph: Glyph, val accent: Accent, val go: () -> Unit)
    val ready = ui.input == InputStatus.Ready
    val tiles = ui.scenes.map { s -> Tile(s.name, s.summary(), Glyph.PLAY_ARROW, Accent.APPS) { actions.runScene(s) } } +
        listOfNotNull(ui.foreground?.exe, Hotkeys.ANY).flatMap { ui.hotkeys[it].orEmpty() }.map { h ->
            Tile(h.label, h.keys(), Glyph.KEYBOARD, Accent.DISPLAY) { if (ready) actions.input(Input.Key(h.mods, h.vk)) }
        }
    PageScaffold("Deck", back) {
        if (tiles.isEmpty()) EmptyState(Glyph.ADS_CLICK, "Nothing on the deck yet", "Your scenes and your own shortcuts show here as big buttons.")
        for (row in tiles.chunked(2)) androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (t in row) DestinationTile(t.title, t.summary, t.glyph, t.accent, t.go, Modifier.weight(1f))
            if (row.size == 1) androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
        }
        FamilyGroup(null, listOf(
            { place -> FamilyRow(place, "Add a scene", "Steps that run with one tap", leading = { EntryIcon(Glyph.ADD) }) { open("scenes") } },
            { place -> FamilyRow(place, "Shortcuts", "Add your own for the app in front or any app", leading = { EntryIcon(Glyph.KEYBOARD) }) { open("hotkeys") } },
        ))
    }
}

/** Records what the keyboard pages send into a new scene. */
@Composable
internal fun RecordGroup(ui: Ui, actions: Actions) {
    var naming by remember { mutableStateOf(false) }
    val steps = ui.recording
    FamilyGroup("Macro", listOfNotNull(
        { place -> SwitchRow(place, "Record a macro", steps?.let { if (it.isEmpty()) "Recording: press keys or type" else "${it.size} steps: " + it.takeLast(3).joinToString(", ") { s -> s.label() } }
            ?: "What you press here and on Shortcuts becomes a scene", steps != null) { on -> if (on) actions.record() else actions.stopRecording(null) } },
        if (!steps.isNullOrEmpty()) { place: RowPlace -> FamilyRow(place, "Save as a scene", "Stop and keep these steps", leading = { EntryIcon(Glyph.CHECK) }) { naming = true } } else null,
    ))
    if (naming) {
        var name by remember { mutableStateOf(TextFieldValue("")) }
        FamilyDialog("Save the macro", { naming = false },
            confirmButton = { FamilyButton("Save", { naming = false; actions.stopRecording(name.text.trim().ifEmpty { "Macro" }) }, kind = ButtonKind.TEXT) },
            dismissButton = { FamilyButton("Cancel", { naming = false }, kind = ButtonKind.TEXT) }) {
            FamilyTextField(name, { name = it }, "Name", singleLine = true)
        }
    }
}
