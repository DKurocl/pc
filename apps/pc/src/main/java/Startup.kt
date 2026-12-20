package ua.olex.pc

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.ImeAction
import org.json.JSONObject
import ua.olex.family.*

const val STARTUP_AGENT = "1.17.0"

enum class WindowsList(val route: String, val title: String, val summary: String, val glyph: Glyph, val hint: String) {
    STARTUP("startup", "Startup apps", "What opens at sign-in", Glyph.APPS,
        "Your Run entries and Startup folder. Changes apply at the next sign-in."),
    SERVICES("services", "Services", "Running and stopped services", Glyph.SETTINGS,
        "Only services you can control without administrator rights have actions."),
    TASKS("tasks", "Scheduled tasks", "Run a saved task", Glyph.SCHEDULE,
        "Only your visible tasks that use this session without elevation appear here."),
}

data class WindowsItem(val id: String, val name: String, val detail: String, val state: String, val action: String?) {
    val verb: String? get() = when (action) {
        "enable" -> "Enable"
        "disable" -> "Disable"
        "start" -> "Start"
        "stop" -> "Stop"
        "run" -> "Run"
        else -> null
    }

    fun confirmed(): String {
        check(verb != null)
        return Json.obj("id" to id, "action" to action, "confirmed" to true)
    }

    fun matches(text: String) = text.trim().split(' ').all { word ->
        name.contains(word, true) || detail.contains(word, true) || state.contains(word, true)
    }
}

internal fun windowsItems(text: String): List<WindowsItem> {
    val data = JSONObject(text).getJSONArray("items")
    return List(data.length()) { i ->
        val item = data.getJSONObject(i)
        WindowsItem(item.getString("id"), item.getString("name"), item.getString("detail"),
            item.getString("state"), if (item.isNull("action")) null else item.getString("action"))
    }
}

internal fun windowsIssue(state: PcState?) = when {
    state == null -> "Connect to the PC"
    !agentAtLeast(state.version, STARTUP_AGENT) -> "Update PC Agent to $STARTUP_AGENT or later"
    !state.signedIn -> "Sign in on the PC"
    else -> null
}

internal fun Agent.windowsList(list: WindowsList, change: WindowsItem?): List<WindowsItem> {
    val path = "/v1/${list.route}"
    if (change != null) call("POST", path, change.confirmed(), readMs = 12000)
    return windowsItems(String(call("GET", path, readMs = 12000)))
}

@Composable
internal fun WindowsListGroup(state: PcState, open: (String) -> Unit) {
    FamilyGroup("Windows", WindowsList.entries.map { list ->
        @Composable { p: RowPlace ->
            FamilyRow(p, list.title, windowsIssue(state) ?: list.summary, leading = { EntryIcon(list.glyph) }) { open(list.route) }
        }
    })
}

@Composable
internal fun WindowsListPage(list: WindowsList, ui: Ui, actions: Actions, back: () -> Unit) {
    val link = ui.link as? Link.Online
    val issue = windowsIssue(link?.state)
    val result = ui.windowsLists[list] ?: Fetch.Off
    val busy = result == Fetch.Loading
    var query by rememberSaveable(list) { mutableStateOf("") }
    var count by rememberSaveable(list, query) { mutableIntStateOf(30) }
    var asking by remember(list, link?.address, issue, result) { mutableStateOf<WindowsItem?>(null) }
    val refresh = { actions.windowsList(list, null) }
    LaunchedEffect(list, link?.address, issue) { if (issue == null) refresh() }
    PageScaffold(list.title, back) {
        if (issue != null) {
            EmptyState(list.glyph, "Unavailable", issue)
            return@PageScaffold
        }
        FamilySearchField(query, { query = it }, "Search ${list.title.lowercase()}", ImeAction.Search)
        when (result) {
            Fetch.Loading, Fetch.Off -> HeroCard(container = Surfaces.card) {
                Text("Checking Windows", style = MaterialTheme.typography.titleMedium)
            }
            is Fetch.Failed -> EmptyState(list.glyph, "Could not update the list", result.message,
                action = "Refresh", onAction = refresh)
            is Fetch.Ready -> {
                val found = result.value.filter { it.matches(query) }
                Text(list.hint, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (found.isEmpty()) {
                    EmptyState(list.glyph, if (query.isBlank()) "No entries" else "No matches",
                        if (query.isBlank()) "Windows has no entries for this account." else "Try a different name or status.")
                } else {
                    FamilyGroup(if (found.size == 1) "1 entry" else "${found.size} entries", found.take(count).map { item ->
                        @Composable { place: RowPlace ->
                            val verb = item.verb
                            val summary = listOfNotNull(item.state, item.detail, verb?.let { "Tap to ${it.lowercase()}" }).joinToString(" · ")
                            if (verb == null) FamilyRow(place, item.name, summary)
                            else FamilyRow(place, item.name, summary) { asking = item }
                        }
                    })
                    if (found.size > count) FamilyButton("Show more", { count += 30 })
                }
                FamilyButton("Refresh", refresh, glyph = Glyph.REFRESH, enabled = !busy)
            }
        }
    }
    asking?.let { item ->
        val verb = item.verb ?: return@let
        FamilyDialog("$verb ${item.name}?", { asking = null },
            confirmButton = { FamilyButton(verb, { asking = null; actions.windowsList(list, item) }, kind = ButtonKind.TEXT) },
            dismissButton = { FamilyButton("Cancel", { asking = null }, kind = ButtonKind.TEXT) }) {
            Text(when (item.action) {
                "enable" -> "This app will open at the next Windows sign-in."
                "disable" -> "This app will no longer open at sign-in. A running copy stays open."
                "start" -> "Windows will start the ${item.detail} service now."
                "stop" -> "Stopping ${item.detail} may interrupt apps that use it."
                else -> "Task Scheduler will run this saved task now with its existing settings."
            })
        }
    }
}
