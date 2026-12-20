package ua.olex.pc

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import ua.olex.family.*

/** "3:05", or "1:02:03" past an hour. */
fun mediaTime(ms: Long): String = showClock(ms / 1000)

/** "23:00" for minutes after midnight. */
fun dayTime(minutes: Int): String = "%02d:%02d".format(minutes / 60, minutes % 60)

/**
 * Where a session is, moving on once a second while it plays (the clock runs off the UI clock, so pages with it still
 * settle), and a slider that seeks when the finger stops (docs/IDEAS.md 96).
 */
@Composable
internal fun SeekBar(session: Session, actions: Actions) {
    val duration = session.durationMs ?: return
    if (session.positionMs == null) return
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(session.playing, session.updatedMs) {
        now = System.currentTimeMillis()
        while (session.playing) {
            withContext(Dispatchers.Default) { delay(1000) }
            now = System.currentTimeMillis()
        }
    }
    var dragging by remember { mutableStateOf<Float?>(null) }
    val at = dragging ?: (session.positionAt(now) ?: 0L).toFloat()
    LaunchedEffect(dragging) {
        val target = dragging ?: return@LaunchedEffect
        delay(400)
        actions.seek(session.id, target.toLong())
        dragging = null
    }
    Column {
        FamilySlider("Position", mediaTime(at.toLong()), at.coerceIn(0f, duration.toFloat()), { dragging = it },
            range = 0f..duration.toFloat().coerceAtLeast(1f))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(mediaTime(at.toLong()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(mediaTime(duration), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The PC's default microphone: which one, its level and mute (docs/IDEAS.md 21). */
@Composable
internal fun MicPage(ui: Ui, actions: Actions, open: (String) -> Unit, back: () -> Unit) {
    val mic = (ui.link as? Link.Online)?.state?.sound?.mic
    PageScaffold("Microphone", back) {
        if (mic == null) {
            EmptyState(Glyph.MIC, "No microphone", "The PC reports no recording device.")
            return@PageScaffold
        }
        var dragging by remember { mutableStateOf(false) }
        var value by remember { mutableFloatStateOf(mic.volume.toFloat()) }
        if (!dragging && value.toInt() != mic.volume) value = mic.volume.toFloat()
        FamilyGroup(null, listOf(
            { place -> SwitchRow(place, "Mute the microphone", "Apps on the PC hear nothing", mic.muted) { actions.setMic(null, it) } },
            { place -> SliderRow(place, "Level", "${value.toInt()} %", value, { dragging = true; value = it; actions.setMic(it.toInt(), null) },
                range = 0f..100f, onChangeFinished = { dragging = false }) },
            { place -> FamilyRow(place, "Microphone", mic.inputs.firstOrNull { it.isDefault }?.name ?: "None", leading = { EntryIcon(Glyph.MIC) },
                enabled = mic.inputs.size > 1) { open("mic-input") } },
        ))
    }
}

@Composable
internal fun MicInputPage(ui: Ui, actions: Actions, back: () -> Unit) {
    val inputs = ((ui.link as? Link.Online)?.state?.sound?.mic?.inputs).orEmpty()
    ChoicePage("Microphone", inputs.map { it.name }, inputs.indexOfFirst { it.isDefault }, back,
        footer = "The chosen microphone becomes the default for everything on the PC.") { actions.setMicInput(inputs[it].id) }
}

/** Keeps the PC quiet at night (docs/IDEAS.md 101): the PC turns its volume down whenever it goes above the limit. */
@Composable
internal fun NightLimitPage(ui: Ui, actions: Actions, back: () -> Unit) {
    val saved = (ui.link as? Link.Online)?.state?.nightLimit
    var from by rememberSaveable { mutableStateOf(saved?.from ?: (23 * 60)) }
    var to by rememberSaveable { mutableStateOf(saved?.to ?: (7 * 60)) }
    var max by rememberSaveable { mutableFloatStateOf((saved?.max ?: 20).toFloat()) }
    var picking by rememberSaveable { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val on = saved != null
    fun save(f: Int = from, t: Int = to, m: Int = max.toInt()) { if (on && f != t) actions.setNightLimit(NightLimit(f, t, m)) }
    PageScaffold("Night volume limit", back) {
        FamilyGroup(null, listOf(
            { place -> SwitchRow(place, "Limit the volume at night", if (on) "From ${dayTime(from)} to ${dayTime(to)}, at most ${max.toInt()} %" else "Off",
                on) { actions.setNightLimit(if (it) NightLimit(from, to, max.toInt()) else null) } },
            { place -> FamilyRow(place, "From", dayTime(from), leading = { EntryIcon(Glyph.BEDTIME) }) { picking = "from" } },
            { place -> FamilyRow(place, "To", dayTime(to), leading = { EntryIcon(Glyph.LIGHT_MODE) }) { picking = "to" } },
            { place -> SliderRow(place, "Highest volume", "${max.toInt()} %", max, { max = it.toInt().toFloat() }, range = 0f..100f,
                onChangeFinished = { save() }) },
        ))
        Text("The PC keeps it, so it holds while the phone is away. Turning the volume up in that time brings it back down.",
            Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    picking?.let { which ->
        val start = if (which == "from") from else to
        FamilyTimePickerDialog(start / 60, start % 60, android.text.format.DateFormat.is24HourFormat(context), { picking = null }) { h, m ->
            picking = null
            if (which == "from") { from = h * 60 + m; save(f = from) } else { to = h * 60 + m; save(t = to) }
        }
    }
}

/** The media pauses after a while, the volume fading first (docs/IDEAS.md 97). */
val MEDIA_SLEEP_MINUTES = listOf(15, 30, 45, 60, 90, 120)

@Composable
internal fun MediaSleepPage(ui: Ui, actions: Actions, back: () -> Unit) {
    val due = (ui.link as? Link.Online)?.state?.mediaSleep
    val options = listOf(if (due == null) "Off" else "Off (now pauses at ${clock(due)})") + MEDIA_SLEEP_MINUTES.map { "$it minutes" }
    ChoicePage("Media sleep timer", options, if (due == null) 0 else -1, back,
        footer = "The PC turns the volume down over the last 30 seconds, pauses what plays and puts the volume back.") { i ->
        actions.setMediaSleep(if (i == 0) null else MEDIA_SLEEP_MINUTES[i - 1])
        back()
    }
}

/** The time of day on the phone for Unix seconds. */
private fun clock(unix: Long): String =
    java.time.Instant.ofEpochSecond(unix).atZone(java.time.ZoneId.systemDefault()).toLocalTime().withSecond(0).withNano(0).toString()
