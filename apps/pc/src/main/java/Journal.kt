package ua.olex.pc

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.util.Locale
import org.json.JSONObject
import ua.olex.family.*

private fun stopReason(value: Long): String = when (value) {
    0x0aL -> "Windows accessed invalid memory at a raised interrupt level"
    0x1aL -> "Windows detected a memory management error"
    0x1eL, 0x7eL -> "A Windows system thread hit an unhandled exception"
    0x3bL -> "A system service hit an exception"
    0x50L -> "Windows tried to access invalid system memory"
    0x7bL -> "Windows lost access to the boot drive"
    0x9fL -> "A driver failed to complete a power state change"
    0xd1L -> "A driver accessed invalid memory at a raised interrupt level"
    0xefL -> "A critical Windows process stopped"
    0x101L -> "A processor did not respond in time"
    0x116L -> "The graphics driver failed to recover after a timeout"
    0x124L -> "Windows reported an uncorrectable hardware error"
    0x133L -> "A high priority operation took too long"
    0x139L -> "Windows detected damaged kernel data"
    0x154L -> "The Windows storage component hit an exception"
    else -> "Windows stopped after a critical error"
}

private fun exceptionReason(value: Long?) = when (value) {
    0xc0000005L -> "Invalid memory access"
    0xc000001dL -> "Unsupported processor instruction"
    0xc0000094L -> "Integer division by zero"
    0xc00000fdL -> "Stack overflow"
    0xc0000374L -> "Damaged heap memory"
    0xe0434352L -> "Unhandled .NET exception"
    else -> null
}

internal fun journalLine(event: JSONObject): ReportLine {
    val provider = event.getString("source")
    val source = provider.lowercase(Locale.ROOT)
    val id = event.getInt("id")
    val code = event.optLong("code").takeIf { it in 1L..0xffffffffL }
    val app = if (event.isNull("app")) "An app" else event.getString("app")
    val label = when {
        source == "application error" && id == 1000 -> "$app crashed"
        source == "application hang" && id == 1002 -> "$app stopped responding"
        source == "microsoft-windows-kernel-power" && id == 41 ->
            if (code == null) "The PC restarted without a clean shutdown" else stopReason(code)
        source == "microsoft-windows-wer-systemerrorreporting" && id == 1001 ->
            code?.let(::stopReason) ?: "Windows reported a system crash"
        source == "eventlog" && id == 6008 -> "Windows detected an unexpected shutdown"
        source == "display" && id == 4101 -> "The graphics driver stopped responding and recovered"
        source == "disk" && id == 7 -> "A disk reported a bad block"
        source == "disk" && id == 51 -> "Windows reported a disk input or output error"
        source == "disk" && id == 153 -> "Windows had to retry a disk operation"
        source == "microsoft-windows-whea-logger" && id in setOf(17, 19) -> "Windows corrected a hardware error"
        source == "microsoft-windows-whea-logger" -> "Windows reported a hardware problem"
        source == "microsoft-windows-windowsupdateclient" && id == 20 -> "Windows could not install an update"
        source == "service control manager" && id in setOf(7000, 7001, 7009) -> "A Windows service could not start"
        source == "service control manager" && id in setOf(7023, 7031, 7034) -> "A Windows service stopped with an error"
        source == "microsoft-windows-resource-exhaustion-detector" && id == 2004 -> "Windows was running low on virtual memory"
        else -> when (event.getInt("level")) {
            1 -> "A critical problem was reported"
            2 -> "An error was reported"
            else -> "A warning was reported"
        }
    }
    val details = buildList {
        if (source == "application error") exceptionReason(code)?.let { add(it) }
        if (!event.isNull("module")) add("Module · ${event.getString("module")}")
        code?.let { add("Code 0x%08X".format(Locale.ROOT, it)) }
        add("$provider · Event $id")
        add(reportTime(event.getLong("at")))
    }
    return ReportLine(label, details.joinToString("\n"))
}

internal fun journalReport(data: JSONObject): ReportView {
    fun section(key: String, title: String): ReportSection {
        val events = data.optJSONArray(key)
        val rows = when {
            events == null -> listOf(ReportLine("Log unavailable", "Windows could not return these records"))
            events.length() == 0 -> listOf(ReportLine("No matching events", "No entries in the records checked"))
            else -> List(events.length().also { require(it <= 24) }) { journalLine(events.getJSONObject(it)) }
        }
        return ReportSection(title, rows)
    }
    return ReportView("Windows event log",
        "Recent Windows records. A stop code describes the failure. Finding the exact cause can require a crash dump.",
        listOf(section("stops", "Blue screens"), section("crashes", "App crashes and hangs"),
            section("system", "System"), section("apps", "Applications")), data.getLong("at"))
}

@Composable
internal fun JournalSections(sections: List<ReportSection>) {
    var index by rememberSaveable { mutableIntStateOf(0) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("Crashes", "System", "Applications").forEachIndexed { i, label ->
            FamilyChip(label, i == index, { index = i })
        }
    }
    val chosen = if (index == 0) sections.take(2) else listOf(sections[index + 1])
    for (section in chosen) FamilyGroup(section.title, section.lines.map { item ->
        @Composable { p: RowPlace -> FamilyRow(p, item.label, item.detail) }
    })
}

internal fun updateWarningDue(state: PcState?, until: Long, now: Long): Boolean =
    state != null && agentAtLeast(state.version, REPORTS_AGENT) && state.monitor?.updateRestart == true && now >= until

@Composable
internal fun HomeUpdateWarning(state: PcState, actions: Actions, now: () -> Long) {
    if (state.monitor?.updateRestart != true || !agentAtLeast(state.version, REPORTS_AGENT)) return
    val context = LocalContext.current
    val store = remember(context) { Store(context) }
    var until by remember { mutableLongStateOf(store.updateReminder()) }
    if (updateWarningDue(state, until, now())) {
        HeroCard {
            Text("Windows Update needs a restart", style = MaterialTheme.typography.titleLarge)
            RestartChoices(actions) {
                until = now() + 3600
                store.updateReminder(until)
            }
        }
    }
}

@Composable
internal fun RestartChoices(actions: Actions, later: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    Text("Later hides the Home reminder for one hour. Windows can still restart on its own schedule.",
        style = MaterialTheme.typography.bodyMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FamilyButton("Later", later, kind = ButtonKind.TONAL)
        FamilyButton("Restart now", { confirm = true }, kind = ButtonKind.PRIMARY, glyph = Glyph.REFRESH)
    }
    if (confirm) FamilyDialog("Restart the PC now?", { confirm = false },
        confirmButton = { FamilyButton("Restart", { confirm = false; actions.power(PowerAction.RESTART) }, kind = ButtonKind.TEXT) },
        dismissButton = { FamilyButton("Cancel", { confirm = false }, kind = ButtonKind.TEXT) }) {
        Text("Open apps close without saving. Windows may take time to finish updates.")
    }
}
