package ua.olex.pc

import android.os.Handler
import android.os.Looper
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import org.json.JSONObject
import ua.olex.family.*

const val STORAGE_AGENT = "1.17.0"

internal fun backupPlan(source: String, drive: String, minute: Int) =
    Json.obj("action" to "save", "confirmed" to true, "source" to source, "drive" to drive, "minute" to minute)

internal fun cleanRequest(action: String, id: String) =
    Json.obj("action" to action, "id" to id, "confirmed" to true)

private data class ConfirmStorage(val title: String, val detail: String, val request: String)

@Composable
internal fun StoragePage(ui: Ui, actions: Actions, backup: Boolean, back: () -> Unit) {
    val link = ui.link as? Link.Online
    val state = link?.state
    val issue = when {
        state == null -> "Connect to the PC"
        !agentAtLeast(state.version, STORAGE_AGENT) -> "Update PC Agent to $STORAGE_AGENT or later"
        !state.signedIn || state.logon.screen != null -> "Unlock the PC first"
        else -> null
    }
    val data = (ui.storage as? Fetch.Ready)?.value
    val current = data?.takeIf { it.has("sources") == backup }
    var ask by remember(link?.address, backup) { mutableStateOf<ConfirmStorage?>(null) }
    val refresh = { actions.storage(backup) }
    LaunchedEffect(link?.address, issue, backup) { if (issue == null) refresh() }
    DisposableEffect(current, issue) {
        val handler = Handler(Looper.getMainLooper())
        if (current?.optBoolean("busy") == true && issue == null) handler.postDelayed({ refresh() }, 1500)
        onDispose { handler.removeCallbacksAndMessages(null) }
    }
    PageScaffold(if (backup) "Daily backup" else "Storage cleanup", back, actions = {
        if (issue == null && ui.storage != Fetch.Loading) HeaderAction(Glyph.REFRESH, "Refresh", refresh)
    }) {
        when {
            issue != null -> EmptyState(Glyph.STORAGE, "Storage unavailable", issue)
            ui.storage is Fetch.Failed -> EmptyState(Glyph.STORAGE, "Could not check storage", ui.storage.message,
                action = "Try again", onAction = refresh)
            current == null -> Text("Checking storage")
            current.optBoolean("busy") -> HeroCard { Text(if (backup) "Copying files" else "Working on the PC") }
            else -> {
                if (!current.isNull("message")) HeroCard { Text(current.getString("message")) }
                if (backup) BackupChoices(current) { ask = it }
                else CleanupChoices(current, { actions.storage(false, Json.obj("action" to "scan")) }) { ask = it }
            }
        }
    }
    ask?.takeIf { issue == null && current != null }?.let { c ->
        FamilyDialog(c.title, { ask = null },
            confirmButton = { FamilyButton("Confirm", { ask = null; actions.storage(backup, c.request) }, kind = ButtonKind.TEXT) },
            dismissButton = { FamilyButton("Cancel", { ask = null }, kind = ButtonKind.TEXT) }) { Text(c.detail) }
    }
}

@Composable
private fun CleanupChoices(data: JSONObject, scan: () -> Unit, ask: (ConfirmStorage) -> Unit) {
    for ((key, label) in listOf("temp" to "Temporary files", "bin" to "Recycle Bin")) {
        val value = data.optJSONObject(key)
        val count = value?.optLong("count") ?: 0L
        val size = bytes(value?.optLong("bytes") ?: 0L)
        val bin = key == "bin"
        FamilyGroup(label, listOf({ row ->
            FamilyRow(row, if (value == null) "Unavailable" else "$count items · $size",
                if (bin) "Empty permanently on all drives" else "Recycle .tmp files at least a week old",
                enabled = count > 0, danger = bin && count > 0) {
                val detail = if (bin) "Permanently delete all $count items ($size) from the PC's Recycle Bin on every drive?"
                    else "Move $count old temporary files ($size) to the PC's Recycle Bin?"
                ask(ConfirmStorage(label, detail, cleanRequest(if (bin) "empty" else "temp", checkNotNull(value).getString("id"))))
            }
        }))
    }
    FamilyButton("Scan large folders", scan, glyph = Glyph.STORAGE)
    Text("Checks folders inside Desktop, Documents, Downloads, Music, Pictures and Videos.")
    val folders = data.getJSONArray("folders")
    if (folders.length() > 0) FamilyGroup("Largest folders", List(folders.length()) { i ->
        val f = folders.getJSONObject(i)
        val name = f.getString("name")
        val size = bytes(f.getLong("bytes"));
        @Composable { row: RowPlace ->
            FamilyRow(row, name, "$size · Move to Recycle Bin") {
                ask(ConfirmStorage("Recycle folder?", "Move $name and all its contents ($size) to the PC's Recycle Bin?",
                    cleanRequest("trash", f.getString("id"))))
            }
        }
    }) else if (data.optBoolean("scanned")) Text("No eligible folders found")
}

@Composable
private fun BackupChoices(data: JSONObject, ask: (ConfirmStorage) -> Unit) {
    val plan = data.optJSONObject("plan")
    val sources = data.getJSONArray("sources")
    val drives = data.getJSONArray("drives")
    var source by remember(data) { mutableStateOf(plan?.getString("source") ?: sources.optString(0)) }
    var drive by remember(data) { mutableStateOf(plan?.getString("drive") ?: drives.optJSONObject(0)?.getString("id").orEmpty()) }
    var minute by remember(data) { mutableIntStateOf(plan?.getInt("minute") ?: 1260) }
    var picker by remember { mutableStateOf(false) }
    val time = "%02d:%02d".format(minute / 60, minute % 60)
    Text("One full copy each day while signed in. Copies accumulate in PC backups on the other drive.")
    if (plan != null) {
        FamilyGroup("Saved schedule", listOf(
            { row -> FamilyRow(row, "Back up now", plan.getString("source")) {
                ask(ConfirmStorage("Run backup?", "Use the saved schedule's folder and drive.", Json.obj("action" to "run", "confirmed" to true)))
            } },
            { row -> FamilyRow(row, "Stop schedule", "Keep existing backups") {
                ask(ConfirmStorage("Stop daily copies?", "Your existing backups stay on the drive.", Json.obj("action" to "stop", "confirmed" to true)))
            } }
        ))
    }
    if (sources.length() == 0 || drives.length() == 0) {
        Text("Connect another local drive and check your profile folders, then refresh.")
        return
    }
    FamilyGroup("Folder", List(sources.length()) { i ->
        val name = sources.getString(i);
        @Composable { row: RowPlace -> FamilyRow(row, name, if (source == name) "Selected" else null) { source = name } }
    })
    FamilyGroup("Destination", List(drives.length()) { i ->
        val item = drives.getJSONObject(i)
        val id = item.getString("id");
        @Composable { row: RowPlace -> FamilyRow(row, item.getString("name"), if (drive == id) "Selected" else null) { drive = id } }
    })
    FamilyButton("PC time · $time", { picker = true })
    if (picker) FamilyTimePickerDialog(minute / 60, minute % 60, true, { picker = false }) { h, m ->
        minute = h * 60 + m
        picker = false
    }
    val target = (0 until drives.length()).map { drives.getJSONObject(it) }.firstOrNull { it.getString("id") == drive }
    FamilyButton("Save schedule", {
        val dest = target?.getString("name")
        ask(ConfirmStorage("Save daily backup?", "Copy $source to $dest every day at $time PC time. This replaces any existing schedule.",
            backupPlan(source, drive, minute)))
    }, enabled = target != null && (0 until sources.length()).any { sources.getString(it) == source })
}
