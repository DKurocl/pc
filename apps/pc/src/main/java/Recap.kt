package ua.olex.pc

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import org.json.JSONObject
import ua.olex.family.*

data class RecapReport(val since: Long, val until: Long, val rows: List<Pair<String, String>>)

internal fun recentEvents(last: Long, data: JSONObject, power: List<PowerEvent>): RecapReport {
    val end = data.getLong("at")
    val start = last.takeIf { it in 1..end } ?: (end - 86400)
    val events = mutableListOf<Triple<Long, String, String>>()
    for (event in power) if (event.at > start && event.at <= end) {
        val reason = event.by?.label ?: event.source
        events += Triple(event.at, event.kind.label, listOfNotNull(reason, reportTime(event.at)).joinToString(" · "))
    }
    for (key in listOf("stops", "crashes", "system", "apps")) {
        val entries = data.optJSONArray(key) ?: continue
        for (i in 0 until entries.length()) {
            val item = entries.getJSONObject(i)
            val at = item.getLong("at")
            if (at <= start || at > end) continue
            val line = journalLine(item)
            events += Triple(at, line.label, line.detail)
        }
    }
    return RecapReport(start, end, events.distinct().sortedByDescending { it.first }.take(32).map { it.second to it.third })
}

@Composable
internal fun Recap(result: Fetch<RecapReport>, actions: Actions) {
    Text("Check recent power events, Windows errors and app crashes since your last check. The first check covers 24 hours. Windows can limit the available history.")
    FamilyButton("Check activity", actions::recap, enabled = result != Fetch.Loading)
    when (result) {
        Fetch.Off -> Unit
        Fetch.Loading -> Text("Checking recent activity")
        is Fetch.Failed -> Text(result.message)
        is Fetch.Ready -> {
            val report = result.value
            Text("From " + reportTime(report.since) + " to " + reportTime(report.until))
            if (report.rows.isEmpty()) Text("No new events in available records")
            else FamilyGroup("Newest first", report.rows.map { (label, detail) ->
                @Composable { row: RowPlace -> FamilyRow(row, label, detail) }
            })
        }
    }
}
