package ua.olex.pc

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import ua.olex.family.*

internal fun Step.glyph(): Glyph = when (this) {
    Step.Wake -> Glyph.POWER_SETTINGS_NEW
    Step.SignIn -> Glyph.VPN_KEY
    is Step.Power -> when (action) {
        PowerAction.SLEEP -> Glyph.BEDTIME; PowerAction.RESTART -> Glyph.REFRESH; PowerAction.SHUTDOWN -> Glyph.POWER_SETTINGS_NEW; PowerAction.LOCK -> Glyph.LOCK
        PowerAction.SIGN_OUT -> Glyph.PERSON; PowerAction.SWITCH_USER -> Glyph.GROUP; PowerAction.FIRMWARE -> Glyph.MEMORY
    }
    is Step.Volume -> Glyph.VOLUME_UP
    is Step.Mute -> if (on) Glyph.VOLUME_OFF else Glyph.VOLUME_UP
    is Step.Media -> when (action) { MediaAction.PLAY_PAUSE, MediaAction.PLAY -> Glyph.PLAY_ARROW; MediaAction.NEXT -> Glyph.SKIP_NEXT; MediaAction.PREVIOUS -> Glyph.SKIP_PREVIOUS }
    is Step.Screen -> Glyph.TV
    is Step.NightLight -> Glyph.NIGHTLIGHT
    is Step.Hdr -> Glyph.HD
    is Step.Refresh -> Glyph.SPEED
    is Step.Output -> Glyph.SPEAKER
    is Step.Launch -> Glyph.APPS
    is Step.Wait -> Glyph.SCHEDULE
    is Step.MicMute -> Glyph.MIC
    is Step.Keys -> Glyph.KEYBOARD
    is Step.Type -> Glyph.TEXT_FIELDS
    is Step.Message -> Glyph.TEXT_SNIPPET
    is Step.Say -> Glyph.GRAPHIC_EQ
    is Step.Rise -> Glyph.ARROW_UPWARD
}

private fun Step.title(): String = label().replaceFirstChar(Char::uppercase)

/** What a running scene's row says: the step it is on. */
private fun running(scene: Scene, run: SceneRun?): String? =
    if (run?.id != scene.id) null else "Step ${run.step + 1} of ${scene.steps.size}: ${scene.steps.getOrNull(run.step)?.label().orEmpty()}. Tap to stop."

/** Home's pinned scenes (docs/IDEAS.md 69, 77): a tap runs one; a scene of one step pins any single action. */
@Composable
internal fun ScenesGroup(ui: Ui, actions: Actions, open: (String) -> Unit, edit: (Scene?) -> Unit) {
    val pinned = ui.scenes.filter { it.pinned }
    val rows = pinned.map { scene ->
        @Composable { place: RowPlace ->
            FamilyRow(place, scene.name, running(scene, ui.sceneRun) ?: scene.summary(), leading = { EntryIcon(Glyph.AUTO_AWESOME) },
                enabled = ui.sceneRun == null || ui.sceneRun.id == scene.id) {
                if (ui.sceneRun?.id == scene.id) actions.stopScene() else actions.runScene(scene)
            }
        }
    }
    val more = @Composable { place: RowPlace ->
        if (ui.scenes.isEmpty()) FamilyRow(place, "Make a scene", "Wake, sign in and start a game with one tap", leading = { EntryIcon(Glyph.ADD) }) { edit(null) }
        else FamilyRow(place, "All scenes", if (pinned.size == ui.scenes.size) null else "${ui.scenes.size - pinned.size} not on Home",
            leading = { EntryIcon(Glyph.EDIT) }) { open("scenes") }
    }
    FamilyGroup("Scenes", rows + more)
}

