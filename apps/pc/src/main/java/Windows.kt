package ua.olex.pc

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import ua.olex.family.*

const val WINDOWS_AGENT = "1.17.0"

data class WindowMonitor(val id: String, val name: String, val primary: Boolean)

data class PcWindow(
    val id: String, val title: String, val app: String, val monitor: String?,
    val focused: Boolean, val minimized: Boolean, val maximized: Boolean,
    val canSnap: Boolean, val canMinimize: Boolean, val canMaximize: Boolean,
) {
    fun controls() = buildList {
        if (!focused || minimized) add(WindowAction.FOCUS)
        if (minimized || maximized) add(WindowAction.RESTORE)
        if (canMinimize && !minimized) add(WindowAction.MINIMIZE)
        if (canMaximize && !maximized) add(WindowAction.MAXIMIZE)
    }
}

data class DesktopWindows(val windows: List<PcWindow>, val monitors: List<WindowMonitor>) {
    fun summary(w: PcWindow): String = listOfNotNull(
        w.app.ifBlank { null },
        when {
            w.minimized -> "Minimized"
            w.focused -> "In front"
            w.maximized -> "Maximized"
            else -> null
        },
        monitors.firstOrNull { it.id == w.monitor }?.name?.takeIf { monitors.size > 1 },
    ).joinToString(" · ")
}

enum class WindowAction(val wire: String, val label: String) {
    FOCUS("focus", "Bring to front"), MINIMIZE("minimize", "Minimize"), MAXIMIZE("maximize", "Maximize"),
    RESTORE("restore", "Restore"), CLOSE("close", "Close window"), MOVE("move", "Move to display"),
    LEFT("left", "Left half"), RIGHT("right", "Right half"),
    TOP_LEFT("topLeft", "Top left"), TOP_RIGHT("topRight", "Top right"),
    BOTTOM_LEFT("bottomLeft", "Bottom left"), BOTTOM_RIGHT("bottomRight", "Bottom right");

    fun body(id: String, monitor: String? = null): String {
        require((this == MOVE) == (monitor != null))
        return if (monitor != null) Json.obj("id" to id, "action" to wire, "monitor" to monitor)
        else Json.obj("id" to id, "action" to wire)
    }
}

internal fun desktopWindows(text: String): DesktopWindows {
    val data = JSONObject(text)
    val windows = data.getJSONArray("windows")
    val monitors = data.getJSONArray("monitors")
    return DesktopWindows(List(windows.length()) { i ->
        val w = windows.getJSONObject(i)
        PcWindow(w.getString("id"), w.getString("title"), w.getString("app"),
            if (w.isNull("monitor")) null else w.getString("monitor"),
            w.getBoolean("focused"), w.getBoolean("minimized"), w.getBoolean("maximized"),
            w.getBoolean("canSnap"), w.getBoolean("canMinimize"), w.getBoolean("canMaximize"))
    }, List(monitors.length()) { i ->
        val m = monitors.getJSONObject(i)
        WindowMonitor(m.getString("id"), m.getString("name"), m.getBoolean("primary"))
    })
}

internal fun windowsRequirement(state: PcState?): String? = when {
    state == null -> "The PC is not answering"
    !agentAtLeast(state.version, WINDOWS_AGENT) -> "Update PC Agent to $WINDOWS_AGENT or later"
    !state.signedIn || state.logon.screen != null -> "Sign in and unlock the PC"
    else -> null
}

/** The list and details share one subscription across the two PageHost layers. */
@Composable
internal fun WatchWindows(ui: Ui, actions: Actions, page: String?) {
    val link = ui.link as? Link.Online
    val active = (page == "windows" || page == "window") && windowsRequirement(link?.state) == null
    DisposableEffect(active, link?.address, actions) {
        if (active) actions.watchWindows(true)
        onDispose { if (active) actions.watchWindows(false) }
    }
}

