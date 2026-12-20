package ua.olex.pc

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import ua.olex.family.*

const val GAME_TOOLS_AGENT = "1.17.0"

internal data class GameTool(val id: String, val name: String, val kind: String) {
    val source get() = when (kind) {
        "epic" -> "Epic Games"
        "gog" -> "GOG"
        else -> "Windows shortcut"
    }
}

internal data class GameTools(val presentMon: Boolean, val items: List<GameTool>) {
    fun available(commands: Boolean, query: String) = items.filter {
        (it.kind == "command") == commands && it.name.contains(query.trim(), ignoreCase = true)
    }

    companion object {
        fun parse(text: String): GameTools {
            val o = JSONObject(text)
            val items = o.getJSONArray("items")
            return GameTools(o.getBoolean("presentMon"), List(items.length()) { i ->
                val row = items.getJSONObject(i)
                val id = row.getString("id")
                val kind = row.getString("kind")
                require(id.matches(Regex("[0-9a-f]{32}")) && kind in listOf("epic", "gog", "command"))
                GameTool(id, row.getString("name"), kind)
            })
        }
    }
}

internal data class FrameSample(val app: String, val frames: Int, val fps: Double, val ms: Double, val p99: Double, val gpu: Double?) {
    companion object {
        fun parse(text: String): FrameSample {
            val o = JSONObject(text)
            return FrameSample(o.getString("app"), o.getInt("frames"), o.getDouble("fps"), o.getDouble("ms"),
                o.getDouble("p99"), if (o.isNull("gpuMs")) null else o.getDouble("gpuMs"))
        }
    }
}

internal sealed interface GameToolAction {
    fun body(): String?
    data object Refresh : GameToolAction { override fun body(): String? = null }
    data object Frames : GameToolAction { override fun body() = Json.obj("action" to "frames") }
    data object Settings : GameToolAction { override fun body() = Json.obj("action" to "settings") }
    data class GameMode(val enabled: Boolean) : GameToolAction {
        override fun body() = Json.obj("action" to "gameMode", "enabled" to enabled)
    }
    data object Reset : GameToolAction { override fun body() = Json.obj("action" to "reset", "confirm" to true) }
    data class Run(val item: GameTool) : GameToolAction {
        override fun body() = Json.obj("action" to "run", "id" to item.id, "confirm" to true)
    }
}

internal fun gameToolsIssue(state: PcState?) = when {
    state == null -> "Connect to the PC"
    !agentAtLeast(state.version, GAME_TOOLS_AGENT) -> "Update PC Agent to $GAME_TOOLS_AGENT or later"
    !state.signedIn || state.logon.screen != null -> "Unlock the PC"
    else -> null
}

@Composable
internal fun GameToolsPage(ui: Ui, back: () -> Unit) {
    val link = ui.link as? Link.Online
    val paired = ui.paired
    val issue = gameToolsIssue(link?.state)
    if (issue != null || link == null || paired == null) {
        PageScaffold("Game tools", back) { EmptyState(Glyph.APPS, "Game tools unavailable", issue ?: "Pair the PC first") }
        return
    }
    key(paired.fingerprint, link.address) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        var tools by remember { mutableStateOf<GameTools?>(null) }
        var sample by remember { mutableStateOf<FrameSample?>(null) }
        var mode by remember { mutableStateOf<Boolean?>(null) }
        var busy by remember { mutableStateOf(false) }
        var note by remember { mutableStateOf<String?>(null) }

        fun perform(action: GameToolAction) {
            if (busy) return
            busy = true
            note = null
            if (action == GameToolAction.Frames) sample = null
            if (action == GameToolAction.Refresh || action == GameToolAction.Settings) mode = null
            scope.launch {
                try {
                    val text = withContext(Dispatchers.IO) {
                        val body = action.body()
                        val pc = Store(context).pc(paired, link.address)
                        String(pc.call(if (body == null) "GET" else "POST", "/v1/game-tools", body, readMs = 12_000))
                    }
                    when (action) {
                        GameToolAction.Refresh -> tools = GameTools.parse(text)
                        GameToolAction.Frames -> sample = FrameSample.parse(text)
                        GameToolAction.Reset -> note = "Graphics reset shortcut sent to Windows"
                        GameToolAction.Settings, is GameToolAction.GameMode -> mode = JSONObject(text).getBoolean("gameMode")
                        is GameToolAction.Run -> note = "Sent to Windows"
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (action is GameToolAction.GameMode) mode = null
                    note = (e as? AgentError)?.message ?: "No reply. Check the PC before trying again."
                } finally {
                    busy = false
                }
            }
        }
        LaunchedEffect(Unit) { perform(GameToolAction.Refresh) }
        GameToolsContent(tools, sample, mode, link.state.monitor?.gpu, busy, note, back, ::perform)
    }
}