@Composable
internal fun ScenesPage(ui: Ui, edit: (Scene?) -> Unit, back: () -> Unit) {
    // An alarm opens as a new scene to change before it is saved; the edit page's Save keeps it.
    PageScaffold("Scenes", back) {
        if (ui.scenes.isEmpty()) EmptyState(Glyph.AUTO_AWESOME, "No scenes", "A scene runs several steps with one tap, such as wake the PC, sign in and start a game.")
        else FamilyGroup(null, ui.scenes.map { scene ->
            @Composable { place: RowPlace ->
                FamilyRow(place, scene.name, scene.summary() + (scene.at?.let { ". ${it.days()} at ${hhmm(it)}" } ?: "") + if (scene.pinned) "" else ". Not on Home", leading = { EntryIcon(Glyph.AUTO_AWESOME) },
                    trailing = { Symbol(Glyph.EDIT, size = 24.dp, color = MaterialTheme.colorScheme.onSurfaceVariant) }) { edit(scene) }
            }
        })
        FamilyButton("Make a scene", { edit(null) }, kind = ButtonKind.PRIMARY, glyph = Glyph.ADD)
        FamilyButton("Make an alarm", { edit(alarmScene()) }, kind = ButtonKind.TONAL, glyph = Glyph.SUNNY)
        Text("Scenes are kept on this phone and run while PC is open on it. A step that fails stops the scene and says why.",
            Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun SceneEditPage(draft: Scene, change: (Scene) -> Unit, ui: Ui, actions: Actions, open: (String) -> Unit, back: () -> Unit) {
    var name by remember(draft.id) { mutableStateOf(TextFieldValue(draft.name)) }
    var picked by remember { mutableStateOf<Int?>(null) }
    var deleting by remember { mutableStateOf(false) }
    val saved = ui.scenes.any { it.id == draft.id }
    val current = draft.copy(name = name.text.trim())
    PageScaffold(if (saved) "Edit scene" else "New scene", back) {
        FamilyTextField(name, { name = it; change(draft.copy(name = it.text)) }, "Name, such as Game night", singleLine = true, imeAction = ImeAction.Done)
        FamilyGroup(null, listOf(
            { place -> SwitchRow(place, "Show on Home", "Run it from Home with one tap", draft.pinned) { change(current.copy(pinned = it)) } },
        ))
        val steps = draft.steps.mapIndexed { i, step ->
            @Composable { place: RowPlace ->
                FamilyRow(place, "${i + 1}. ${step.title()}", null, leading = { EntryIcon(step.glyph()) },
                    trailing = { Symbol(Glyph.MORE_VERT, size = 24.dp, color = MaterialTheme.colorScheme.onSurfaceVariant) }) { picked = i }
            }
        }
        val add = @Composable { place: RowPlace ->
            FamilyRow(place, "Add a step", if (draft.steps.isEmpty()) "Wake, sign in, sound, the display, a Launch button" else null,
                leading = { EntryIcon(Glyph.ADD) }, enabled = draft.steps.size < MAX_STEPS) { change(current); open("scene-step") }
        }
        FamilyGroup("Steps", steps + add)
        val outside = mutableListOf<@Composable (RowPlace) -> Unit>(
            { place -> FamilyRow(place, "Schedule", draft.at?.let { "${it.days()} at ${hhmm(it)}" } ?: "Off. Run it by itself at a time.",
                leading = { EntryIcon(Glyph.SCHEDULE) }) { change(current); open("scene-time") } },
            { place -> FamilyRow(place, "Home and away", draft.trigger?.label ?: "Off. Run it as you come home or leave.",
                leading = { EntryIcon(Glyph.HOME) }) { change(current); open("scene-when") } },
        )
        if (saved) {
            outside += { place -> FamilyRow(place, "Write to an NFC tag", "Touch the tag to run the scene", leading = { EntryIcon(Glyph.SENSORS) }) { open("scene-nfc") } }
            outside += { place -> FamilyRow(place, "Add to home screen", "Or long-press PC's icon; Quick Settings has PC scene tiles too",
                leading = { EntryIcon(Glyph.OPEN_IN_NEW) }) { actions.pinScene(current) } }
        }
        FamilyGroup("Run it from", outside)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            if (saved) FamilyButton("Delete", { deleting = true }, kind = ButtonKind.TEXT)
            FamilyButton("Run", { actions.runScene(current) }, kind = ButtonKind.TONAL, glyph = Glyph.PLAY_ARROW,
                enabled = draft.steps.isNotEmpty() && ui.sceneRun == null)
            FamilyButton("Save", { actions.saveScene(current); back() }, kind = ButtonKind.PRIMARY, glyph = Glyph.CHECK,
                enabled = current.name.isNotEmpty() && draft.steps.isNotEmpty())
        }
    }
    picked?.let { i ->
        val step = draft.steps.getOrNull(i) ?: return@let
        FamilyDialog("${i + 1}. ${step.title()}", { picked = null },
            confirmButton = { FamilyButton("Remove", { picked = null; change(current.copy(steps = draft.steps.filterIndexed { j, _ -> j != i })) }, kind = ButtonKind.TEXT) },
            dismissButton = {
                Row {
                    if (i > 0) FamilyButton("Move up", {
                        picked = null
                        change(current.copy(steps = draft.steps.toMutableList().also { it.add(i - 1, it.removeAt(i)) }))
                    }, kind = ButtonKind.TEXT)
                    FamilyButton("Cancel", { picked = null }, kind = ButtonKind.TEXT)
                }
            }) {
            Text("Steps run in order. Remove this one or move it earlier.")
        }
    }
    if (deleting) FamilyDialog("Delete ${draft.name}?", { deleting = false },
        confirmButton = { FamilyButton("Delete", { deleting = false; actions.deleteScene(draft.id); back() }, kind = ButtonKind.TEXT) },
        dismissButton = { FamilyButton("Cancel", { deleting = false }, kind = ButtonKind.TEXT) }) {
        Text("The scene goes from this phone. Nothing changes on the PC.")
    }
}

internal const val MAX_STEPS = 20

/** The steps a scene can take; the PC's outputs, refresh rates and Launch buttons are read from what it reports now. */
@Composable
internal fun StepPage(ui: Ui, add: (Step) -> Unit, back: () -> Unit) {
    val state = (ui.link as? Link.Online)?.state
    var asking by rememberSaveable { mutableStateOf<String?>(null) }
    var value by rememberSaveable { mutableFloatStateOf(30f) }
    fun row(step: Step, summary: String? = null) = @Composable { place: RowPlace ->
        FamilyRow(place, step.title(), summary, leading = { EntryIcon(step.glyph()) }) { add(step) }
    }
    PageScaffold("Add a step", back) {
        FamilyGroup("PC", listOf(
            row(Step.Wake, "Skipped when the PC is already up"),
            row(Step.SignIn, "With the stored Windows password; skipped when signed in"),
            row(Step.Power(PowerAction.SLEEP)), row(Step.Power(PowerAction.RESTART)), row(Step.Power(PowerAction.SHUTDOWN)), row(Step.Power(PowerAction.LOCK)),
            row(Step.Power(PowerAction.SIGN_OUT)), row(Step.Power(PowerAction.SWITCH_USER)),
            { place -> FamilyRow(place, "Wait", "A pause before the next step", leading = { EntryIcon(Glyph.SCHEDULE) }) { value = 10f; asking = "wait" } },
        ))
        val sound = mutableListOf<@Composable (RowPlace) -> Unit>(
            { place -> FamilyRow(place, "Volume", "Set it to a level", leading = { EntryIcon(Glyph.VOLUME_UP) }) {
                value = (state?.sound?.volume ?: 30).toFloat(); asking = "volume" } },
            row(Step.Mute(true)), row(Step.Mute(false)),
            row(Step.Media(MediaAction.PLAY_PAUSE)), row(Step.Media(MediaAction.PLAY), "Waits up to 30 s for an app to offer its media"),
            row(Step.Media(MediaAction.NEXT)), row(Step.Media(MediaAction.PREVIOUS)),
            { place -> FamilyRow(place, "Raise the volume slowly", "From where it is, over two minutes, for an alarm", leading = { EntryIcon(Glyph.ARROW_UPWARD) }) {
                value = 40f; asking = "rise" } },
            row(Step.MicMute(true)), row(Step.MicMute(false)),
        )
        for (o in state?.sound?.outputs.orEmpty()) sound += row(Step.Output(o.id, o.name))
        FamilyGroup("Sound and media", sound)
        val display = mutableListOf(row(Step.Screen(false)), row(Step.Screen(true)), row(Step.NightLight(true)), row(Step.NightLight(false)),
            row(Step.Hdr(true)), row(Step.Hdr(false)))
        state?.display?.let { d -> for (hz in d.rates) display += row(Step.Refresh(hz), "At ${d.width} x ${d.height}") }
        FamilyGroup("Display", display)
        FamilyGroup("On the PC screen", listOf(
            { place -> FamilyRow(place, "Show a message", "In the corner of the PC's screen until closed", leading = { EntryIcon(Glyph.TEXT_SNIPPET) }) { asking = "message" } },
            { place -> FamilyRow(place, "Say aloud", "Through the PC's speakers, in a voice for the text's language", leading = { EntryIcon(Glyph.GRAPHIC_EQ) }) { asking = "say" } },
        ))
        FamilyGroup("Keyboard", listOf(
            { place -> FamilyRow(place, "Press keys", "A shortcut, such as Ctrl+T", leading = { EntryIcon(Glyph.KEYBOARD) }) { asking = "keys" } },
            { place -> FamilyRow(place, "Type text", "Into the app in front, in any language", leading = { EntryIcon(Glyph.TEXT_FIELDS) }) { asking = "type" } },
        ))
        val launch = state?.launch.orEmpty()
        if (launch.isNotEmpty()) FamilyGroup("Launch", launch.map { row(Step.Launch(it.id, it.name), it.kind.label) })
        if (state == null) Text("Outputs, refresh rates and Launch buttons show here while the PC is up.", Modifier.padding(horizontal = 16.dp),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (asking == "keys") { KeysStepPage({ add(it) }, { asking = null }); return }
    if (asking == "type" || asking == "message" || asking == "say") {
        val what = asking
        var text by remember { mutableStateOf(TextFieldValue("")) }
        val (title, hint) = when (what) {
            "type" -> "Type text" to "What to type; a new line is Enter"
            "message" -> "Show a message" to "What the PC shows"
            else -> "Say aloud" to "What the PC says"
        }
        val ok = if (what == "type") text.text.isNotEmpty() else text.text.isNotBlank() && text.text.length <= MAX_PC_TEXT
        FamilyDialog(title, { asking = null },
            confirmButton = { FamilyButton("Add", {
                asking = null
                add(when (what) { "type" -> Step.Type(text.text); "message" -> Step.Message(text.text.trim()); else -> Step.Say(text.text.trim()) })
            }, kind = ButtonKind.TEXT, enabled = ok) },
            dismissButton = { FamilyButton("Cancel", { asking = null }, kind = ButtonKind.TEXT) }) {
            FamilyTextField(text, { text = it }, hint)
        }
        return
    }
    asking?.let { what ->
        val (title, label) = when (what) { "volume" -> "Volume" to "Volume"; "rise" -> "Raise the volume slowly" to "Up to"; else -> "Wait" to "Seconds" }
        val percent = what != "wait"
        FamilyDialog(title, { asking = null },
            confirmButton = { FamilyButton("Add", {
                asking = null
                add(when (what) { "volume" -> Step.Volume(value.roundToInt()); "rise" -> Step.Rise(value.roundToInt(), 120); else -> Step.Wait(value.roundToInt()) })
            }, kind = ButtonKind.TEXT) },
            dismissButton = { FamilyButton("Cancel", { asking = null }, kind = ButtonKind.TEXT) }) {
            FamilyGroup(null, listOf(
                { place -> SliderRow(place, label, if (percent) "${value.roundToInt()} %" else "${value.roundToInt()} s", value,
                    { value = it }, range = if (percent) 0f..100f else 1f..120f) },
            ))
        }
    }
}

/** A shortcut for a scene's step, picked on its own page, as the keys need the room. */
@Composable
private fun KeysStepPage(add: (Step) -> Unit, back: () -> Unit) {
    var mods by rememberSaveable { androidx.compose.runtime.mutableIntStateOf(Input.CTRL) }
    var vk by rememberSaveable { androidx.compose.runtime.mutableIntStateOf(0) }
    androidx.activity.compose.BackHandler(onBack = back)
    PageScaffold("Press keys", back) {
        KeyPicker(mods, vk) { m, k -> mods = m; vk = k }
        Text(if (vk == 0) "Pick the key." else keyLabel(mods, vk), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleMedium)
        FamilyButton("Add", { add(Step.Keys(mods, vk)) }, Modifier.padding(horizontal = 16.dp), kind = ButtonKind.PRIMARY, glyph = Glyph.ADD, enabled = vk != 0)
    }
}

/** Action search (docs/IDEAS.md 75): every action and page by name; a tap runs it or opens it. */
@Composable
internal fun SearchPage(ui: Ui, actions: Actions, open: (String) -> Unit, back: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var asking by remember { mutableStateOf<Found?>(null) }
    val found = Search.find(query, Search.all(ui))
    val tap = { f: Found ->
        when (val go = f.go) {
            is Go.Open -> open(go.page)
            is Go.RunScene -> actions.runScene(go.scene)
            is Go.Run -> if (go.ask) asking = f else actions.runScene(Scene("search", f.title, listOf(go.step)))
        }
    }
    PageScaffold("Search", back) {
        FamilySearchField(query, { query = it }, "Mute, sleep, night light, a game", ImeAction.Search)
        if (found.isEmpty()) EmptyState(Glyph.SEARCH, "Nothing found", "No action or page is called that.")
        else FamilyGroup(null, found.map { f ->
            @Composable { place: RowPlace -> FamilyRow(place, f.title, f.detail, leading = { EntryIcon(f.glyph) }, enabled = ui.sceneRun == null || f.go is Go.Open) { tap(f) } }
        })
    }
    asking?.let { f ->
        FamilyDialog(if (f.title == "Restart" || f.title == "Shut down") "${f.title} the PC?" else "${f.title}?", { asking = null },
            confirmButton = { FamilyButton(f.title, { asking = null; actions.runScene(Scene("search", f.title, listOf((f.go as Go.Run).step))) }, kind = ButtonKind.TEXT) },
            dismissButton = { FamilyButton("Cancel", { asking = null }, kind = ButtonKind.TEXT) }) {
            Text("Open apps close without saving.")
        }
    }
}

internal fun hhmm(at: At): String = "%02d:%02d".format(at.hour, at.minute)

private val dayLetters = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

/** When the scene runs by itself (docs/IDEAS.md 71); it runs with PC closed and a notification says how it went. */
@Composable
internal fun SceneTimePage(draft: Scene, change: (Scene) -> Unit, now: () -> Long, back: () -> Unit) {
    var picking by remember { mutableStateOf(false) }
    val at = draft.at
    val context = androidx.compose.ui.platform.LocalContext.current
    PageScaffold("Schedule", back) {
        FamilyGroup(null, listOf(
            { place -> SwitchRow(place, "Run by itself", "With PC closed; a notification says how it went", at != null) {
                change(draft.copy(at = if (it) At(7, 30, (1..5).toSet()) else null)) } },
        ))
        if (at != null) {
            FamilyGroup(null, listOf(
                { place -> FamilyRow(place, "Time", hhmm(at), leading = { EntryIcon(Glyph.SCHEDULE) }) { picking = true } },
            ))
            GroupTitle("Days")
            androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((i, d) in dayLetters.withIndex()) {
                    val day = i + 1
                    FamilyChip(d, day in at.days, { change(draft.copy(at = at.copy(days = if (day in at.days) at.days - day else at.days + day))) })
                }
            }
            val next = at.next(java.time.Instant.ofEpochSecond(now()).atZone(java.time.ZoneId.systemDefault()))
            Text("${at.days()}. Next: ${next.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH)} at ${hhmm(at)}." +
                (if (at.days.isEmpty()) " Then the schedule turns off." else "") + " Save the scene to set it.",
                Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (picking && at != null) FamilyTimePickerDialog(at.hour, at.minute, android.text.format.DateFormat.is24HourFormat(context), { picking = false }) { h, m ->
        change(draft.copy(at = at.copy(hour = h, minute = m))); picking = false
    }
}

/** Writes the scene to an NFC tag while the page is open (docs/IDEAS.md 72). */
@Composable
internal fun SceneNfcPage(scene: Scene, ui: Ui, actions: Actions, back: () -> Unit) {
    androidx.compose.runtime.DisposableEffect(scene.id) { actions.writeTag(scene); onDispose { actions.stopTag() } }
    PageScaffold("NFC tag", back) {
        when (val t = ui.tag) {
            TagWrite.Off, TagWrite.Waiting -> HeroCard(container = Surfaces.card) {
                Text("Hold a tag to the back of the phone", style = MaterialTheme.typography.titleLarge)
                Text("Any writable NFC sticker or card. Touching it later opens PC and runs ${scene.name}.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TagWrite.Written -> {
                val good = Status.good()
                HeroCard(container = good.paper) {
                    Text("Written", color = good.ink, style = MaterialTheme.typography.titleLarge)
                    Text("Touch the tag with this phone to run ${scene.name}.", color = good.ink, style = MaterialTheme.typography.bodyMedium)
                }
                FamilyButton("Write another tag", { actions.writeTag(scene) }, kind = ButtonKind.TONAL, glyph = Glyph.SENSORS)
            }
            is TagWrite.Failed -> {
                val bad = Status.bad()
                HeroCard(container = bad.paper) {
                    Text(t.message, color = bad.ink, style = MaterialTheme.typography.titleMedium)
                    FamilyButton("Try again", { actions.writeTag(scene) }, Modifier.padding(top = 8.dp), kind = ButtonKind.TONAL, glyph = Glyph.REFRESH)
                }
            }
        }
        Text("The tag holds only the scene's number; the scene stays on this phone, so another phone touching it does nothing.",
            Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Home and away (docs/IDEAS.md 70): the scene runs by itself as the phone joins home Wi-Fi or leaves it. */
@Composable
internal fun SceneWhenPage(draft: Scene, change: (Scene) -> Unit, back: () -> Unit) {
    val options = listOf<Trigger?>(null) + Trigger.entries
    ChoicePage("Home and away", options.map { it?.label ?: "Off" }, options.indexOf(draft.trigger), back,
        footer = "Coming home runs as the phone joins home Wi-Fi. Leaving runs within about 15 minutes of losing it. " +
            "Both run with PC closed; a notification says how it went. Save the scene to set it.") {
        change(draft.copy(trigger = options[it]))
        back()
    }
}
