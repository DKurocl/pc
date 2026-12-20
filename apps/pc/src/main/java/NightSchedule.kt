package ua.olex.pc

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import ua.olex.family.*

@Composable
internal fun NightSchedulePage(ui: Ui, actions: Actions, back: () -> Unit) {
    val state = (ui.link as? Link.Online)?.state
    val context = LocalContext.current
    val saved = state?.nightSchedule
    val supported = state?.display?.nightLight != null
    var from by rememberSaveable(saved) { mutableIntStateOf(saved?.from ?: 1380) }
    var to by rememberSaveable(saved) { mutableIntStateOf(saved?.to ?: 420) }
    var start by rememberSaveable { mutableStateOf<Boolean?>(null) }
    PageScaffold("Night light schedule", back) {
        if (state == null || !agentAtLeast(state.version, NIGHT_AGENT) || (!supported && saved == null)) {
            EmptyState(Glyph.NIGHTLIGHT, "Schedule unavailable", when {
                state == null -> "Connect to the PC first."
                !agentAtLeast(state.version, NIGHT_AGENT) -> "Update PC Agent to $NIGHT_AGENT or later."
                else -> "Night light is unavailable on this PC."
            })
            return@PageScaffold
        }
        MainSwitchBar("Use a schedule", saved != null, enabled = saved != null || from != to) {
            actions.nightSchedule(if (it) NightSchedule(from, to) else null)
        }
        FamilyGroup("PC time", listOf(
            { p -> FamilyRow(p, "Turn on", dayTime(from), enabled = supported, leading = { EntryIcon(Glyph.NIGHTLIGHT) }) { start = true } },
            { p -> FamilyRow(p, "Turn off", dayTime(to), enabled = supported, leading = { EntryIcon(Glyph.LIGHT_MODE) }) { start = false } },
        ))
        FamilyGroup(null, listOf({ p -> FamilyRow(p, when {
            !supported -> "Night light is unavailable"
            from == to -> "Choose two different times"
            else -> "The schedule runs on the PC"
        }, when {
            !supported -> "You can still turn off the schedule."
            from == to -> "Your changes have not been saved."
            else -> "Manual changes last until the next scheduled time. Turn off the Windows schedule to avoid conflicts."
        }) }))
        start?.let { first ->
            val time = if (first) from else to
            FamilyTimePickerDialog(time / 60, time % 60, android.text.format.DateFormat.is24HourFormat(context), { start = null }) { h, m ->
                start = null
                if (first) from = h * 60 + m else to = h * 60 + m
                if (saved != null && from != to) actions.nightSchedule(NightSchedule(from, to))
            }
        }
    }
}