@Composable
internal fun GameToolsContent(tools: GameTools?, sample: FrameSample?, mode: Boolean?, gpu: Gpu?,
    busy: Boolean, note: String?, back: () -> Unit, perform: (GameToolAction) -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var confirm by remember(tools, tab) { mutableStateOf<GameToolAction?>(null) }
    val refresh = { perform(GameToolAction.Refresh) }
    PageScaffold("Game tools", back, actions = {
        if (!busy) HeaderAction(Glyph.REFRESH, "Refresh", refresh)
    }) {
        if (tools == null) {
            if (note == null) HeroCard(container = Surfaces.card) {
                Text("Checking the PC", style = MaterialTheme.typography.titleMedium)
            } else EmptyState(Glyph.APPS, "Could not load tools", note, action = "Refresh", onAction = refresh)
            return@PageScaffold
        }
        ConnectedChoice(listOf("Play", "Commands", "Stats"), tab, { tab = it })
        if (note != null) HeroCard(container = Surfaces.card) { Text(note, style = MaterialTheme.typography.bodyMedium) }
        if (tab == 2) {
            FrameStats(tools.presentMon, sample, gpu, busy, perform) { confirm = GameToolAction.Reset }
            return@PageScaffold
        }
        val commands = tab == 1
        if (commands) HeroCard(container = Surfaces.card) {
            Text("Your Windows shortcuts", style = MaterialTheme.typography.titleMedium)
            Text("On the PC, put trusted .lnk shortcuts in this folder and refresh.", style = MaterialTheme.typography.bodyMedium)
            Text("%LOCALAPPDATA%\\PC Agent\\Commands", style = MaterialTheme.typography.bodyMedium)
        } else FamilyGroup(null, listOf({ place ->
            if (mode == null) FamilyRow(place, "Game Mode", "Open Windows Settings and check the switch", enabled = !busy,
                leading = { EntryIcon(Glyph.SETTINGS) }) { perform(GameToolAction.Settings) }
            else SwitchRow(place, "Game Mode", "Keep Windows Settings in front on the PC", mode, enabled = !busy) {
                perform(GameToolAction.GameMode(it))
            }
        }))
        var filter by rememberSaveable(commands) { mutableStateOf("") }
        var count by rememberSaveable(commands, filter) { mutableIntStateOf(24) }
        if (tools.available(commands, "").size > 8) {
            FamilySearchField(filter, { filter = it }, if (commands) "Search commands" else "Search games", ImeAction.Search)
        } else if (filter.isNotEmpty()) LaunchedEffect(filter) { filter = "" }
        val rows = tools.available(commands, filter)
        if (rows.isEmpty()) {
            if (filter.isNotEmpty()) EmptyState(Glyph.APPS, "No matches", "Try another name.")
            else if (commands) EmptyState(Glyph.APPS, "No shortcuts yet", "Only shortcuts in the Commands folder appear here.")
            else EmptyState(Glyph.PLAY_ARROW, "No local games", "Install a game through Epic Games or GOG.")
        } else FamilyGroup(if (commands) "Commands" else "Epic Games and GOG", rows.take(count).map { item ->
            { place: RowPlace -> FamilyRow(place, item.name, item.source, enabled = !busy, leading = {
                EntryIcon(if (commands) Glyph.APPS else Glyph.PLAY_ARROW)
            }) { confirm = GameToolAction.Run(item) } }
        })
        if (rows.size > count) FamilyButton("Show more", { count += 24 })
    }
    confirm?.let { action ->
        val run = action as? GameToolAction.Run
        val title = if (run == null) "Reset graphics driver?" else "Run " + run.item.name + "?"
        val warning = when {
            run == null -> "Windows will receive Win + Ctrl + Shift + B. The screen may flash and sound may pause."
            run.item.kind == "command" -> "Windows will run this local shortcut with its saved arguments. Only run shortcuts you trust."
            else -> "Start this game on the PC."
        }
        FamilyDialog(title, { confirm = null },
            confirmButton = { FamilyButton(if (run == null) "Reset" else "Run", { confirm = null; perform(action) },
                kind = ButtonKind.TEXT, enabled = !busy) },
            dismissButton = { FamilyButton("Cancel", { confirm = null }, kind = ButtonKind.TEXT) }) { Text(warning) }
    }
}

private fun decimalFrame(value: Double) = "%.1f".format(Locale.ROOT, value)

@Composable
private fun FrameStats(installed: Boolean, sample: FrameSample?, gpu: Gpu?, busy: Boolean,
    perform: (GameToolAction) -> Unit, reset: () -> Unit) {
    HeroCard {
        if (sample == null) {
            Text("Frame rate", style = MaterialTheme.typography.titleLarge)
            Text(if (installed) "Keep the game in front on the PC. A sample takes two seconds."
                else "Place the PresentMon 2.x console executable in Program Files\\PresentMon on the PC, then refresh.",
                style = MaterialTheme.typography.bodyMedium)
        } else {
            Text(decimalFrame(sample.fps) + " FPS", style = MaterialTheme.typography.headlineLarge)
            Text(sample.app + " \u00b7 " + sample.frames + " frame intervals", style = MaterialTheme.typography.bodyMedium)
            Text(decimalFrame(sample.ms) + " ms average \u00b7 " + decimalFrame(sample.p99) + " ms P99",
                style = MaterialTheme.typography.bodyLarge)
            sample.gpu?.let { Text(decimalFrame(it) + " ms GPU time", style = MaterialTheme.typography.bodyMedium) }
        }
    }
    if (installed) FamilyButton("Sample game", { perform(GameToolAction.Frames) }, Modifier.fillMaxWidth(),
        kind = ButtonKind.PRIMARY, glyph = Glyph.SPEED, enabled = !busy, busy = busy)
    val rows = ArrayList<@Composable (RowPlace) -> Unit>()
    if (gpu != null) rows += { place ->
        FamilyRow(place, gpu.name, listOfNotNull(gpu.load.toString() + "% load", gpu.temp.takeIf { it > 0 }?.let { "$it \u00b0C" },
            if (gpu.vramTotal > 0) share(gpu.vramUsed, gpu.vramTotal) + " VRAM" else null).joinToString(" \u00b7 "))
    }
    rows += { place ->
        FamilyRow(place, "Reset graphics driver", "For a blank or frozen display", enabled = !busy, danger = true) { reset() }
    }
    FamilyGroup("Graphics", rows)
}
