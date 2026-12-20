package ua.olex.pc

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import org.json.JSONObject
import ua.olex.family.*

enum class LocalInputTool(val id: String, val title: String, val detail: String, val warning: String) {
    CLEAN("cleanInput", "Cleaning pause", "Keyboard and mouse · 9 seconds",
        "Press F8 in the PC window to start. Windows can refuse this request. Ctrl+Alt+Del releases input immediately."),
    DEMO("pointerDemo", "Pointer demo", "One short movement and back",
        "Press F8 in the PC window to start. Move the mouse or press Esc to cancel."),
    ;

    fun request() = Json.obj("action" to id, "confirmed" to true)
}

@Composable
internal fun LocalInputTools(state: PcState, ui: Ui, actions: Actions) {
    if (!agentAtLeast(state.version, DESK_AGENT) || !state.signedIn || state.logon.screen != null) return
    var confirm by remember((ui.link as? Link.Online)?.address) { mutableStateOf<LocalInputTool?>(null) }
    FamilyGroup("Confirm on the PC", LocalInputTool.entries.map { tool ->
        @Composable { place: RowPlace ->
            FamilyRow(place, tool.title, tool.detail, enabled = ui.desk != Fetch.Loading) { confirm = tool }
        }
    })
    val last = (ui.desk as? Fetch.Ready<JSONObject>)?.value
    if (last != null && !last.isNull("inputTool")) {
        Text(last.getString("inputTool"))
        FamilyButton("Check result", { actions.desk() }, glyph = Glyph.REFRESH)
    }
    confirm?.let { tool ->
        FamilyDialog("Request ${tool.title.lowercase()}?", { confirm = null },
            confirmButton = { FamilyButton("Request", { confirm = null; actions.desk(tool.request()) }, kind = ButtonKind.TEXT) },
            dismissButton = { FamilyButton("Cancel", { confirm = null }, kind = ButtonKind.TEXT) }) {
            Text(tool.warning)
        }
    }
}
