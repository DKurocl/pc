package ua.olex.pc

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import ua.olex.family.*

const val OPEN_AGENT = "1.17.0"

internal fun openBody(kind: LaunchKind, target: String): String = Json.obj(
    "kind" to kind.wire, "name" to if (kind == LaunchKind.PLACE) target else "Open link", "target" to target)

internal fun validWebLink(url: String): Boolean = runCatching {
    val uri = java.net.URI(url)
    url.toByteArray().size in 9..2048 && uri.scheme in listOf("http", "https") &&
        !uri.host.isNullOrBlank() && uri.rawUserInfo == null
}.getOrDefault(false)

@Composable
internal fun OpenNowPage(ui: Ui, actions: Actions, back: () -> Unit) {
    val state = (ui.link as? Link.Online)?.state
    var url by remember { mutableStateOf(TextFieldValue("")) }
    var place by remember { mutableStateOf<String?>(null) }
    PageScaffold("Open on PC", back) {
        if (state == null || !state.signedIn || !agentAtLeast(state.version, OPEN_AGENT)) {
            EmptyState(Glyph.APPS, "Open on PC", when {
                state == null -> "The PC is not answering"
                !state.signedIn -> "Sign in on the PC"
                else -> "Update PC Agent to $OPEN_AGENT or later"
            })
            return@PageScaffold
        }
        FamilyTextField(url, { url = it }, "Web or video link", singleLine = true, imeAction = ImeAction.Done, autoCorrect = false)
        val target = url.text.trim()
        FamilyButton("Open in browser", { actions.openNow(LaunchKind.LINK, target) }, glyph = Glyph.LANGUAGE,
            enabled = validWebLink(target))
        FamilyGroup("Folders", listOf("Desktop", "Documents", "Downloads", "Music", "Pictures", "Videos").map { name ->
            @Composable { row: RowPlace -> FamilyRow(row, name, null) { place = name } }
        })
        FamilyGroup("Settings", listOf({ row ->
            FamilyRow(row, "Game Mode", "Open Windows Settings on the PC") { place = "Game Mode" }
        }))
        Text("Game tools lists Epic Games, GOG and your own Windows shortcuts. To pin a Start menu shortcut, choose Program when adding a launch button.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    place?.let { name ->
        FamilyDialog(name, { place = null },
            confirmButton = { FamilyButton("Open", { actions.openNow(LaunchKind.PLACE, name); place = null }, kind = ButtonKind.TEXT) },
            dismissButton = { FamilyButton("Cancel", { place = null }, kind = ButtonKind.TEXT) }) {
            val saved = state?.launch.orEmpty()
            if (state != null && agentAtLeast(state.version, OPEN_AGENT) && saved.size < 24 &&
                saved.none { it.kind == LaunchKind.PLACE && it.target == name }) {
                FamilyButton("Add a launch button", { actions.addLaunch(LaunchKind.PLACE, name, name); place = null },
                    glyph = Glyph.ADD)
            } else Text("Open on the PC now?")
        }
    }
}
