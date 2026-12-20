package ua.olex.pc

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.json.JSONObject
import ua.olex.family.*

const val REPAIRS_AGENT = "1.17.0"

enum class RepairKind(val wire: String, val title: String, val help: String, val warning: String) {
    EXPLORER("explorer", "Restart Explorer", "Refresh the desktop and taskbar",
        "Save work and let file copies finish first. Open folder windows may close."),
    AUDIO("audio", "Restart Windows Audio", "Reset the audio service",
        "Sound and microphone sessions will stop. Some apps may need to reopen."),
    DNS("dns", "Clear DNS cache", "Refresh saved network addresses",
        "Windows will look up addresses again. DNS server settings stay the same."),
    RESTORE("restore", "Create restore point", "Requires System Protection",
        "Ask Windows to save system settings. A recent point can prevent a new one. Personal files are not backed up."),
    SCAN("scan", "Check Windows drive", "Online NTFS scan",
        "Checking the system volume can slow the PC. Windows can fix some errors during the scan."),
    TRIM("trim", "Retrim Windows drive", "For supported SSDs",
        "Windows will tell the drive which blocks are unused. Recovering previously deleted data may become impossible."),
    CYCLE("cycle", "Restart adapter", "Switch off for 5 seconds",
        "The phone may disconnect. The PC will try to enable this adapter again after 5 seconds, with a second attempt after 12 seconds. Have local access in case recovery fails."),
    ENABLE("enable", "Enable adapter", "Turn networking on", "Windows will enable this adapter and may connect to a saved network."),
    UPDATES("checkUpdates", "Check for updates", "Windows and NVIDIA display drivers",
        "Windows Update will check online. Only eligible updates appear. Nothing will be installed by this check."),
    INSTALL("install", "Install update", "Install this update",
        "Windows will download and install this update. Save your work first. The screen or network may disconnect. A restart may be needed."),
}

data class RepairChoice(val kind: RepairKind, val name: String = kind.title, val detail: String = kind.help, val id: String = "") {
    fun confirmed(): String {
        val target = kind in setOf(RepairKind.INSTALL, RepairKind.CYCLE, RepairKind.ENABLE)
        check(if (target) id.matches(Regex("[0-9a-f]{16}")) else id.isEmpty())
        return if (target) Json.obj("action" to kind.wire, "id" to id, "confirmed" to true)
        else Json.obj("action" to kind.wire, "confirmed" to true)
    }
}

data class RepairReport(
    val active: String?, val result: String?, val succeeded: Boolean, val drive: String?, val checked: Boolean,
    val adapters: List<RepairChoice>?, val updates: List<RepairChoice>,
) {
    fun sections(): List<Pair<String, List<RepairChoice>>> = buildList {
        add("Windows" to listOf(RepairKind.EXPLORER, RepairKind.AUDIO, RepairKind.DNS, RepairKind.RESTORE).map { RepairChoice(it) })
        if (drive != null) add("System drive · $drive" to listOf(RepairChoice(RepairKind.SCAN), RepairChoice(RepairKind.TRIM)))
        if (!adapters.isNullOrEmpty()) add("Network adapters" to adapters)
        add("Windows Update" to listOf(RepairChoice(RepairKind.UPDATES)) + updates)
    }

    fun allows(choice: RepairChoice) = active == null && sections().any { choice in it.second }
}

