package ua.olex.pc

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlin.math.roundToInt
import org.json.JSONObject
import ua.olex.family.*

const val MONITOR_AGENT = "1.16.0"

data class MonitorLevel(val value: Int, val max: Int)
data class PcMonitor(
    val id: String,
    val name: String,
    val brightness: MonitorLevel?,
    val contrast: MonitorLevel?,
    val input: Int?,
    val inputs: List<Int>,
    val asleep: Boolean?,
)

internal fun monitorsFrom(text: String): List<PcMonitor> {
    val data = JSONObject(text).getJSONArray("monitors")
    return List(data.length()) { i ->
        val m = data.getJSONObject(i)
        fun level(k: String) = m.optJSONObject(k)?.let {
            MonitorLevel(it.getInt("value"), it.getInt("max"))
        }?.takeIf { it.max in 1..65535 && it.value in 0..it.max }
        val options = m.getJSONArray("inputs")
        val inputs = List(options.length()) { options.getInt(it) }.distinct()
        val input = m.optInt("input", -1).takeIf { it in inputs }
        PcMonitor(m.getString("id"), m.getString("name"), level("brightness"), level("contrast"),
            input, if (input == null) emptyList() else inputs, if (m.isNull("asleep")) null else m.getBoolean("asleep"))
    }
}

internal fun monitorChange(id: String, control: String, value: Int) =
    Json.obj("id" to id, "control" to control, "value" to value)

internal fun Agent.monitors() = monitorsFrom(String(call("GET", "/v1/monitors", readMs = 10000)))

internal fun monitorPort(code: Int): String = when (code) {
    1, 2 -> "VGA $code"
    3, 4 -> "DVI ${code - 2}"
    5, 6 -> "Composite ${code - 4}"
    7, 8 -> "S-Video ${code - 6}"
    in 9..11 -> "Tuner ${code - 8}"
    in 12..14 -> "Component ${code - 11}"
    15, 16 -> "DisplayPort ${code - 14}"
    17, 18 -> "HDMI ${code - 16}"
    else -> "Input 0x${code.toString(16).uppercase()}"
}

internal fun monitorRequirement(state: PcState?) = when {
    state == null -> "The PC is not answering"
    !agentAtLeast(state.version, MONITOR_AGENT) -> "Update PC Agent to $MONITOR_AGENT or later"
    !state.signedIn -> "Sign in on the PC"
    else -> null
}

@Composable
private fun MonitorLevelRow(place: RowPlace, title: String, level: MonitorLevel, busy: Boolean, set: (Int) -> Unit) {
    var value by remember(level, busy) { mutableFloatStateOf(level.value.toFloat()) }
    // DDC/CI can take hundreds of milliseconds. Send just the final setting on the monitor's own scale.
    SliderRow(place, title, "${value.roundToInt()} / ${level.max}", value, { value = it },
        range = 0f..level.max.toFloat(), enabled = !busy,
        onChangeFinished = { if (value.roundToInt() != level.value) set(value.roundToInt()) })
}

@Composable
private fun MonitorRows(m: PcMonitor, name: String, busy: Boolean, actions: Actions, choose: (String) -> Unit) {
    val rows = ArrayList<@Composable (RowPlace) -> Unit>()
    m.brightness?.let { level ->
        rows += { p -> MonitorLevelRow(p, "Brightness", level, busy) { actions.setMonitor(m.id, "brightness", it) } }
    }
    m.contrast?.let { level ->
        rows += { p -> MonitorLevelRow(p, "Contrast", level, busy) { actions.setMonitor(m.id, "contrast", it) } }
    }
    m.input?.let { input ->
        rows += { p -> FamilyRow(p, "Video input", monitorPort(input), enabled = m.inputs.size > 1 && !busy,
            leading = { EntryIcon(Glyph.TV) }) { choose(m.id) } }
    }
    m.asleep?.let { asleep ->
        rows += { p -> FamilyRow(p, if (asleep) "Wake this display" else "Sleep this display",
            "You may need the monitor button to wake it", enabled = !busy,
            leading = { EntryIcon(if (asleep) Glyph.SUNNY else Glyph.BEDTIME) }) {
                actions.setMonitor(m.id, "sleep", if (asleep) 0 else 1)
            } }
    }
    if (rows.isEmpty()) rows += { p -> FamilyRow(p, "No controls available", "Check DDC/CI in the monitor menu") }
    FamilyGroup(name, rows)
}

@Composable
internal fun MonitorPage(ui: Ui, actions: Actions, choose: (String) -> Unit, back: () -> Unit) {
    val link = ui.link as? Link.Online
    val issue = monitorRequirement(link?.state)
    LaunchedEffect(link?.address, issue) { if (issue == null) actions.loadMonitors() }
    PageScaffold("Monitors", back) {
        if (issue != null) {
            EmptyState(Glyph.TV, "Monitors unavailable", issue)
            return@PageScaffold
        }
        when (val f = ui.monitors) {
            Fetch.Off, Fetch.Loading -> HeroCard(container = Surfaces.card) {
                Text("Checking monitor controls", style = MaterialTheme.typography.titleMedium)
            }
            is Fetch.Failed -> EmptyState(Glyph.TV, "Could not read the monitors", f.message,
                action = "Try again", onAction = actions::loadMonitors)
            is Fetch.Ready -> {
                val monitors = f.value
                if (monitors.isEmpty()) {
                    EmptyState(Glyph.TV, "No monitors found", "Connect a monitor and turn on DDC/CI in its menu.",
                        action = "Try again", onAction = actions::loadMonitors)
                    return@PageScaffold
                }
                for (m in monitors) key(m.id) {
                    val name = if (monitors.size == 1) link?.state?.display?.monitor?.ifBlank { null } else null
                    MonitorRows(m, name ?: m.name, ui.monitorBusy, actions, choose)
                }
                FamilyButton("Refresh", actions::loadMonitors, glyph = Glyph.REFRESH,
                    enabled = !ui.monitorBusy, busy = ui.monitorBusy)
                Text("Only controls reported over DDC/CI appear here. Screen on the previous page controls all displays.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun MonitorInputPage(ui: Ui, actions: Actions, id: String, back: () -> Unit) {
    val link = ui.link as? Link.Online
    val issue = monitorRequirement(link?.state)
    val m = (ui.monitors as? Fetch.Ready)?.value?.find { it.id == id }
    val error = (ui.monitors as? Fetch.Failed)?.message
    if (issue != null || m == null || m.inputs.isEmpty()) {
        PageScaffold("Video input", back) {
            EmptyState(Glyph.TV, "Input unavailable", issue ?: error ?: "The monitor may be on another input.",
                action = "Back to monitors", onAction = back)
        }
        return
    }
    ChoicePage("Video input", m.inputs.map(::monitorPort), m.inputs.indexOf(m.input), back,
        footer = if (ui.monitorBusy) "Checking the selected input" else
            "Switching away from this PC can disconnect the monitor. Use its own menu to switch back if needed.") { index ->
        if (!ui.monitorBusy) actions.setMonitor(m.id, "input", m.inputs[index])
    }
}