@Composable
internal fun WindowsPage(ui: Ui, actions: Actions, id: String?, select: (String) -> Unit, back: () -> Unit) {
    val problem = windowsRequirement((ui.link as? Link.Online)?.state)
    PageScaffold(if (id == null) "Open windows" else "Window", back, actions = {
        if (problem == null && !ui.windowBusy) HeaderAction(Glyph.REFRESH, "Refresh windows", { actions.watchWindows(true) })
    }) {
        if (problem != null) {
            EmptyState(Glyph.APPS, "Windows unavailable", problem)
            return@PageScaffold
        }
        when (val result = ui.windows) {
            Fetch.Off, Fetch.Loading -> HeroCard(container = Surfaces.card) {
                Text("Checking open windows", style = MaterialTheme.typography.titleMedium)
            }
            is Fetch.Failed -> EmptyState(Glyph.APPS, "Could not list windows", result.message,
                action = "Try again", onAction = { actions.watchWindows(true) })
            is Fetch.Ready -> {
                val desktop = result.value
                val selected = desktop.windows.firstOrNull { it.id == id }
                when {
                    id != null && selected == null ->
                        EmptyState(Glyph.APPS, "Window unavailable", "It is no longer on this desktop.", action = "All windows", onAction = back)
                    selected != null -> WindowControls(desktop, selected, ui.windowBusy, actions)
                    desktop.windows.isEmpty() -> EmptyState(Glyph.APPS, "No windows open", "Windows appear here when you open an app.")
                    else -> FamilyGroup(null, desktop.windows.map { window ->
                        @Composable { place: RowPlace ->
                            FamilyRow(place, window.title, desktop.summary(window).ifBlank { null },
                                leading = { EntryIcon(Glyph.APPS) }) { select(window.id) }
                        }
                    })
                }
            }
        }
    }
}

@Composable
private fun WindowControls(desktop: DesktopWindows, w: PcWindow, busy: Boolean, actions: Actions) {
    var asking by remember(w.id) { mutableStateOf(false) }
    HeroCard(container = Surfaces.card) {
        Text(w.title, style = MaterialTheme.typography.titleLarge)
        val summary = desktop.summary(w)
        if (summary.isNotEmpty()) Text(summary, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    val controls = w.controls()
    if (controls.isNotEmpty()) WindowButtons(controls, busy) { actions.windowChange(w.id, it) }
    if (w.canSnap) {
        GroupTitle("Snap on this display")
        WindowButtons(listOf(WindowAction.LEFT, WindowAction.RIGHT, WindowAction.TOP_LEFT, WindowAction.TOP_RIGHT,
            WindowAction.BOTTOM_LEFT, WindowAction.BOTTOM_RIGHT), busy) { actions.windowChange(w.id, it) }
    }
    val targets = desktop.monitors.filter { it.id != w.monitor }
    if (desktop.monitors.size > 1) FamilyGroup("Move to", targets.map { display ->
        @Composable { place: RowPlace ->
            FamilyRow(place, display.name, if (display.primary) "Main display" else null, enabled = !busy) {
                actions.windowChange(w.id, WindowAction.MOVE, display.id)
            }
        }
    })
    FamilyGroup(null, listOf({ place ->
        FamilyRow(place, "Close window", "The app may ask you to save on the PC", danger = true, enabled = !busy) { asking = true }
    }))
    if (asking) FamilyDialog("Close this window?", { asking = false },
        confirmButton = { FamilyButton("Close", { asking = false; actions.windowChange(w.id, WindowAction.CLOSE) }, kind = ButtonKind.TEXT) },
        dismissButton = { FamilyButton("Cancel", { asking = false }, kind = ButtonKind.TEXT) }) {
        Text(w.title)
    }
}

@Composable
private fun WindowButtons(controls: List<WindowAction>, busy: Boolean, choose: (WindowAction) -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (action in controls) FamilyButton(action.label, { choose(action) }, enabled = !busy)
    }
}
