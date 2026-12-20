package ua.olex.pc

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ua.olex.family.*

/** The weekly schedule and the watch for quiet (M11b, docs/IDEAS.md 1-3); both end in the PC's ordinary timer. */

private val weekDays = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
private val quietActions = listOf(TimerAction.SLEEP, TimerAction.SHUTDOWN)
private val idleChoices = listOf(15, 30, 60, 90)

@Composable
private fun Note(text: String) = Text(text, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant)

private fun TimerAction.glyph() = when (this) { TimerAction.SLEEP -> Glyph.BEDTIME; TimerAction.SHUTDOWN -> Glyph.POWER_SETTINGS_NEW; TimerAction.RESTART -> Glyph.REFRESH }

/** The schedule's line on the Power page. */
internal fun scheduleLine(rules: List<PowerRule>): String = when (rules.size) {
    0 -> "Sleep, shut down or restart at set times"
    1 -> "${rules[0].title()}, ${rules[0].at.days().lowercase()}"
    else -> "${rules[0].title()} and ${rules.size - 1} more"
}

@Composable
internal fun SchedulePage(ui: Ui, open: (String) -> Unit, edit: (Int) -> Unit, back: () -> Unit) {
    val power = (ui.link as? Link.Online)?.state?.power
    PageScaffold("Schedule", back) {
        if (power == null) { EmptyState(Glyph.SCHEDULE, "The PC is not answering", "The schedule lives on the PC; it is shown while the PC is up."); return@PageScaffold }
        val rules = power.schedule
        if (rules.isEmpty()) EmptyState(Glyph.SCHEDULE, "No times yet", "Say when the PC sleeps or shuts down by itself, every week.")
        else FamilyGroup(null, rules.mapIndexed { i, r ->
            { place: RowPlace -> FamilyRow(place, r.title(), r.at.days(), leading = { EntryIcon(r.action.glyph()) }) { edit(i); open("power-rule") } }
        })
        if (rules.size < 14) FamilyGroup(null, listOf(
            { place -> FamilyRow(place, "Add a time", null, leading = { EntryIcon(Glyph.ADD) }) { edit(-1); open("power-rule") } },
        ))
        Note("The PC keeps the schedule and works it with the phone away. Ten minutes before, it sets its timer: the PC warns a minute ahead, this phone too, and Cancel skips that one time.")
    }
}

/** One time of the schedule; [index] -1 adds one. Saving sends the whole schedule. */
@Composable
internal fun RulePage(ui: Ui, actions: Actions, index: Int, back: () -> Unit) {
    val rules = (ui.link as? Link.Online)?.state?.power?.schedule.orEmpty()
    val old = rules.getOrNull(index)
    val context = androidx.compose.ui.platform.LocalContext.current
    var action by rememberSaveable { mutableStateOf(old?.action ?: TimerAction.SLEEP) }
    var hour by rememberSaveable { mutableIntStateOf(old?.at?.hour ?: 23) }
    var minute by rememberSaveable { mutableIntStateOf(old?.at?.minute ?: 30) }
    // Days as bits, Monday the lowest.
    var days by rememberSaveable { mutableIntStateOf(old?.at?.days?.fold(0) { m, d -> m or (1 shl (d - 1)) } ?: 0b11111) }
    var picking by remember { mutableStateOf(false) }
    val chosen = (1..7).filter { days and (1 shl (it - 1)) != 0 }.toSet()
    val rule = PowerRule(At(hour, minute, chosen), action)
    PageScaffold(if (old == null) "Add a time" else "Edit time", back) {
        GroupTitle("Then the PC")
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (a in TimerAction.entries) FamilyChip(a.label, a == action, { action = a }, glyph = a.glyph())
        }
        FamilyGroup(null, listOf(
            { place -> FamilyRow(place, "Time", "%02d:%02d".format(hour, minute), leading = { EntryIcon(Glyph.SCHEDULE) }) { picking = true } },
        ))
        GroupTitle("Days")
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((i, d) in weekDays.withIndex()) FamilyChip(d, i + 1 in chosen, { days = days xor (1 shl i) })
        }
        Note(if (chosen.isEmpty()) "Pick at least one day." else "${rule.title()}, ${rule.at.days().lowercase()}, by the PC's clock.")
        FamilyButton("Save", {
            actions.setSchedule(if (old == null) rules + rule else rules.mapIndexed { i, r -> if (i == index) rule else r })
            back()
        }, Modifier.padding(horizontal = 16.dp), kind = ButtonKind.PRIMARY, glyph = Glyph.CHECK, enabled = chosen.isNotEmpty())
        if (old != null) FamilyGroup(null, listOf(
            { place -> FamilyRow(place, "Delete this time", null, danger = true, leading = { EntryIcon(Glyph.DELETE) }) {
                actions.setSchedule(rules.filterIndexed { i, _ -> i != index }); back() } },
        ))
    }
    if (picking) FamilyTimePickerDialog(hour, minute, android.text.format.DateFormat.is24HourFormat(context), { picking = false }) { h, m ->
        hour = h; minute = m; picking = false
    }
}

