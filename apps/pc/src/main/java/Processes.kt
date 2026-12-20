package ua.olex.pc

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import org.json.JSONArray
import org.json.JSONObject
import ua.olex.family.*

const val PROCESSES_AGENT = "1.17.0"
private val priorities = linkedMapOf("low" to "Low", "belowNormal" to "Below normal",
    "normal" to "Normal", "aboveNormal" to "Above normal")

data class AppProcess(val id: String, val name: String, val cpu: Double, val memory: Long?, val priority: String?,
    val windows: Int, val hung: Boolean) {
    val pid get() = id.substringBefore(':')
    val usage get() = listOfNotNull("PID $pid", "$cpu% CPU", memory?.let { "$it MB" },
        "Not responding".takeIf { hung }).joinToString(" \u00b7 ")
}

data class Processes(val items: List<AppProcess>, val message: String?) {
    fun shown(filter: String, order: Int): List<AppProcess> {
        val matches = items.filter { it.name.contains(filter.trim(), true) || it.pid == filter.trim() }
        return when (order) {
            1 -> matches.sortedByDescending { it.memory ?: -1L }
            2 -> matches.filter { it.windows > 0 }.sortedByDescending { it.hung }
            else -> matches.sortedByDescending { it.cpu }
        }
    }

    fun others(keep: AppProcess) = items.filter { it.windows > 0 && !it.name.equals(keep.name, true) }

    companion object {
        fun parse(text: String): Processes {
            val root = JSONObject(text)
            val rows = root.getJSONArray("items")
            return Processes(List(rows.length()) { i ->
                val r = rows.getJSONObject(i)
                AppProcess(r.getString("id"), r.getString("name"), r.getDouble("cpu"),
                    if (r.isNull("memory")) null else r.getLong("memory"),
                    if (r.isNull("priority")) null else r.getString("priority"), r.getInt("windows"), r.getBoolean("hung"))
            }, if (root.isNull("message")) null else root.getString("message"))
        }
    }
}

sealed interface ProcessAction {
    fun json(): String
    data class Priority(val id: String, val level: String) : ProcessAction {
        override fun json() = Json.obj("action" to "priority", "id" to id, "level" to level)
    }
    data class Close(val id: String, val hung: Boolean) : ProcessAction {
        override fun json() = Json.obj("action" to if (hung) "endHung" else "close", "id" to id)
    }
    data class Others(val keep: String, val targets: List<String>) : ProcessAction {
        override fun json() = JSONObject().put("action", "closeOthers").put("id", keep)
            .put("targets", JSONArray(targets)).toString()
    }
}

internal fun Agent.processes(action: ProcessAction?): Processes {
    val path = "/v1/processes"
    val bytes = if (action == null) call("GET", path) else call("POST", path, action.json())
    return Processes.parse(String(bytes))
}

@Composable
internal fun ProcessEntry(place: RowPlace, title: String, open: (String) -> Unit) {
    FamilyRow(place, title, "CPU, memory and app priority", leading = { EntryIcon(Glyph.SPEED) }) { open("processes") }
}

@Composable
internal fun ProcessesPage(ui: Ui, actions: Actions, back: () -> Unit, selected: String?,
    pick: (String) -> Unit, cleanup: Boolean = false, review: () -> Unit = {}) {
    val state = (ui.link as? Link.Online)?.state
    val reason = when {
        state == null -> "The PC is not answering"
        !state.signedIn || state.logon.screen != null -> "Unlock the PC"
        !agentAtLeast(state.version, PROCESSES_AGENT) -> "Update PC Agent to $PROCESSES_AGENT or later"
        else -> null
    }
    val refresh = { actions.processes(null) }
    LaunchedEffect(reason) { if (reason == null && selected == null) refresh() }
    val title = when { cleanup -> "Close other apps"; selected != null -> "Process"; else -> "Processes" }
    PageScaffold(title, back, actions = {
        if (reason == null && !cleanup && ui.processes != Fetch.Loading) HeaderAction(Glyph.REFRESH, "Refresh", refresh)
    }) {
        if (reason != null) {
            EmptyState(Glyph.APPS, reason, "Only apps running under your Windows account are shown.")
            return@PageScaffold
        }
        when (val fetch = ui.processes) {
            Fetch.Loading, Fetch.Off -> HeroCard(container = Surfaces.card) {
                Text("Sampling CPU and memory", style = MaterialTheme.typography.titleMedium)
            }
            is Fetch.Failed -> EmptyState(Glyph.APPS, "Could not check processes", fetch.message,
                action = "Refresh", onAction = refresh)
            is Fetch.Ready -> {
                val data = fetch.value
                val app = data.items.firstOrNull { it.id == selected }
                when {
                    selected == null -> ProcessList(data, pick)
                    app == null -> EmptyState(Glyph.APPS, "Process no longer listed", "Go back to see the other apps.")
                    cleanup -> ReviewProcesses(app, data.others(app), actions, back)
                    else -> ProcessDetails(app, data.others(app).size, actions, review)
                }
            }
        }
    }
}

