package ua.olex.pc

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.json.JSONObject
import ua.olex.family.*

const val STUDIO_AGENT = "1.17.0"

enum class StudioApp(val key: String, val title: String, val summary: String, val glyph: Glyph, val help: String) {
    DISCORD("discord", "Discord voice", "Microphone, headphones and call", Glyph.MIC,
        "Show Discord on the unlocked PC. Only available voice controls appear."),
    OBS("obs", "OBS Studio", "Recording, stream and scenes", Glyph.MOVIE,
        "Show the Controls and Scenes docks in OBS. Confirm any prompts on the PC."),
    QBT("qbt", "qBittorrent", "Downloads and seeding", Glyph.DOWNLOAD,
        "The latest 100 transfers from qBittorrent 5. Its local Web UI must already allow access on 127.0.0.1:8080."),
}

enum class StudioAction(val app: StudioApp, val wire: String, val label: String, val warning: String) {
    MUTE(StudioApp.DISCORD, "mute", "Mute", "Discord will mute your microphone."),
    UNMUTE(StudioApp.DISCORD, "unmute", "Unmute", "People in the call may hear your microphone."),
    DEAFEN(StudioApp.DISCORD, "deafen", "Deafen", "Discord will silence the call and mute your microphone."),
    UNDEAFEN(StudioApp.DISCORD, "undeafen", "Undeafen", "Call audio will resume and your microphone may turn on."),
    LEAVE(StudioApp.DISCORD, "leave", "Leave call", "Discord will disconnect from the current call."),
    RECORD(StudioApp.OBS, "record", "Start recording", "OBS will record the current scene and its audio to the PC."),
    END_RECORD(StudioApp.OBS, "endRecord", "Stop recording", "OBS will finish the current recording."),
    STREAM(StudioApp.OBS, "goLive", "Start streaming", "Your scene and audio may go live to the audience configured in OBS."),
    END_STREAM(StudioApp.OBS, "endLive", "Stop streaming", "OBS will end the current broadcast."),
    SCENE(StudioApp.OBS, "scene", "Select scene", "The scene may go live immediately. Studio Mode changes the preview."),
    START(StudioApp.QBT, "start", "Start transfer", "qBittorrent may download files and share data with peers."),
    STOP(StudioApp.QBT, "stop", "Stop transfer", "qBittorrent will stop this transfer and keep its files."),
}

data class StudioItem(val id: String, val name: String, val detail: String, val scene: Boolean, val action: StudioAction?) {
    fun confirmed(): String = Json.obj("id" to id, "action" to checkNotNull(action).wire, "confirmed" to true)
}

internal fun studioItems(app: StudioApp, text: String): List<StudioItem> {
    val list = JSONObject(text).getJSONArray("items")
    return List(list.length()) { i ->
        val row = list.getJSONObject(i)
        val id = row.getString("id")
        val scene = app == StudioApp.OBS && row.optBoolean("scene")
        val action = StudioAction.entries.singleOrNull {
            it.app == app && it.wire == row.optString("action") && (it == StudioAction.SCENE) == scene && id.matches(Regex("[0-9a-f]{16}"))
        }
        val detail = buildList {
            if (app == StudioApp.QBT) {
                add(row.getString("detail"))
                val down = row.optLong("down")
                val up = row.optLong("up")
                if (down > 0) add("${bytes(down)}/s down")
                if (up > 0) add("${bytes(up)}/s up")
            }
            if (action != null) add(action.label)
            else if (scene && row.isNull("action")) add("Selected")
        }.joinToString(" · ")
        StudioItem(id, row.getString("name"), detail.ifEmpty { "Unavailable" }, scene, action)
    }
}

internal fun studioIssue(state: PcState?) = when {
    state == null -> "Connect to the PC"
    !agentAtLeast(state.version, STUDIO_AGENT) -> "Update PC Agent to $STUDIO_AGENT or later"
    !state.signedIn -> "Sign in on the PC"
    else -> null
}

@Composable
internal fun StudioGroup(state: PcState, open: (String) -> Unit) {
    FamilyGroup("Streaming and transfers", StudioApp.entries.map { app ->
        @Composable { place: RowPlace ->
            FamilyRow(place, app.title, studioIssue(state) ?: app.summary, leading = { EntryIcon(app.glyph) }) { open("studio-${app.key}") }
        }
    })
}

@Composable
internal fun StudioPage(app: StudioApp, ui: Ui, actions: Actions, back: () -> Unit) {
    val link = ui.link as? Link.Online
    val issue = studioIssue(link?.state)
    val result = ui.studio[app] ?: Fetch.Off
    val refresh = { actions.studio(app, null) }
    var confirm by remember(app, link?.address, issue, result) { mutableStateOf<StudioItem?>(null) }
    LaunchedEffect(app, link?.address, issue) { if (issue == null) refresh() }
    PageScaffold(app.title, back) {
        if (issue != null) {
            EmptyState(app.glyph, "Unavailable", issue)
            return@PageScaffold
        }
        Text(app.help, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        when (result) {
            Fetch.Loading, Fetch.Off -> HeroCard(container = Surfaces.card) {
                Text("Checking the PC", style = MaterialTheme.typography.titleMedium)
            }
            is Fetch.Failed -> EmptyState(app.glyph, "Could not read ${app.title}", result.message,
                action = "Refresh", onAction = refresh)
            is Fetch.Ready -> {
                FamilyButton("Refresh", refresh, glyph = Glyph.REFRESH)
                if (result.value.isEmpty()) {
                    EmptyState(app.glyph, if (app == StudioApp.QBT) "No transfers" else "No controls", "Refresh after the app changes.")
                }
                for ((scene, rows) in result.value.groupBy { it.scene }) {
                    val title = when {
                        scene -> "Scenes"
                        app == StudioApp.QBT -> "Transfers"
                        else -> "Controls"
                    }
                    FamilyGroup(title, rows.map { item ->
                        @Composable { place: RowPlace ->
                            if (item.action == null) FamilyRow(place, item.name, item.detail)
                            else FamilyRow(place, item.name, item.detail) { confirm = item }
                        }
                    })
                }
            }
        }
    }
    confirm?.let { item ->
        val action = item.action ?: return@let
        FamilyDialog("${action.label}?", { confirm = null },
            confirmButton = { FamilyButton(action.label, { confirm = null; actions.studio(app, item) }, kind = ButtonKind.TEXT) },
            dismissButton = { FamilyButton("Cancel", { confirm = null }, kind = ButtonKind.TEXT) }) {
            Text("${item.name}\n\n${action.warning}")
        }
    }
}
