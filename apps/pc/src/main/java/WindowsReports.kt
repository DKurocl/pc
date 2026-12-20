package ua.olex.pc

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import ua.olex.family.*

internal const val REPORTS_AGENT = "1.17.0"

internal enum class WindowsReport(val title: String, val path: String, val glyph: Glyph) {
    JOURNAL("Event log", "/v1/journal", Glyph.HISTORY),
    PRIVACY("Camera and microphone", "/v1/privacy", Glyph.MIC),
    UPDATES("Windows Update", "/v1/updates", Glyph.UPDATE);

    fun issue(state: PcState?) = when {
        state == null -> "The PC is not answering"
        !agentAtLeast(state.version, REPORTS_AGENT) -> "Update PC Agent to $REPORTS_AGENT or later"
        this == PRIVACY && (!state.signedIn || state.logon.screen != null) -> "Sign in and unlock the PC"
        else -> null
    }
}

internal data class ReportLine(val label: String, val detail: String)
internal data class ReportSection(val title: String, val lines: List<ReportLine>)
internal data class ReportView(val heading: String, val note: String, val sections: List<ReportSection>, val at: Long, val restart: Boolean = false)

internal fun reportTime(at: Long) = Instant.ofEpochSecond(at).atZone(ZoneId.systemDefault())
    .format(DateTimeFormatter.ofPattern("MMM d, yyyy · HH:mm", Locale.ENGLISH))

private fun JSONObject.optionalFlag(key: String) = if (isNull(key)) null else getBoolean(key)

private fun usage(data: JSONObject, key: String, title: String): ReportSection {
    val apps = data.optJSONArray(key)
    val lines = when {
        apps == null -> listOf(ReportLine("Unavailable", "Windows did not provide activity records"))
        apps.length() == 0 -> listOf(ReportLine("No active apps reported", "No open record at the time of the check"))
        else -> List(apps.length().also { require(it <= 50) }) { i ->
            val app = apps.getJSONObject(i)
            ReportLine(app.getString("app"), "Since ${reportTime(app.getLong("since"))}")
        }
    }
    return ReportSection(title, lines)
}

private fun updateHistory(data: JSONObject): ReportSection {
    val events = data.optJSONArray("history")
    val lines = when {
        events == null -> listOf(ReportLine("History unavailable", "Windows did not return any records"))
        events.length() == 0 -> listOf(ReportLine("No recent activity", "Windows returned an empty history"))
        else -> List(events.length().also { require(it <= 10) }) { i ->
            val event = events.getJSONObject(i)
            val operation = if (event.getBoolean("removed")) "Removal" else "Installation"
            val outcome = when (event.getInt("result")) {
                0 -> "not started"
                1 -> "in progress"
                2 -> "succeeded"
                3 -> "completed with errors"
                4 -> "failed"
                5 -> "canceled"
                else -> "unknown result"
            }
            val date = if (event.isNull("at")) "" else "\n${reportTime(event.getLong("at"))}"
            ReportLine(event.getString("title"), "$operation $outcome$date")
        }
    }
    return ReportSection("Recent activity", lines)
}

private fun catalog(data: JSONObject): ReportSection {
    val catalog = data.optJSONObject("catalog")
        ?: return ReportSection("Local catalog", listOf(ReportLine("Catalog unavailable", "Windows did not return cached update data")))
    val count = catalog.getInt("count")
    val items = catalog.getJSONArray("items")
    require(count >= 0 && items.length() == minOf(40, count))
    val lines = List(items.length()) { i ->
        val app = items.getJSONObject(i)
        val kind = if (app.getBoolean("driver")) "Driver" else "Software"
        val status = when (app.optionalFlag("downloaded")) {
            true -> "Downloaded"
            false -> "Download needed"
            null -> "Download status unknown"
        }
        ReportLine(app.getString("title"), "$kind · $status")
    }
    val title = if (count > 40) "First 40 of $count cached updates" else "Local catalog"
    return ReportSection(title, lines.ifEmpty {
        listOf(ReportLine("No pending updates listed", "Check Windows Update on the PC for newer results"))
    })
}