internal fun parseRepairReport(text: String): RepairReport {
    val value = JSONObject(text)
    val last = value.optJSONObject("last")
    fun title(key: String) = RepairKind.entries.find { it.wire == key }?.title ?: "Windows repair"
    fun list(key: String, item: (JSONObject, String) -> RepairChoice): List<RepairChoice>? {
        val entries = value.optJSONArray(key) ?: return null
        return (0 until entries.length()).mapNotNull {
            val row = entries.getJSONObject(it)
            val id = row.optString("id")
            if (id.matches(Regex("[0-9a-f]{16}"))) item(row, id) else null
        }
    }
    val adapters = list("adapters") { row, id ->
        val kind = if (row.getBoolean("on")) RepairKind.CYCLE else RepairKind.ENABLE
        RepairChoice(kind, row.getString("name"), "${kind.title} · ${kind.help}", id)
    }
    val updates = list("updates") { row, id ->
        val source = if (row.getBoolean("driver")) "NVIDIA display driver" else "Windows Update"
        val step = if (row.getBoolean("downloaded")) "Install" else "Download and install"
        RepairChoice(RepairKind.INSTALL, row.getString("title"), "$source · $step", id)
    }.orEmpty()
    return RepairReport(if (value.isNull("active")) null else title(value.getString("active")),
        last?.let { "${title(it.getString("action"))}\n${it.getString("message")}" }, last?.optBoolean("ok") == true,
        value.optString("drive").takeIf { it.matches(Regex("[A-Z]:")) }, !value.isNull("checked"), adapters, updates)
}

internal fun repairIssue(state: PcState?) = when {
    state == null -> "Connect to the PC"
    !agentAtLeast(state.version, REPAIRS_AGENT) -> "Update PC Agent to $REPAIRS_AGENT or later"
    !state.signedIn -> "Sign in on the PC"
    state.logon.screen != null -> "Unlock the PC"
    else -> null
}

@Composable
internal fun RepairsPage(ui: Ui, actions: Actions, back: () -> Unit) {
    val link = ui.link as? Link.Online
    val issue = repairIssue(link?.state)
    val result = ui.repairs
    val busy = (result as? Fetch.Ready)?.value?.active != null
    val refresh = { actions.repairs(null) }
    var confirm by remember(link?.address, issue, result) { mutableStateOf<RepairChoice?>(null) }
    var limit by remember { mutableIntStateOf(20) }
    LaunchedEffect(link?.address, issue) { if (issue == null) refresh() }
    DisposableEffect(link?.address, issue, busy) {
        val stop = if (busy && issue == null) pollRepairs(refresh) else null
        onDispose { stop?.invoke() }
    }
    PageScaffold("Windows repairs", back) {
        if (issue != null) {
            EmptyState(Glyph.SETTINGS, "Unavailable", issue)
            return@PageScaffold
        }
        when (result) {
            Fetch.Off, Fetch.Loading -> HeroCard(container = Surfaces.card) {
                Text("Checking Windows", style = MaterialTheme.typography.titleMedium)
            }
            is Fetch.Failed -> EmptyState(Glyph.SETTINGS, "Could not check repairs", result.message, action = "Refresh", onAction = refresh)
            is Fetch.Ready -> {
                val report = result.value
                when {
                    report.active != null -> HeroCard(container = Surfaces.card) {
                        Text(report.active, style = MaterialTheme.typography.titleMedium)
                        Text("In progress on the PC. You can close this page.")
                    }
                    report.result != null -> FamilyGroup("Last repair", listOf({ place ->
                        FamilyRow(place, if (report.succeeded) "Completed" else "Check the PC", report.result, danger = !report.succeeded)
                    }))
                }
                FamilyButton("Refresh", refresh, glyph = Glyph.REFRESH)
                for ((title, rows) in report.sections()) {
                    FamilyGroup(title, rows.take(limit).map { row ->
                        @Composable { place: RowPlace ->
                            FamilyRow(place, row.name, row.detail, enabled = !busy) { confirm = row }
                        }
                    })
                    if (rows.size > limit) FamilyButton("Show more", { limit += 20 })
                }
                if (report.checked && report.updates.isEmpty()) Text("No eligible updates in the last check.")
                Text("The list excludes updates with new license terms or setup prompts. Check Windows Update on the PC for other offers.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    confirm?.let { item ->
        val target = if (item.id.isEmpty()) "" else "${item.name}\n\n"
        FamilyDialog("${item.kind.title}?", { confirm = null },
            confirmButton = { FamilyButton("Continue", { confirm = null; actions.repairs(item) }, kind = ButtonKind.TEXT) },
            dismissButton = { FamilyButton("Cancel", { confirm = null }, kind = ButtonKind.TEXT) }) {
            Text(target + item.kind.warning)
        }
    }
}
