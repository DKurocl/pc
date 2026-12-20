package ua.olex.pc

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import ua.olex.family.*

/** The countdowns offered with one tap, in minutes (docs/IDEAS.md 153). */
val COUNTDOWN_MINUTES = listOf(1, 5, 10, 15, 30, 60)

/** "18:30" on the phone for Unix seconds. */
fun timeOf(unix: Long): String =
    java.time.Instant.ofEpochSecond(unix).atZone(java.time.ZoneId.systemDefault()).toLocalTime().withSecond(0).withNano(0).toString()

/** The next [hour]:[minute] after [nowUnix] on the phone's clock, in Unix seconds. */
fun nextTime(hour: Int, minute: Int, nowUnix: Long): Long {
    val now = java.time.Instant.ofEpochSecond(nowUnix).atZone(java.time.ZoneId.systemDefault())
    var t = now.withHour(hour).withMinute(minute).withSecond(0).withNano(0)
    if (!t.isAfter(now)) t = t.plusDays(1)
    return t.toEpochSecond()
}

/** What a waiting reminder's row says under its text. */
fun reminderLine(r: Reminder, nowUnix: Long): String {
    val left = ((r.atUnix - nowUnix + 59) / 60).coerceAtLeast(0)
    val inWords = if (left < 60) "in $left min" else "in ${left / 60} h ${left % 60} min"
    return (if (r.countdown) "Countdown to " else "At ") + timeOf(r.atUnix) + ", " + inWords
}

/**
 * Text for the PC (docs/IDEAS.md 99, 100, 152, 153): shown in the corner of its screen, read aloud, or kept as a
 * reminder or countdown that the PC shows by itself on time, while the phone is away.
 */
@Composable
internal fun PcScreenPage(ui: Ui, actions: Actions, now: () -> Long, back: () -> Unit) {
    val state = (ui.link as? Link.Online)?.state
    var text by remember { mutableStateOf(TextFieldValue("")) }
    var picking by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val said = text.text.trim()
    val fits = said.length <= MAX_PC_TEXT
    val newAgent = state != null && agentAtLeast(state.version, PLAY_AGENT)
    val user = newAgent && state.signedIn
    PageScaffold("On the PC screen", back) {
        FamilyTextField(text, { text = it }, "A message, a reminder or what to say")
        if (!fits) Text("At most $MAX_PC_TEXT characters.", Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error)
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FamilyButton("Show on the PC", { actions.message(said) }, kind = ButtonKind.PRIMARY, glyph = Glyph.TEXT_SNIPPET,
                enabled = user && said.isNotEmpty() && fits)
            FamilyButton("Say aloud", { actions.say(said) }, kind = ButtonKind.TONAL, glyph = Glyph.GRAPHIC_EQ,
                enabled = user && said.isNotEmpty() && fits)
        }
        GroupTitle("Count down")
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (m in COUNTDOWN_MINUTES) FamilyButton("$m min", {
                actions.addReminder(said.ifEmpty { "Countdown" }, now() + m * 60, true)
            }, kind = ButtonKind.TONAL, enabled = newAgent && fits)
        }
        FamilyButton("Remind me at a time", { picking = true }, Modifier.padding(horizontal = 16.dp), kind = ButtonKind.TONAL,
            glyph = Glyph.NOTIFICATIONS, enabled = newAgent && said.isNotEmpty() && fits)
        val waiting = state?.reminders.orEmpty()
        if (waiting.isNotEmpty()) FamilyGroup("Waiting on the PC", waiting.map { r ->
            @Composable { place: RowPlace ->
                FamilyRow(place, r.text, reminderLine(r, now()), leading = { EntryIcon(if (r.countdown) Glyph.TIMER else Glyph.NOTIFICATIONS) },
                    trailing = { Symbol(Glyph.DELETE, size = 24.dp, color = MaterialTheme.colorScheme.onSurfaceVariant) }) { actions.removeReminder(r.id) }
            }
        })
        Text(when {
            state == null -> "Shows while the PC is up."
            !newAgent -> "Update PC Agent on the PC to ${PLAY_AGENT} or newer for this."
            !state.signedIn -> "Messages and speech need someone signed in on the PC. Reminders wait for sign-in."
            else -> "A countdown shows at once and rings at zero. A reminder shows at its time, also while the phone is away. Tap one above to remove it."
        }, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (picking) {
        val start = java.time.LocalTime.now().plusHours(1)
        FamilyTimePickerDialog(start.hour, 0, android.text.format.DateFormat.is24HourFormat(context), { picking = false }) { h, m ->
            picking = false
            actions.addReminder(said, nextTime(h, m, now()), false)
        }
    }
}