internal fun windowsReport(type: WindowsReport, json: String): ReportView {
    val data = JSONObject(json)
    val at = data.getLong("at")
    return when (type) {
        WindowsReport.JOURNAL -> journalReport(data)
        WindowsReport.PRIVACY -> ReportView(
            "Activity reported by Windows",
            "Only start records without a stop since boot are shown. Windows can miss apps or leave a record open after a crash.",
            listOf(usage(data, "camera", "Camera"), usage(data, "mic", "Microphone")), at)
        WindowsReport.UPDATES -> ReportView(
            when (data.optionalFlag("reboot")) {
                true -> "Restart required"
                false -> "No restart requested"
                null -> "Restart status unavailable"
            },
            "This reads the PC's local catalog. It can be out of date. Nothing is downloaded or installed.",
            listOf(catalog(data), updateHistory(data)), at, data.optionalFlag("reboot") == true)
    }
}

@Composable
internal fun WindowsReportPage(type: WindowsReport, ui: Ui, back: () -> Unit, actions: Actions = Actions.None) {
    val context = LocalContext.current
    val pc = ui.paired
    val link = ui.link as? Link.Online
    val issue = if (type == WindowsReport.PRIVACY && !LocalWindowInfo.current.isWindowFocused)
        "Return to PC to check app activity" else type.issue(link?.state)
    if (issue != null || pc == null || link == null) {
        PageScaffold(type.title, back) { EmptyState(type.glyph, "Report unavailable", issue ?: "Pair a PC first") }
        return
    }
    // Only on entry or explicit refresh. Invalidate the view on a lock, disconnection or pairing change.
    key(type, pc.fingerprint, link.address) {
        var refresh by remember { mutableIntStateOf(0) }
        var result: Fetch<ReportView> by remember { mutableStateOf(Fetch.Loading) }
        LaunchedEffect(refresh) {
            result = Fetch.Loading
            result = try {
                withContext(Dispatchers.IO) {
                    val agent = Store(context).pc(pc, link.address)
                    val bytes = agent.call("GET", type.path, readMs = if (type == WindowsReport.UPDATES) 30000 else 10000)
                    Fetch.Ready(windowsReport(type, String(bytes)))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Fetch.Failed((e as? AgentError)?.message ?: "Windows could not return this report")
            }
        }
        WindowsReportContent(type, result, { refresh++ }, back, actions)
    }
}

@Composable
internal fun WindowsReportContent(type: WindowsReport, result: Fetch<ReportView>, reload: () -> Unit, back: () -> Unit, actions: Actions = Actions.None) {
    PageScaffold(type.title, back, actions = {
        if (result != Fetch.Loading) HeaderAction(Glyph.REFRESH, "Refresh report", reload)
    }) {
        when (result) {
            Fetch.Off, Fetch.Loading -> HeroCard(container = Surfaces.card) {
                Text(when (type) {
                    WindowsReport.UPDATES -> "Reading the local update catalog"
                    WindowsReport.JOURNAL -> "Reading Windows event logs"
                    WindowsReport.PRIVACY -> "Reading app activity"
                })
            }
            is Fetch.Failed -> EmptyState(type.glyph, "Report unavailable", result.message, action = "Try again", onAction = reload)
            is Fetch.Ready -> {
                val report = result.value
                HeroCard {
                    Text(report.heading, style = MaterialTheme.typography.titleLarge)
                    Text(report.note, style = MaterialTheme.typography.bodyMedium)
                    Text("Checked ${reportTime(report.at)}", style = MaterialTheme.typography.labelLarge)
                }
                if (report.restart) {
                    val context = LocalContext.current
                    RestartChoices(actions) {
                        Store(context).updateReminder(System.currentTimeMillis() / 1000 + 3600)
                        back()
                    }
                }
                if (type == WindowsReport.JOURNAL) JournalSections(report.sections)
                else for (section in report.sections) {
                    FamilyGroup(section.title, section.lines.map { item ->
                        @Composable { p: RowPlace -> FamilyRow(p, item.label, item.detail) }
                    })
                }
            }
        }
    }
}