/** Sleep or shut down when downloads finish, work finishes or nobody uses the PC (docs/IDEAS.md 2, 3). */
@Composable
internal fun QuietPage(ui: Ui, actions: Actions, back: () -> Unit) {
    val state = (ui.link as? Link.Online)?.state
    var action by rememberSaveable { mutableStateOf(TimerAction.SLEEP) }
    var downloads by rememberSaveable { mutableStateOf(false) }
    var work by rememberSaveable { mutableStateOf(false) }
    var idle by rememberSaveable { mutableStateOf(true) }
    var minutes by rememberSaveable { mutableIntStateOf(30) }
    PageScaffold("When it goes quiet", back) {
        if (state == null) { EmptyState(Glyph.BEDTIME, "The PC is not answering", "The PC watches itself; start it while the PC is up."); return@PageScaffold }
        val watching = state.power.quiet
        if (watching != null) {
            HeroCard(container = Surfaces.card) {
                Text("Watching", style = MaterialTheme.typography.titleLarge)
                Text("${watching.line()}. Then it warns for a minute and ${watching.action.label.lowercase()}s; Cancel stops it.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FamilyButton("Stop watching", { actions.watchQuiet(null) }, Modifier.padding(top = 8.dp), kind = ButtonKind.TONAL, glyph = Glyph.CLOSE)
            }
            return@PageScaffold
        }
        GroupTitle("Then the PC")
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (a in quietActions) FamilyChip(a.label, a == action, { action = a }, glyph = a.glyph())
        }
        FamilyGroup("Wait until", listOf(
            { place -> SwitchRow(place, "Downloads finish", "Busy downloading, then calm for 3 minutes", downloads) { downloads = it } },
            { place -> SwitchRow(place, "Work finishes", "A render or an update: the processor busy, then calm", work) { work = it } },
            { place -> SwitchRow(place, "Nobody uses it", "No mouse or keyboard, even with a video playing", idle) { idle = it } },
        ))
        if (idle) {
            GroupTitle("Nobody for")
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (m in idleChoices) FamilyChip(Quiet.minutes(m), m == minutes, { minutes = m })
            }
        }
        val want = Quiet(action, downloads, work, if (idle) minutes else null)
        val any = downloads || work || idle
        Note(if (any) "${want.line()}. Each chosen one must hold. One time only: the watch ends when it fires." else "Pick what to wait for.")
        FamilyButton("Start watching", { actions.watchQuiet(want) }, Modifier.padding(horizontal = 16.dp), kind = ButtonKind.PRIMARY,
            glyph = Glyph.CHECK, enabled = any)
    }
}