@Composable
private fun ProcessList(data: Processes, pick: (String) -> Unit) {
    var filter by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableIntStateOf(0) }
    var count by rememberSaveable(filter, sort) { mutableIntStateOf(24) }
    FamilySearchField(filter, { filter = it }, "Search by name or PID", ImeAction.Search)
    ConnectedChoice(listOf("CPU", "Memory", "Apps"), sort, { sort = it })
    val rows = data.shown(filter, sort)
    if (rows.isEmpty()) EmptyState(Glyph.APPS, "No matches", "Only processes in your unlocked session are shown.")
    else FamilyGroup("Your processes (" + rows.size + ")", rows.take(count).map { p ->
        { place: RowPlace -> FamilyRow(place, p.name, p.usage, leading = {
            EntryIcon(if (p.hung) Glyph.WARNING else Glyph.APPS)
        }) { pick(p.id) } }
    })
    if (rows.size > count) FamilyButton("Show more", { count += 24 })
}

@Composable
private fun ProcessDetails(p: AppProcess, others: Int, actions: Actions, review: () -> Unit) {
    var ask by rememberSaveable(p.id) { mutableStateOf<Boolean?>(null) }
    HeroCard {
        Text(p.name, style = MaterialTheme.typography.titleLarge)
        Text(p.usage, style = MaterialTheme.typography.bodyMedium)
    }
    GroupTitle("Priority")
    ConnectedChoice(priorities.values.toList(), priorities.keys.indexOf(p.priority), {
        actions.processes(ProcessAction.Priority(p.id, priorities.keys.elementAt(it)))
    })
    if (p.windows > 0) {
        val rows = ArrayList<@Composable (RowPlace) -> Unit>()
        if (others > 0) rows += { place -> FamilyRow(place, "Close other apps", "Review what to close and keep " + p.name,
            leading = { EntryIcon(Glyph.APPS) }) { review() } }
        rows += { place -> FamilyRow(place, "Close app", "Ask the app to close its windows") { ask = false } }
        if (p.hung) rows += { place -> FamilyRow(place, "End unresponsive process", "Unsaved work will be lost", danger = true) { ask = true } }
        FamilyGroup(null, rows)
    }
    ask?.let { force ->
        val verb = if (force) "End" else "Close"
        FamilyDialog("$verb " + p.name + "?", { ask = null },
            confirmButton = { FamilyButton(verb, { ask = null; actions.processes(ProcessAction.Close(p.id, force)) }, kind = ButtonKind.TEXT) },
            dismissButton = { FamilyButton("Cancel", { ask = null }, kind = ButtonKind.TEXT) }) {
            Text(if (force) "Windows will end this process without saving if it is still unresponsive."
                else "Check the PC for prompts to save your work.")
        }
    }
}

@Composable
private fun ReviewProcesses(keep: AppProcess, others: List<AppProcess>, actions: Actions, back: () -> Unit) {
    var excluded by rememberSaveable(keep.id) { mutableStateOf<List<String>>(emptyList()) }
    val targets = others.filterNot { it.id in excluded }
    HeroCard {
        Text("Keep " + keep.name, style = MaterialTheme.typography.titleLarge)
        Text("Only the selected apps will be asked to close. Check the PC for save prompts.",
            style = MaterialTheme.typography.bodyMedium)
    }
    FamilyGroup("Apps to close", others.map { p ->
        { place: RowPlace -> SwitchRow(place, p.name, "PID " + p.pid, p.id !in excluded) { on ->
            excluded = ArrayList(if (on) excluded - p.id else excluded + p.id)
        } }
    })
    if (targets.size > 256) Text("Select up to 256 processes.", style = MaterialTheme.typography.bodyMedium)
    FamilyButton("Close selected (" + targets.size + ")", {
        actions.processes(ProcessAction.Others(keep.id, targets.map { it.id }))
        back()
    }, Modifier.fillMaxWidth(), kind = ButtonKind.PRIMARY, enabled = targets.size in 1..256)
}