/** The last week's power events, what keeps the PC awake now (docs/IDEAS.md 131, 133). */
@Composable
internal fun HistoryPage(ui: Ui, actions: Actions, open: (String) -> Unit, now: () -> Long, back: () -> Unit) {
    androidx.compose.runtime.LaunchedEffect(Unit) { actions.loadHistory() }
    PageScaffold("Power history", back) {
        when (val f = ui.history) {
            Fetch.Off, Fetch.Loading -> HeroCard(container = Surfaces.card) {
                Text("Reading the PC", style = MaterialTheme.typography.titleMedium)
                Text("Windows' event log for the last week.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            is Fetch.Failed -> {
                val bad = Status.bad()
                HeroCard(container = bad.paper) {
                    Text(f.message, color = bad.ink, style = MaterialTheme.typography.titleMedium)
                    FamilyButton("Try again", actions::loadHistory, Modifier.padding(top = 8.dp), kind = ButtonKind.TONAL, glyph = Glyph.REFRESH)
                }
            }
            is Fetch.Ready -> {
                val h = f.value
                FamilyGroup("Keeping it awake now", if (h.holders.isEmpty()) listOf(
                    { place -> FamilyRow(place, "Nothing", "Windows sleeps as it is set to", leading = { EntryIcon(Glyph.BEDTIME) }) },
                ) else h.holders.map { a ->
                    { place: RowPlace -> FamilyRow(place, a.who, listOfNotNull(holderKind(a.kind), a.reason).joinToString(": "),
                        leading = { EntryIcon(if (a.kind == "display") Glyph.TV else Glyph.SUNNY) }) }
                })
                val armed = h.wakeDevices.count { it.armed }
                FamilyGroup(null, listOf(
                    { place -> FamilyRow(place, "Devices that can wake it", "$armed of ${h.wakeDevices.size} on", leading = { EntryIcon(Glyph.MOUSE) }) {
                        open("power-wake") } },
                ))
                if (h.events.isEmpty()) EmptyState(Glyph.HISTORY, "Nothing in the last week", "Windows logged no starts, sleeps or wakes.")
                val zone = java.time.ZoneId.systemDefault()
                val today = java.time.Instant.ofEpochSecond(now()).atZone(zone).toLocalDate()
                for ((day, events) in h.events.groupBy { java.time.Instant.ofEpochSecond(it.at).atZone(zone).toLocalDate() }) {
                    FamilyGroup(dayTitle(day, today), events.map { e ->
                        { place: RowPlace -> FamilyRow(place, "${e.kind.label} at ${hhmm(e.at, zone)}", eventLine(e),
                            leading = { EntryIcon(e.kind.glyph()) }) }
                    })
                }
                Note("From Windows' System log. \"From the phone\" and the rest come from what PC Agent did; a wake by the network is Wake from this phone or the relay.")
            }
        }
    }
}

private fun holderKind(kind: String) = when (kind) {
    "display" -> "Keeps the screen on"; "system" -> "Keeps it from sleeping"; "awaymode" -> "Away mode"; else -> "Keeps it running"
}

private fun hhmm(at: Long, zone: java.time.ZoneId) =
    java.time.format.DateTimeFormatter.ofLocalizedTime(java.time.format.FormatStyle.SHORT).format(java.time.Instant.ofEpochSecond(at).atZone(zone))

private fun dayTitle(day: java.time.LocalDate, today: java.time.LocalDate) = when (day) {
    today -> "Today"
    today.minusDays(1) -> "Yesterday"
    else -> day.format(java.time.format.DateTimeFormatter.ofPattern("EEEE d MMMM", java.util.Locale.ENGLISH))
}

private fun EventKind.glyph() = when (this) {
    EventKind.BOOT -> Glyph.POWER_SETTINGS_NEW; EventKind.SHUTDOWN -> Glyph.POWER_SETTINGS_NEW; EventKind.CRASH -> Glyph.WARNING
    EventKind.SLEEP -> Glyph.BEDTIME; EventKind.WAKE -> Glyph.SUNNY
}

private fun eventLine(e: PowerEvent): String? = when {
    e.by != null -> e.by.label.replaceFirstChar { it.uppercase() }
    e.kind == EventKind.WAKE && e.source != null -> "By ${e.source}"
    e.kind == EventKind.CRASH -> "Power lost, a hang or a crash"
    else -> null
}

/** The devices armed to wake the PC (docs/IDEAS.md 132): stop the one that wakes it at night. */
@Composable
internal fun WakeDevicesPage(ui: Ui, actions: Actions, back: () -> Unit) {
    val devices = (ui.history as? Fetch.Ready)?.value?.wakeDevices
    PageScaffold("Devices that can wake it", back) {
        if (devices == null) { EmptyState(Glyph.MOUSE, "Not read yet", "Open the power history first."); return@PageScaffold }
        if (devices.isEmpty()) { EmptyState(Glyph.MOUSE, "No devices", "Windows lets no device wake this PC."); return@PageScaffold }
        FamilyGroup(null, devices.map { d ->
            { place: RowPlace -> SwitchRow(place, d.name, if (d.network) "Wake from the phone needs it" else null, d.armed, enabled = !d.network) {
                actions.setWakeDevice(d.name, it) } }
        })
        Note("A mouse nudged at night wakes the PC; turn it off here. Turned off from the phone, a device stays in this list so it can be turned on again.")
    }
}
