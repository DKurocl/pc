package ua.olex.pc

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import ua.olex.family.*

/** The whole app: one root page (Pair or Home) and the pages under it. The same composable is the activity's and the gallery's. */
@Composable
fun PcApp(ui: Ui, actions: Actions, messages: Messages, modifier: Modifier = Modifier, now: () -> Long = { System.currentTimeMillis() / 1000 }) {
    var page by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(ui.listenRequest) {
        if (ui.listenRequest > 0) page = "listen"
    }
    LaunchedEffect(ui.clips.shared, ui.clips.serial) {
        if (ui.clips.shared && ui.paired != null) {
            page = "clipboard"
            actions.clips?.opened()
        }
    }
    val shown = when {
        ui.pending != null -> "confirm"
        ui.paired == null && page != "licences" -> null
        else -> page
    }
    // The scene being edited, kept while its step picker is open and across a rotation.
    var draft by rememberSaveable(stateSaver = androidx.compose.runtime.saveable.Saver<Scene?, String>(
        { Scenes.encode(listOfNotNull(it)) }, { Scenes.decode(it).firstOrNull() })) { mutableStateOf(null) }
    // The schedule's time being edited; -1 adds one.
    var rule by rememberSaveable { androidx.compose.runtime.mutableIntStateOf(-1) }
    var monitorId by rememberSaveable { mutableStateOf("") }
    var selectedWindow by rememberSaveable { mutableStateOf("") }
    WatchWindows(ui, actions, shown)
    var processId by rememberSaveable { mutableStateOf("") }
    val selectProcess = { id: String -> processId = id; page = "process" }
    val parent = { k: String? -> when (k) {
        "process" -> "processes"
        "process-review" -> "process"
        "monitor-input" -> "monitors"
        "wake-other", "transfer" -> "settings"
        "window" -> "windows"
        "licences" -> if (ui.paired != null) "settings" else null
        "launch-add" -> "launch"; "relay-address", "logon-password" -> "settings"; "scene" -> "scenes"; "plan", "power-schedule", "power-quiet", "power-history" -> "power"; "power-rule" -> "power-schedule"
        "power-wake" -> "power-history"; "hotkey-add" -> "hotkeys"; "mic-input" -> "mic"; "scene-step", "scene-time", "scene-nfc", "scene-when" -> "scene"
        else -> null
    } }
    val depth = { k: String? -> when (k) {
        "process" -> 2
        "process-review" -> 3
        "monitor-input" -> 2
        "wake-other", "transfer" -> 2
        "window" -> 2
        null -> 0; "licences" -> if (ui.paired != null) 2 else 1; "launch-add", "relay-address", "logon-password", "scene", "plan", "power-schedule", "power-quiet", "power-history", "hotkey-add", "mic-input" -> 2
        "scene-step", "scene-time", "scene-nfc", "scene-when", "power-rule", "power-wake" -> 3
        else -> 1
    } }
    val back = { if (ui.pending != null) actions.cancelPair() else page = parent(page) }
    val edit = { s: Scene? -> draft = s ?: Scene(Scenes.newId(), "", emptyList()); page = "scene" }
    Box(modifier.fillMaxSize()) {
        PageHost(shown, parent, depth, back) { key ->
            when (key) {
                "scenes" -> ScenesPage(ui, edit, back)
                "scene" -> draft?.let { d -> SceneEditPage(d, { draft = it }, ui, actions, { page = it }, back) }
                "scene-time" -> draft?.let { d -> SceneTimePage(d, { draft = it }, now, back) }
                "scene-nfc" -> draft?.let { d -> SceneNfcPage(d, ui, actions, back) }
                "scene-when" -> draft?.let { d -> SceneWhenPage(d, { draft = it }, back) }
                "scene-step" -> draft?.let { d -> StepPage(ui, { draft = d.copy(steps = d.steps + it); back() }, back) }
                "search" -> SearchPage(ui, actions, { page = it }, back)
                "power" -> PowerPage(ui, actions, { page = it }, back)
                "plan" -> PlanPage(ui, actions, back)
                "power-schedule" -> SchedulePage(ui, { page = it }, { rule = it }, back)
                "power-rule" -> RulePage(ui, actions, rule, back)
                "power-quiet" -> QuietPage(ui, actions, back)
                "power-history" -> HistoryPage(ui, actions, { page = it }, now, back)
                "power-wake" -> WakeDevicesPage(ui, actions, back)
                "confirm" -> ui.pending?.let { ConfirmPage(it, ui, actions, back) }
                "timer" -> TimerPage(actions, now, back)
                "output" -> OutputPage(ui, actions, back)
                "mic" -> MicPage(ui, actions, { page = it }, back)
                "mic-input" -> MicInputPage(ui, actions, back)
                "night-limit" -> NightLimitPage(ui, actions, back)
                "night-schedule" -> NightSchedulePage(ui, actions, back)
                "listen" -> ListenPage(ui, back)
                "pc-screen" -> PcScreenPage(ui, actions, now, back)
                "media-sleep" -> MediaSleepPage(ui, actions, back)
                "monitors" -> MonitorPage(ui, actions, { monitorId = it; page = "monitor-input" }, back)
                "monitor-input" -> MonitorInputPage(ui, actions, monitorId, back)
                "mirror" -> MirrorPage(ui, actions, shown == "mirror", back)
                "color" -> ColorPage(ui, actions, back)
                "wallpaper" -> WallpaperPage(ui, back)
                "refresh" -> RefreshPage(ui, actions, back)
                "modes" -> ModesPage(ui, actions, back)
                "games" -> GamesPage(ui, back)
                "game-tools" -> GameToolsPage(ui, back)
                "processes" -> ProcessesPage(ui, actions, back, null, selectProcess)
                "process" -> ProcessesPage(ui, actions, back, processId, selectProcess, review = { page = "process-review" })
                "process-review" -> ProcessesPage(ui, actions, back, processId, selectProcess, cleanup = true)
                "touchpad" -> TouchpadPage(ui, actions, back)
                "keyboard" -> KeyboardPage(ui, actions, back)
                "hotkeys" -> HotkeysPage(ui, actions, { page = it }, back)
                "hotkey-add" -> HotkeyAddPage(ui, actions, back)
                "deck" -> DeckPage(ui, actions, { page = it }, back)
                "presenter" -> PresenterPage(ui, actions, back)
                "windows", "window" -> WindowsPage(ui, actions, selectedWindow.takeIf { key == "window" },
                    { selectedWindow = it; page = "window" }, back)
                "apps" -> AppsPage(ui, actions, back)
                "startup" -> WindowsListPage(WindowsList.STARTUP, ui, actions, back)
                "services" -> WindowsListPage(WindowsList.SERVICES, ui, actions, back)
                "tasks" -> WindowsListPage(WindowsList.TASKS, ui, actions, back)
                "open-now" -> OpenNowPage(ui, actions, back)
                "studio-discord" -> StudioPage(StudioApp.DISCORD, ui, actions, back)
                "studio-obs" -> StudioPage(StudioApp.OBS, ui, actions, back)
                "studio-qbt" -> StudioPage(StudioApp.QBT, ui, actions, back)
                "launch" -> LaunchPage(ui, actions, { page = "launch-add" }, back)
                "launch-add" -> LaunchAddPage(ui, actions, back)
                "recap", "network", "selfTest", "maintenance", "audit", "desk", "omni", "dashboard", "couch", "away" -> DeskPage(key, ui, actions, back)
                "cleanup", "backup" -> StoragePage(ui, actions, key == "backup", back)
                "files" -> FilesPage(ui, back)
                "clipboard" -> ClipboardPage(ui, actions, back)
                "repairs" -> RepairsPage(ui, actions, back)
                "devices" -> DevicesPage(ui, actions, back)
                "health" -> HealthPage(ui, actions, back)
                "privacy" -> WindowsReportPage(WindowsReport.PRIVACY, ui, back)
                "updates" -> WindowsReportPage(WindowsReport.UPDATES, ui, back, actions)
                "journal" -> WindowsReportPage(WindowsReport.JOURNAL, ui, back)
                "info" -> InfoPage(ui, actions, back)
                "wake-other" -> WakeDevicePage(actions, back)
                "transfer" -> SettingsFilePage(ui, actions, back)
                "settings" -> SettingsPage(ui, actions, { page = it }, back)
                "relay-address" -> ui.relay?.let { RelayAddressPage(it, actions, back) }
                "logon-password" -> LogonPasswordPage(ui, actions, back)
                "licences" -> LicencesPage(back)
                else -> if (ui.paired == null) PairPage(actions, { page = "licences" }) else HomePage(ui, actions, messages, now, top = shown == null, edit) { page = it }
            }
        }
        MessageHost(messages)
    }
}

// ---- Pairing ----

@Composable
private fun PairPage(actions: Actions, licences: () -> Unit) {
    PageScaffold("PC", null, actions = { HeaderAction(Glyph.INFO, "Licences", licences) }) {
        EmptyState(Glyph.COMPUTER, "Pair with your PC",
            "On the PC, open PC Agent in the tray, choose Pair a phone and scan the code it shows.",
            action = "Scan the code", onAction = actions::scan)
    }
}

@Composable
private fun ConfirmPage(code: PairCode, ui: Ui, actions: Actions, back: () -> Unit) {
    PageScaffold("Pair", back) {
        HeroCard {
            Text("Pair with ${code.name}?", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
            Text("This phone will be able to wake, sleep, restart and shut down this PC, and control its sound and media.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        FamilyGroup("Check on the PC", listOf(
            { place -> FamilyRow(place, "Home network", code.home?.let { "$it:${code.port}" } ?: "Not connected") },
            { place -> FamilyRow(place, "Tailscale", code.tailscale ?: "Not on this PC") },
            { place -> FamilyRow(place, "Certificate", code.fingerprint.take(16).chunked(4).joinToString(" ")) },
        ))
        if (ui.pairError != null) {
            val bad = Status.bad()
            HeroCard(container = bad.paper) { Text(ui.pairError, color = bad.ink, style = MaterialTheme.typography.bodyMedium) }
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            FamilyButton("Cancel", back, kind = ButtonKind.TEXT)
            FamilyButton("Pair", actions::pair, kind = ButtonKind.PRIMARY, glyph = Glyph.LINK, busy = ui.pairing)
        }
    }
}

// ---- Home ----

private fun clock(unix: Long): String =
    DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).format(Instant.ofEpochSecond(unix).atZone(ZoneId.systemDefault()))

internal fun left(seconds: Long): String {
    val m = ((seconds + 59) / 60).coerceAtLeast(0)
    return when {
        m < 1 -> "Now"
        m < 60 -> "In $m min"
        m % 60 == 0L -> "In ${m / 60} h"
        else -> "In ${m / 60} h ${m % 60} min"
    }
}

@Composable
private fun HomePage(ui: Ui, actions: Actions, messages: Messages, now: () -> Long, top: Boolean, edit: (Scene?) -> Unit, open: (String) -> Unit) {
    val paired = ui.paired ?: return
    val state = (ui.link as? Link.Online)?.state
    var tab by rememberSaveable { mutableIntStateOf(0) }
    // Each tab keeps its own scroll while the others show, and when a page opened from it comes back.
    val scrolls = Tab.entries.map { rememberKeptScroll() }
    androidx.activity.compose.BackHandler(enabled = top && tab != 0) { tab = 0 }
    run {
        PageScaffold(if (tab == 0) state?.name ?: paired.name else Tab.entries[tab].label, null,
            actions = {
                HeaderAction(Glyph.SEARCH, "Search", { open("search") })
                HeaderAction(Glyph.SETTINGS, "Settings", { open("settings") })
            },
            bottomBar = { FamilyNavBar(Tab.items, tab, { tab = it }) }, scrollState = scrolls[tab]) {
            val tabShown = Tab.entries[tab]
            // Away from Home the status shows only when it stops the tab working: the PC is off or nobody is signed in.
            if (tabShown == Tab.HOME || state == null || (!state.signedIn && tabShown != Tab.SYSTEM)) StatusCard(ui, actions)
            if (state != null && !state.signedIn && (tabShown == Tab.CONTROL || tabShown == Tab.SCREEN)) FamilyGroup(null, listOf(
                { place -> FamilyRow(place, "Sign in on the PC", "Sound, media, the display, mouse and keyboard belong to the signed-in user",
                    leading = { EntryIcon(Glyph.PERSON) }) },
            ))
            if (state != null) when (tabShown) {
                Tab.HOME -> {
                    if (!state.wake.ready && state.wake.missing.isNotEmpty()) {
                        val warn = Status.warn()
                        HeroCard(container = warn.paper) {
                            Text("Wake is not set up on the PC", color = warn.ink, style = MaterialTheme.typography.titleMedium)
                            for (line in state.wake.missing) Text(line, color = warn.ink, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    HomeUpdateWarning(state, actions, now)
                    PowerGroup(state, actions, open)
                    TimerGroup(state.timer, actions, now, open)
                }
                Tab.CONTROL -> if (state.signedIn) {
                    MediaGroup(state, ui, actions)
                    SoundGroup(state, actions, open)
                    FamilyGroup("Mouse and keyboard", listOf(
                        { place -> FamilyRow(place, "Touchpad", "Move, click and scroll on the PC", leading = { EntryIcon(Glyph.MOUSE) }) { open("touchpad") } },
                        { place -> FamilyRow(place, "Keyboard", "Type in any language, plus the keys a phone lacks", leading = { EntryIcon(Glyph.KEYBOARD) }) { open("keyboard") } },
                        { place -> FamilyRow(place, "Shortcuts", "For the app in front, and your own", leading = { EntryIcon(Glyph.ADS_CLICK) }) { open("hotkeys") } },
                        { place -> FamilyRow(place, "Deck", "Scenes and your shortcuts as big buttons", leading = { EntryIcon(Glyph.APPS) }) { open("deck") } },
                        { place -> FamilyRow(place, "Presenter", "Turn slides, with the volume keys too", leading = { EntryIcon(Glyph.ARROW_FORWARD) }) { open("presenter") } },
                    ))
                }
                Tab.SCREEN -> DisplayGroup(state, actions, open)
                Tab.APPS -> LaunchGroup(state, actions, open)
                Tab.SYSTEM -> MonitorGroup(state, open)
            }
            if (tabShown == Tab.SYSTEM) FamilyGroup(null, listOf(
                { place -> FamilyRow(place, "Storage cleanup", "Large folders, temporary files and Recycle Bin", leading = { EntryIcon(Glyph.DELETE) }) { open("cleanup") } },
                { place -> FamilyRow(place, "Daily backup", "Copy a folder to another drive", leading = { EntryIcon(Glyph.STORAGE) }) { open("backup") } },
                { place -> FamilyRow(place, "Windows repairs", repairIssue(state) ?: "Explorer, audio, DNS, disks and updates", leading = { EntryIcon(Glyph.SETTINGS) }) { open("repairs") } },
                { place -> FamilyRow(place, "PC devices", devicesIssue(state) ?: "Bluetooth, UPS, printers and displays", leading = { EntryIcon(Glyph.BLUETOOTH) }) { open("devices") } },
                { place -> FamilyRow(place, "Files", "Drives, downloads, screenshots and videos", leading = { EntryIcon(Glyph.STORAGE) }) { open("files") } },
                { place -> FamilyRow(place, "Clipboard", "Copy text between the PC and phone", leading = { EntryIcon(Glyph.CONTENT_PASTE) }) { open("clipboard") } },
            ))
            if (tabShown == Tab.SYSTEM) FamilyGroup("Desktop", deskPages.map { (id, label) ->
                @Composable { row: RowPlace -> FamilyRow(row, label, null, leading = { EntryIcon(Glyph.GRID_VIEW) }) { open(id) } }
            })
            // Scenes show even when the PC is off: most start with Wake.
            if (tabShown == Tab.HOME && ui.link !is Link.Refused) ScenesGroup(ui, actions, open, edit)
        }
    }
}

/** The bottom bar's tabs (docs/IDEAS.md navigation): each groups what the phone does with one side of the PC. */
private enum class Tab(val label: String, val icon: String) {
    HOME("Home", "home"), CONTROL("Control", "play_circle"), SCREEN("Screen", "tv"), APPS("Apps", "apps"), SYSTEM("System", "computer");

    companion object {
        val items = entries.map { NavItem(it.label, it.icon) }
    }
}

@Composable
private fun StatusCard(ui: Ui, actions: Actions) {
    when (val link = ui.link) {
        Link.Checking -> HeroCard(container = Surfaces.card) {
            Text("Checking", style = MaterialTheme.typography.titleLarge)
            Text("Looking for the paired PC.", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        is Link.Online -> {
            val good = Status.good()
            val logon = link.state.logon
            val locked = logon.screen == LogonScreen.LOCKED
            HeroCard(container = good.paper) {
                Text(when (link.via) {
                    Via.HOME -> "Online at home"
                    Via.TAILSCALE -> "Online through Tailscale"
                    Via.RELAY -> "Online through PC Relay"
                }, color = good.ink, style = MaterialTheme.typography.titleLarge)
                Text(when {
                    locked -> "Locked"
                    link.state.signedIn -> "Someone is signed in"
                    else -> "At the sign-in screen"
                }, color = good.ink, style = MaterialTheme.typography.bodyMedium)
                if (logon.screen != null) {
                    if (logon.account != null) {
                        FamilyButton(if (locked) "Unlock" else "Sign in", actions::signIn, Modifier.padding(top = 8.dp), kind = ButtonKind.PRIMARY,
                            glyph = if (locked) Glyph.LOCK_OPEN else Glyph.VPN_KEY, busy = ui.signingIn)
                    } else {
                        Text("Store the Windows password in Settings to ${if (locked) "unlock" else "sign in"} from here.", color = good.ink,
                            style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        Link.Asleep -> {
            val warn = Status.warn()
            HeroCard(container = warn.paper) {
                Text("Asleep or off", color = warn.ink, style = MaterialTheme.typography.titleLarge)
                val waking = ui.waking
                Text(when {
                    waking != null -> "Waking the PC, $waking s"
                    ui.atHome -> "Wake it from here."
                    ui.relay != null -> "Wake it through ${ui.relay.name} at home."
                    else -> "Wake works only at home, where the PC's network can hear it."
                }, color = warn.ink, style = MaterialTheme.typography.bodyMedium)
                val canWake = ui.atHome || ui.relay != null
                FamilyButton(if (canWake) "Wake" else "Only at home", actions::wake, Modifier.padding(top = 8.dp), kind = ButtonKind.PRIMARY,
                    glyph = Glyph.POWER_SETTINGS_NEW, enabled = canWake, busy = waking != null)
            }
        }
        Link.AwayUp -> {
            val good = Status.good()
            HeroCard(container = good.paper) {
                Text("Awake at home", color = good.ink, style = MaterialTheme.typography.titleLarge)
                Text(if (ui.relay?.ready == true) "PC Relay sees the PC. Retrying control."
                    else "For control, update PC Relay and open PC once on home Wi-Fi.", color = good.ink,
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
        Link.Refused -> {
            val bad = Status.bad()
            HeroCard(container = bad.paper) {
                Text("Not paired any more", color = bad.ink, style = MaterialTheme.typography.titleLarge)
                Text("The PC forgot this phone. Pair again to control it.", color = bad.ink, style = MaterialTheme.typography.bodyMedium)
                FamilyButton("Pair", actions::scan, Modifier.padding(top = 8.dp), kind = ButtonKind.PRIMARY, glyph = Glyph.QR_CODE)
            }
        }
    }
}

@Composable
private fun PowerGroup(state: PcState, actions: Actions, open: (String) -> Unit) {
    var asking by remember { mutableStateOf<PowerAction?>(null) }
    val awake = state.power.awakeUntil
    val quiet = state.power.quiet
    FamilyGroup(null, listOfNotNull(
        awake?.let { { place: RowPlace -> FamilyRow(place, "Kept awake until ${clock(it)}", "Tap to let it sleep as Windows is set to",
            leading = { EntryIcon(Glyph.SUNNY) }) { actions.keepAwake(0) } } },
        quiet?.let { { place: RowPlace -> FamilyRow(place, it.line(), "Watching", leading = { EntryIcon(Glyph.BEDTIME) }) { open("power-quiet") } } },
    ))
    FamilyGroup("Power", listOf(
        { place -> FamilyRow(place, "Sleep", null, leading = { EntryIcon(Glyph.BEDTIME) }) { actions.power(PowerAction.SLEEP) } },
        { place -> FamilyRow(place, "Restart", null, leading = { EntryIcon(Glyph.REFRESH) }) { asking = PowerAction.RESTART } },
        { place -> FamilyRow(place, "Shut down", null, leading = { EntryIcon(Glyph.POWER_SETTINGS_NEW) }) { asking = PowerAction.SHUTDOWN } },
        { place -> FamilyRow(place, "Lock", if (state.signedIn) null else "Sign in on the PC", enabled = state.signedIn,
            leading = { EntryIcon(Glyph.LOCK) }) { actions.power(PowerAction.LOCK) } },
        { place -> FamilyRow(place, "More", "Keep awake, schedule, power plan, sign out, UEFI", leading = { EntryIcon(Glyph.MORE_HORIZ) }) { open("power") } },
    ))
    asking?.let { a ->
        val verb = if (a == PowerAction.RESTART) "Restart" else "Shut down"
        FamilyDialog("$verb the PC?", { asking = null },
            confirmButton = { FamilyButton(verb, { asking = null; actions.power(a) }, kind = ButtonKind.TEXT) },
            dismissButton = { FamilyButton("Cancel", { asking = null }, kind = ButtonKind.TEXT) }) {
            Text("Open apps close without saving.")
        }
    }
}

@Composable
private fun TimerGroup(timer: Timer?, actions: Actions, now: () -> Long, open: (String) -> Unit) {
    if (timer == null) {
        FamilyGroup("Timer", listOf(
            { place -> FamilyRow(place, "Set a timer", "Sleep, shut down or restart later", leading = { EntryIcon(Glyph.TIMER) }) { open("timer") } },
        ))
        return
    }
    // The time left is shown in minutes: one look a minute is enough, and nothing runs when there is no timer.
    var t by remember { mutableLongStateOf(now()) }
    LaunchedEffect(timer) { while (true) { t = now(); delay(30_000) } }
    FamilyGroup("Timer", listOf(
        { place -> FamilyRow(place, "${timer.action.doing} at ${clock(timer.dueUnix)}", left(timer.dueUnix - t), leading = { EntryIcon(Glyph.TIMER) }) },
    ))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
        FamilyButton("Cancel", actions::cancelTimer, kind = ButtonKind.OUTLINED)
        FamilyButton("+15 min", actions::extendTimer, kind = ButtonKind.TONAL, glyph = Glyph.ADD)
    }
}

@Composable
private fun SoundGroup(state: PcState, actions: Actions, open: (String) -> Unit) {
    val sound = state.sound
    if (sound == null || !state.signedIn) {
        FamilyGroup("Sound, media and display", listOf(
            { place -> FamilyRow(place, "Sign in on the PC", "Sound, media, the display, mouse and keyboard belong to the signed-in user", leading = { EntryIcon(Glyph.PERSON) }) },
        ))
        return
    }
    // The slider follows the finger; the PC's own changes move it when the finger is off it.
    var dragging by remember { mutableStateOf(false) }
    var value by remember { mutableFloatStateOf(sound.volume.toFloat()) }
    if (!dragging && value.toInt() != sound.volume) value = sound.volume.toFloat()
    val output = sound.outputs.firstOrNull { it.isDefault }
    FamilyGroup("Sound", listOf(
        { place -> SliderRow(place, "Volume", "${value.toInt()} %", value, { dragging = true; value = it; actions.volume(it.toInt()) },
            range = 0f..100f, onChangeFinished = { dragging = false }) },
        { place -> SwitchRow(place, "Mute", null, sound.muted) { actions.mute(it) } },
        { place -> FamilyRow(place, "Output", output?.name ?: "No output", leading = { EntryIcon(Glyph.SPEAKER) },
            enabled = sound.outputs.isNotEmpty()) { open("output") } },
        { place -> FamilyRow(place, "Listen on the phone", when {
            ListenService.status.active -> "Listening"
            !agentAtLeast(state.version, AUDIO_AGENT) -> "Needs PC Agent $AUDIO_AGENT"
            else -> "Play the PC's audio here"
        }, leading = { EntryIcon(Glyph.HEADPHONES) }) { open("listen") } },
        { place -> FamilyRow(place, "App volumes", appsLine(sound.apps), leading = { EntryIcon(Glyph.EQUALIZER) }) { open("apps") } },
        { place -> FamilyRow(place, "Microphone", sound.mic?.let { m -> (if (m.muted) "Muted, " else "") + (m.inputs.firstOrNull { it.isDefault }?.name ?: "${m.volume} %") } ?: "None",
            leading = { EntryIcon(Glyph.MIC) }) { open("mic") } },
        { place -> FamilyRow(place, "Night volume limit", state.nightLimit?.let { "${dayTime(it.from)} to ${dayTime(it.to)}, at most ${it.max} %" } ?: "Off",
            leading = { EntryIcon(Glyph.BEDTIME) }) { open("night-limit") } },
        { place -> FamilyRow(place, "Media sleep timer", state.mediaSleep?.let { "Pauses in ${((it - System.currentTimeMillis() / 1000) / 60).coerceAtLeast(0) + 1} min" } ?: "Off",
            leading = { EntryIcon(Glyph.TIMER) }) { open("media-sleep") } },
        { place -> FamilyRow(place, "Save the sound as a scene", "Output, volume and microphone, to come back to with one tap",
            leading = { EntryIcon(Glyph.ADD) }) { actions.saveSoundScene() } },
        { place -> FamilyRow(place, "On the PC screen", state.reminders.size.let { n -> if (n == 0) "Show a message, say it aloud, a reminder or a countdown"
            else "$n waiting, next at ${timeOf(state.reminders.minOf { it.atUnix })}" }, leading = { EntryIcon(Glyph.TEXT_SNIPPET) }) { open("pc-screen") } },
    ))
}

private fun appsLine(apps: List<AppVolume>) = when (apps.size) {
    0 -> "No app plays sound now"
    1 -> apps[0].name
    2 -> "${apps[0].name} and ${apps[1].name}"
    else -> "${apps[0].name}, ${apps[1].name} and ${apps.size - 2} more"
}

@Composable
private fun MediaGroup(state: PcState, ui: Ui, actions: Actions) {
    val media = state.media ?: return
    if (!state.signedIn) return
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    val session = media.sessions.firstOrNull { it.id == picked } ?: media.sessions.firstOrNull { it.id == media.current } ?: media.sessions.firstOrNull()
    GroupTitle("Media")
    if (media.sessions.size > 1) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (s in media.sessions) FamilyChip(s.app, s.id == session?.id, { picked = s.id }, glyph = Glyph.MUSIC_NOTE)
        }
    }
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(UiTokens.outerCorner), color = Surfaces.card) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (session == null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Cover(null)
                    Text("Nothing playing", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                return@Column
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.semantics(mergeDescendants = true) {}) {
                Cover(session.art?.let { ui.art[it] })
                Column(Modifier.weight(1f)) {
                    Text(session.title.ifEmpty { session.app }, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val by = listOf(session.artist, session.app).filter { it.isNotEmpty() }.distinct().joinToString(" \u00b7 ")
                    Text(by, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            if (session.canSeek) SeekBar(session, actions)
            MediaTransport(session.playing,
                { actions.media(MediaAction.PREVIOUS, session.id) }, { actions.media(MediaAction.PLAY_PAUSE, session.id) }, { actions.media(MediaAction.NEXT, session.id) },
                canPrevious = session.canPrevious, canPlayPause = session.canPlayPause, canNext = session.canNext)
        }
    }
}

@Composable
private fun Cover(art: androidx.compose.ui.graphics.ImageBitmap?) {
    val shape = RoundedCornerShape(16.dp)
    if (art != null) Image(art, null, Modifier.size(72.dp).clip(shape), contentScale = ContentScale.Crop)
    else Box(Modifier.size(72.dp).clip(shape).background(Surfaces.control), contentAlignment = Alignment.Center) {
        Symbol(Glyph.MUSIC_NOTE, size = 32.dp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun DisplayGroup(state: PcState, actions: Actions, open: (String) -> Unit) {
    val d = state.display ?: return
    if (!state.signedIn) return
    val rows = ArrayList<@Composable (RowPlace) -> Unit>()
    rows += { place -> SwitchRow(place, "Screen", if (d.screenOn) d.monitor else "${d.monitor} is in standby", d.screenOn) { actions.screen(it) } }
    d.hdr?.let { on -> rows += { place -> SwitchRow(place, "HDR", null, on) { actions.hdr(it) } } }
    rows += { place -> FamilyRow(place, "Refresh rate", "${d.refresh} Hz at ${d.width} x ${d.height}", leading = { EntryIcon(Glyph.SPEED) },
        enabled = d.rates.size > 1) { open("refresh") } }
    d.nightLight?.let { on -> rows += { place -> SwitchRow(place, "Night light", null, on) { actions.nightLight(it) } } }
    if (d.nightLight != null || state.nightSchedule != null) rows += { place ->
        FamilyRow(place, "Night light schedule", if (!agentAtLeast(state.version, NIGHT_AGENT)) "Needs PC Agent $NIGHT_AGENT"
            else state.nightSchedule?.let { "${dayTime(it.from)} to ${dayTime(it.to)}" } ?: "Off",
            leading = { EntryIcon(Glyph.SCHEDULE) }) { open("night-schedule") }
    }
    rows += { place -> FamilyRow(place, "Monitors", monitorRequirement(state) ?: "Brightness, contrast, video input and sleep",
        leading = { EntryIcon(Glyph.TV) }) { open("monitors") } }
    rows += { place -> FamilyRow(place, "Mirror", "View a screen or window, click and save screenshots",
        leading = { EntryIcon(Glyph.TV) }) { open("mirror") } }
    rows += { place -> FamilyRow(place, "Display modes", "Resolution, rotation, scale and projection",
        leading = { EntryIcon(Glyph.TV) }) { open("modes") } }
    rows += { place -> FamilyRow(place, "Color and sync", "Color profile, G-Sync and V-Sync",
        leading = { EntryIcon(Glyph.GRAPHIC_EQ) }) { open("color") } }
    rows += { place -> FamilyRow(place, "Wallpaper", wallpaperIssue(state) ?: "Choose a photo from this phone",
        leading = { EntryIcon(Glyph.IMAGE) }) { open("wallpaper") } }
    FamilyGroup("Display", rows)
}

// ---- More power (M11a) ----

private val awakeChips = listOf(60, 180, 480)

@Composable
private fun PowerPage(ui: Ui, actions: Actions, open: (String) -> Unit, back: () -> Unit) {
    val state = (ui.link as? Link.Online)?.state
    var asking by remember { mutableStateOf<PowerAction?>(null) }
    PageScaffold("Power", back) {
        if (state == null) { EmptyState(Glyph.POWER_SETTINGS_NEW, "The PC is not answering", "These work while the PC is up."); return@PageScaffold }
        val p = state.power
        GroupTitle("Keep awake")
        Text(p.awakeUntil?.let { "Awake until ${clock(it)}. Windows' own sleep timer waits till then." } ?: "Windows sleeps as it is set to.",
            Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FamilyChip("Off", p.awakeUntil == null, { actions.keepAwake(0) })
            for (m in awakeChips) FamilyChip("${m / 60} h", false, { actions.keepAwake(m) }, glyph = Glyph.SUNNY)
        }
        if (p.plans.isNotEmpty()) FamilyGroup("Power plan", listOf(
            { place -> FamilyRow(place, p.plans.firstOrNull { it.id == p.plan }?.name ?: "Unknown", "${p.plans.size} plans on the PC",
                leading = { EntryIcon(Glyph.SPEED) }) { open("plan") } },
        ))
        FamilyGroup("Session", listOf(
            { place -> FamilyRow(place, "Sign out", if (state.signedIn) "Open apps close" else "Nobody is signed in", enabled = state.signedIn,
                leading = { EntryIcon(Glyph.PERSON) }) { asking = PowerAction.SIGN_OUT } },
            { place -> FamilyRow(place, "Switch user", if (state.signedIn) "Apps keep running; Windows shows its sign-in screen" else "Nobody is signed in",
                enabled = state.signedIn, leading = { EntryIcon(Glyph.GROUP) }) { actions.power(PowerAction.SWITCH_USER) } },
        ))
        FamilyGroup("By itself", listOf(
            { place -> FamilyRow(place, "Schedule", scheduleLine(p.schedule), leading = { EntryIcon(Glyph.SCHEDULE) }) { open("power-schedule") } },
            { place -> FamilyRow(place, "When it goes quiet", p.quiet?.line() ?: "After downloads, work, or when nobody uses it",
                leading = { EntryIcon(Glyph.BEDTIME) }) { open("power-quiet") } },
        ))
        FamilyGroup(null, listOf(
            { place -> FamilyRow(place, "Power history", "The last week, what woke it, what keeps it awake", leading = { EntryIcon(Glyph.HISTORY) }) {
                open("power-history") } },
        ))
        FamilyGroup("Start up", listOf(
            { place -> FamilyRow(place, "After a power outage",
                "For automatic startup, look for Restore AC Power Loss in UEFI and choose Power On if supported. PC alerts report changes Windows sees while this app is open.",
                leading = { EntryIcon(Glyph.POWER_SETTINGS_NEW) }) { open("health") } },
            { place -> FamilyRow(place, "Restart into UEFI", "The BIOS settings, on the PC's screen", leading = { EntryIcon(Glyph.MEMORY) }) {
                asking = PowerAction.FIRMWARE } },
        ))
    }
    asking?.let { a ->
        val (title, line) = if (a == PowerAction.SIGN_OUT) "Sign out?" to "Open apps close without saving." else
            "Restart into UEFI?" to "Open apps close without saving. The PC stays in its settings until someone leaves them at the PC."
        FamilyDialog(title, { asking = null },
            confirmButton = { FamilyButton(if (a == PowerAction.SIGN_OUT) "Sign out" else "Restart", { asking = null; actions.power(a) }, kind = ButtonKind.TEXT) },
            dismissButton = { FamilyButton("Cancel", { asking = null }, kind = ButtonKind.TEXT) }) { Text(line) }
    }
}

@Composable
private fun PlanPage(ui: Ui, actions: Actions, back: () -> Unit) {
    val p = (ui.link as? Link.Online)?.state?.power
    if (p == null || p.plans.isEmpty()) {
        PageScaffold("Power plan", back) { EmptyState(Glyph.SPEED, "No power plans", "The PC reports none now.") }
        return
    }
    ChoicePage("Power plan", p.plans.map { it.name }, p.plans.indexOfFirst { it.id == p.plan }, back,
        footer = "Windows' plans, as Windows names them.") { actions.setPlan(p.plans[it].id) }
}

// ---- Timer ----

private val minuteChips = listOf(15, 30, 60, 90)

@Composable
private fun TimerPage(actions: Actions, now: () -> Long, back: () -> Unit) {
    var action by rememberSaveable { mutableIntStateOf(1) }
    var mode by rememberSaveable { mutableIntStateOf(0) }
    var minutes by rememberSaveable { mutableIntStateOf(30) }
    val zone = ZoneId.systemDefault()
    val start = remember { Instant.ofEpochSecond(now()).atZone(zone).plusHours(1) }
    var hour by rememberSaveable { mutableIntStateOf(start.hour) }
    var minute by rememberSaveable { mutableIntStateOf(0) }
    var picking by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val due = if (mode == 0) now() + minutes * 60L else {
        val today = Instant.ofEpochSecond(now()).atZone(zone).withHour(hour).withMinute(minute).withSecond(0).withNano(0)
        (if (today.toEpochSecond() <= now()) today.plusDays(1) else today).toEpochSecond()
    }
    val what = TimerAction.entries[action]
    PageScaffold("Timer", back) {
        GroupTitle("Action")
        ConnectedChoice(TimerAction.entries.map { it.label }, action, { action = it })
        GroupTitle("When")
        ConnectedChoice(listOf("In minutes", "At a time"), mode, { mode = it })
        ChoiceContent(mode) { index ->
            if (index == 0) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (m in minuteChips) FamilyChip(if (m < 60) "$m min" else if (m % 60 == 0) "${m / 60} h" else "${m / 60} h ${m % 60} min", minutes == m, { minutes = m })
                }
                FamilyGroup(null, listOf(
                    { place -> SliderRow(place, "Minutes", "$minutes min", minutes.toFloat(), { minutes = it.toInt().coerceIn(1, 600) }, range = 1f..600f) },
                ))
            } else {
                FamilyGroup(null, listOf(
                    { place -> FamilyRow(place, "Time", clock(due), leading = { EntryIcon(Glyph.SCHEDULE) }) { picking = true } },
                ))
            }
        }
        Text("${what.doing} at ${clock(due)}, ${left(due - now()).lowercase()}.", style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            FamilyButton("Start", { actions.setTimer(what, due); back() }, kind = ButtonKind.PRIMARY, glyph = Glyph.TIMER)
        }
    }
    if (picking) FamilyTimePickerDialog(hour, minute, android.text.format.DateFormat.is24HourFormat(context), { picking = false }) { h, m ->
        hour = h; minute = m; picking = false
    }
}

// ---- Sound output ----

@Composable
private fun OutputPage(ui: Ui, actions: Actions, back: () -> Unit) {
    val outputs = ((ui.link as? Link.Online)?.state?.sound?.outputs).orEmpty()
    if (outputs.isEmpty()) {
        PageScaffold("Output", back) { EmptyState(Glyph.SPEAKER, "No outputs", "The PC reports no playback devices.") }
        return
    }
    ChoicePage("Output", outputs.map { it.name }, outputs.indexOfFirst { it.isDefault }, back,
        footer = "The chosen output becomes the default for everything on the PC.") { actions.output(outputs[it].id) }
}

// ---- Monitoring ----

/** Bytes as Windows shows them (1024 based). */
internal fun bytes(b: Long): String {
    val units = listOf("B", "KB", "MB", "GB", "TB")
    var v = b.toDouble(); var i = 0
    while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
    return if (i == 0 || v >= 100) "${v.roundToInt()} ${units[i]}" else "%.1f %s".format(java.util.Locale.ROOT, v, units[i])
}

/** A part of a whole in the whole's unit: "13.4 of 31.7 GB". */
internal fun share(used: Long, total: Long): String {
    val t = bytes(total)
    val unit = t.substringAfter(' ')
    val scale = Math.pow(1024.0, listOf("B", "KB", "MB", "GB", "TB").indexOf(unit).toDouble())
    val u = used / scale
    return (if (u >= 100 || unit == "B") "${u.roundToInt()}" else "%.1f".format(java.util.Locale.ROOT, u)) + " of $t"
}

/** A network rate in bits a second, as Task Manager shows it. */
internal fun bits(bytesPerSecond: Long): String {
    val b = bytesPerSecond * 8
    return when {
        b < 1_000 -> "$b bit/s"
        b < 1_000_000 -> "${(b / 1_000.0).roundToInt()} kbit/s"
        b < 100_000_000 -> "%.1f Mbit/s".format(java.util.Locale.ROOT, b / 1_000_000.0)
        else -> "${(b / 1_000_000.0).roundToInt()} Mbit/s"
    }
}

internal fun uptime(s: Long): String = when {
    s < 3600 -> "${s / 60} min"
    s < 86_400 -> "${s / 3600} h ${s % 3600 / 60} min"
    else -> "${s / 86_400} d ${s % 86_400 / 3600} h"
}

@Composable
private fun MonitorGroup(state: PcState, open: (String) -> Unit) {
    val m = state.monitor
    val journal = @Composable { place: RowPlace ->
        FamilyRow(place, "Event log", WindowsReport.JOURNAL.issue(state) ?: "Crashes, blue screens and Windows warnings",
            leading = { EntryIcon(Glyph.HISTORY) }) { open("journal") }
    }
    val privacy = @Composable { place: RowPlace ->
        FamilyRow(place, "Camera and microphone", WindowsReport.PRIVACY.issue(state) ?: "Apps Windows reports as active",
            leading = { EntryIcon(Glyph.MIC) }) { open("privacy") }
    }
    val updates = @Composable { place: RowPlace ->
        FamilyRow(place, "Windows Update", WindowsReport.UPDATES.issue(state) ?: "Cached software, drivers and recent activity",
            leading = { EntryIcon(Glyph.UPDATE) }) { open("updates") }
    }
    val health = @Composable { place: RowPlace ->
        FamilyRow(place, "PC health", healthIssue(state) ?: "Graphs, sensors, SMART and PC alerts",
            leading = { EntryIcon(Glyph.SPEED) }) { open("health") }
    }
    val top = @Composable { place: RowPlace -> ProcessEntry(place, "Top processes", open) }
    val info = @Composable { place: RowPlace ->
        FamilyRow(place, "PC info", "Processor, graphics, board, memory and Windows", leading = { EntryIcon(Glyph.INFO) }) { open("info") }
    }
    if (m == null) {
        FamilyGroup("Monitoring", listOf(health, journal, privacy, updates, top, info))
        return
    }
    GroupTitle("Monitoring")
    val facts = buildList {
        add("CPU" to "${m.cpuLoad} %")
        add("Memory" to share(m.memoryUsed, m.memoryTotal))
        m.gpu?.let { g ->
            add("GPU" to "${g.load} %, ${g.temp} \u00B0C")
            add("VRAM" to share(g.vramUsed, g.vramTotal))
        }
        add("Download" to bits(m.netDown))
        add("Upload" to bits(m.netUp))
        add("Up for" to uptime(m.uptime))
    }
    StatGrid(facts)
    val rows = m.disks.map { d ->
        @Composable { place: RowPlace ->
            FamilyRow(place, if (d.label.isEmpty()) d.name else "${d.label} (${d.name})", "${bytes(d.total - d.used)} free of ${bytes(d.total)}",
                leading = { EntryIcon(Glyph.STORAGE) })
        }
    } + m.batteries.map { b ->
        @Composable { place: RowPlace -> FamilyRow(place, b.name, "${b.level} % charged", leading = { EntryIcon(Glyph.BATTERY_FULL) }) }
    } + health + journal + privacy + updates + top + info
    FamilyGroup(null, rows)
}

@Composable
private fun InfoPage(ui: Ui, actions: Actions, back: () -> Unit) {
    LaunchedEffect(Unit) { actions.loadInfo() }
    PageScaffold("PC info", back) {
        when (val f = ui.info) {
            Fetch.Off, Fetch.Loading -> HeroCard(container = Surfaces.card) {
                Text("Reading the PC", style = MaterialTheme.typography.titleMedium)
            }
            is Fetch.Failed -> {
                val bad = Status.bad()
                HeroCard(container = bad.paper) {
                    Text(f.message, color = bad.ink, style = MaterialTheme.typography.titleMedium)
                    FamilyButton("Try again", actions::loadInfo, Modifier.padding(top = 8.dp), kind = ButtonKind.TONAL, glyph = Glyph.REFRESH)
                }
            }
            is Fetch.Ready -> {
                val i = f.value
                val facts = listOfNotNull(
                    "Processor" to i.cpu, ("Graphics" to i.gpu).takeIf { i.gpu.isNotEmpty() }, "Board" to i.board,
                    "Memory" to bytes(i.memory), "Windows" to i.windows, "PC Agent" to i.agent,
                )
                FamilyGroup(null, facts.map { (k, v) -> @Composable { place: RowPlace -> FamilyRow(place, k, v) } })
            }
        }
    }
}

// ---- Per-app volume ----

@Composable
private fun AppsPage(ui: Ui, actions: Actions, back: () -> Unit) {
    val state = (ui.link as? Link.Online)?.state
    val apps = state?.sound?.apps.orEmpty()
    PageScaffold("App volumes", back) {
        if (apps.isEmpty()) {
            EmptyState(Glyph.EQUALIZER, "No app plays sound", "Apps show up here while they play, as in the PC's volume mixer.")
            return@PageScaffold
        }
        for (app in apps) key(app.id) { AppVolumeGroup(app, actions) }
        Text("Each app's volume is a share of the output's volume.", Modifier.padding(horizontal = 16.dp),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun AppVolumeGroup(app: AppVolume, actions: Actions) {
    var dragging by remember { mutableStateOf(false) }
    var value by remember { mutableFloatStateOf(app.volume.toFloat()) }
    if (!dragging && value.toInt() != app.volume) value = app.volume.toFloat()
    FamilyGroup(app.name, listOf(
        { place -> SliderRow(place, "Volume", "${value.toInt()} %", value, { dragging = true; value = it; actions.appVolume(app.id, it.toInt()) },
            range = 0f..100f, onChangeFinished = { dragging = false }) },
        { place -> SwitchRow(place, "Mute", null, app.muted) { actions.appMute(app.id, it) } },
    ))
}

// ---- Launch ----

private fun LaunchKind.glyph() = when (this) { LaunchKind.APP -> Glyph.APPS; LaunchKind.STEAM -> Glyph.PLAY_ARROW; LaunchKind.LINK -> Glyph.LANGUAGE; LaunchKind.PLACE -> Glyph.GRID_VIEW }

@Composable
private fun LaunchGroup(state: PcState, actions: Actions, open: (String) -> Unit) {
    val rows = state.launch.map { item ->
        @Composable { place: RowPlace ->
            FamilyRow(place, item.name, if (state.signedIn) item.kind.label else "Sign in on the PC", enabled = state.signedIn,
                leading = { EntryIcon(item.kind.glyph()) }) { actions.runLaunch(item) }
        }
    }
    val edit = @Composable { place: RowPlace ->
        FamilyRow(place, if (state.launch.isEmpty()) "Add a button" else "Edit buttons",
            if (state.launch.isEmpty()) "Start a program, a Steam game or a link on the PC" else null,
            leading = { EntryIcon(if (state.launch.isEmpty()) Glyph.ADD else Glyph.EDIT) }) { open(if (state.launch.isEmpty()) "launch-add" else "launch") }
    }
    FamilyGroup("Launch", rows + edit)
    FamilyGroup(null, listOf({ place ->
        FamilyRow(place, "Open on PC", "Link, video, folder or Game Mode", leading = { EntryIcon(Glyph.LANGUAGE) }) { open("open-now") }
    }))
    FamilyGroup(null, listOf({ place ->
        FamilyRow(place, "Games", "Steam, downloads and screen time", leading = { EntryIcon(Glyph.PLAY_ARROW) }) { open("games") }
    }))
    FamilyGroup(null, listOf({ place ->
        FamilyRow(place, "Game tools", "Epic Games, GOG, commands and frame rate", leading = { EntryIcon(Glyph.SPEED) }) { open("game-tools") }
    }))
    FamilyGroup(null, listOf({ place -> ProcessEntry(place, "Processes", open) }))
    FamilyGroup(null, listOf({ place ->
        FamilyRow(place, "Open windows", "Switch, snap or move to another display", leading = { EntryIcon(Glyph.GRID_VIEW) }) { open("windows") }
    }))
    WindowsListGroup(state, open)
    StudioGroup(state, open)
}

@Composable
private fun LaunchPage(ui: Ui, actions: Actions, add: () -> Unit, back: () -> Unit) {
    val items = (ui.link as? Link.Online)?.state?.launch.orEmpty()
    var asking by remember { mutableStateOf<LaunchItem?>(null) }
    PageScaffold("Launch", back) {
        if (items.isEmpty()) EmptyState(Glyph.APPS, "No buttons", "Add a program, a Steam game or a link to start it from here.")
        else FamilyGroup("Buttons", items.map { item ->
            @Composable { place: RowPlace ->
                FamilyRow(place, item.name, item.kind.label, leading = { EntryIcon(item.kind.glyph()) },
                    trailing = { Symbol(Glyph.DELETE, size = 24.dp, color = MaterialTheme.colorScheme.onSurfaceVariant) }) { asking = item }
            }
        })
        FamilyButton("Add a button", add, kind = ButtonKind.PRIMARY, glyph = Glyph.ADD, enabled = items.size < MAX_LAUNCH)
        Text("The buttons are kept on the PC, so every paired phone shows the same ones. Up to $MAX_LAUNCH.",
            Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    asking?.let { item ->
        FamilyDialog("Remove ${item.name}?", { asking = null },
            confirmButton = { FamilyButton("Remove", { asking = null; actions.removeLaunch(item.id) }, kind = ButtonKind.TEXT) },
            dismissButton = { FamilyButton("Cancel", { asking = null }, kind = ButtonKind.TEXT) }) {
            Text("The button goes from every phone. The program itself stays on the PC.")
        }
    }
}

private const val MAX_LAUNCH = 24

@Composable
private fun LaunchAddPage(ui: Ui, actions: Actions, back: () -> Unit) {
    LaunchedEffect(Unit) { actions.loadChoices() }
    var kind by rememberSaveable { mutableStateOf(LaunchKind.APP) }
    var filter by rememberSaveable { mutableStateOf("") }
    var name by remember { mutableStateOf(TextFieldValue("")) }
    var url by remember { mutableStateOf(TextFieldValue("https://")) }
    val add = { k: LaunchKind, n: String, t: String -> actions.addLaunch(k, n, t); back() }
    PageScaffold("Add a button", back) {
        val types = listOf(LaunchKind.APP, LaunchKind.STEAM, LaunchKind.LINK)
        ConnectedChoice(types.map { it.label }, kind.ordinal, { filter = ""; kind = types[it] })
        if (kind == LaunchKind.LINK) {
            FamilyTextField(name, { name = it }, "Name, such as YouTube", singleLine = true, imeAction = ImeAction.Next)
            FamilyTextField(url, { url = it }, "Address", singleLine = true, imeAction = ImeAction.Done, autoCorrect = false)
            val ok = name.text.isNotBlank() && Regex("^https?://\\S+\\.\\S+$").matches(url.text.trim())
            FamilyButton("Add", { add(LaunchKind.LINK, name.text.trim(), url.text.trim()) }, kind = ButtonKind.PRIMARY, glyph = Glyph.ADD, enabled = ok)
            return@PageScaffold
        }
        when (val c = ui.choices) {
            Fetch.Off, Fetch.Loading -> HeroCard(container = Surfaces.card) {
                Text("Reading the PC", style = MaterialTheme.typography.titleMedium)
                Text("Its Start menu and Steam library.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            is Fetch.Failed -> {
                val bad = Status.bad()
                HeroCard(container = bad.paper) {
                    Text(c.message, color = bad.ink, style = MaterialTheme.typography.titleMedium)
                    Text(if (c.message == "Sign in on the PC") "The Start menu and Steam belong to the signed-in user." else "Check that the PC is up, then try again.",
                        color = bad.ink, style = MaterialTheme.typography.bodyMedium)
                    FamilyButton("Try again", actions::loadChoices, Modifier.padding(top = 8.dp), kind = ButtonKind.TONAL, glyph = Glyph.REFRESH)
                }
            }
            is Fetch.Ready -> {
                val all = if (kind == LaunchKind.APP) c.value.apps else c.value.games
                if (all.isEmpty()) {
                    if (kind == LaunchKind.APP) EmptyState(Glyph.APPS, "No programs", "The PC's Start menu has no shortcuts.")
                    else EmptyState(Glyph.PLAY_ARROW, "No Steam games", "Steam is not installed on the PC, or no game is fully installed.")
                    return@PageScaffold
                }
                if (kind == LaunchKind.APP) FamilySearchField(filter, { filter = it }, "Search the Start menu", ImeAction.Search)
                val shown = all.filter { filter.isBlank() || it.name.contains(filter.trim(), ignoreCase = true) }
                if (shown.isEmpty()) EmptyState(Glyph.SEARCH, "Nothing found", "No program is called that.")
                else FamilyGroup(null, shown.map { choice ->
                    @Composable { place: RowPlace -> FamilyRow(place, choice.name, null, leading = { EntryIcon(kind.glyph()) }) { add(kind, choice.name, choice.target) } }
                })
            }
        }
    }
}

// ---- Mouse and keyboard ----

/** Opens the input stream while an input page is on screen, and closes it when the page goes. */
@Composable
private fun InputStream(actions: Actions) {
    DisposableEffect(Unit) { actions.openInput(); onDispose { actions.closeInput() } }
}

@Composable
internal fun InputStatusCard(ui: Ui, actions: Actions) {
    when (val s = ui.input) {
        InputStatus.Ready -> if (ui.inputRefused) {
            val warn = Status.warn()
            HeroCard(container = warn.paper) {
                Text("Windows is not taking input", color = warn.ink, style = MaterialTheme.typography.titleMedium)
                Text("An app running as administrator, or the sign-in, lock or UAC screen, is in front on the PC. Input works again once it is not.",
                    color = warn.ink, style = MaterialTheme.typography.bodyMedium)
            }
        }
        InputStatus.Off, InputStatus.Connecting -> HeroCard(container = Surfaces.card) {
            Text("Connecting", style = MaterialTheme.typography.titleMedium)
            Text("Opening the input stream to the PC.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        InputStatus.Reconnecting -> HeroCard(container = Surfaces.card) {
            Text("Reconnecting", style = MaterialTheme.typography.titleMedium)
            Text("The input stream to the PC dropped; opening it again.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        is InputStatus.Failed -> {
            val bad = Status.bad()
            HeroCard(container = bad.paper) {
                Text(s.message, color = bad.ink, style = MaterialTheme.typography.titleMedium)
                Text(if (s.message == "Sign in on the PC") "Input goes to the signed-in user; at the sign-in screen it does not work."
                    else "Check that the PC is up, then try again.", color = bad.ink, style = MaterialTheme.typography.bodyMedium)
                FamilyButton("Try again", actions::openInput, Modifier.padding(top = 8.dp), kind = ButtonKind.TONAL, glyph = Glyph.REFRESH)
            }
        }
    }
}

@Composable
private fun TouchpadPage(ui: Ui, actions: Actions, back: () -> Unit) {
    InputStream(actions)
    val haptics = rememberHaptics()
    val slop = with(androidx.compose.ui.platform.LocalDensity.current) { 8.dp.toPx() }
    val pad = remember { Touchpad(ui.speed, slop, actions::input, onDragStart = { haptics.threshold() }) }
    pad.speed = ui.speed
    pad.pinch = agentAtLeast((ui.link as? Link.Online)?.state?.version, HOLD_AGENT)
    var speed by remember { mutableFloatStateOf(ui.speed) }
    var pointing by rememberSaveable { mutableStateOf(false) }
    var volumeKeys by rememberSaveable { mutableStateOf(false) }
    val ready = ui.input == InputStatus.Ready
    GyroPointer(pointing && ready, speed, actions::input)
    TakeVolumeKeys(volumeKeys) { up -> if (ready) actions.input(Input.Key(0, if (up) 0xaf else 0xae)) }
    val gyro = hasGyro()
    PageScaffold("Touchpad", back) {
        InputStatusCard(ui, actions)
        TouchpadSurface("One finger moves, a tap clicks, hold then move drags. Two fingers scroll or pinch to zoom; a two-finger tap is a right click. Three fingers: up for Task view, down for the desktop, sideways to switch apps.",
            { t -> when (t.kind) { Touch.Kind.DOWN -> pad.down(t.id, t.x, t.y, t.time); Touch.Kind.MOVE -> pad.move(t.id, t.x, t.y, t.time); Touch.Kind.UP -> pad.up(t.id, t.time) } },
            Modifier.height(360.dp), enabled = ui.input == InputStatus.Ready)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FamilyButton("Left click", { actions.input(Input.Click(Mouse.LEFT)) }, Modifier.weight(1f), kind = ButtonKind.TONAL, enabled = ui.input == InputStatus.Ready)
            FamilyButton("Right click", { actions.input(Input.Click(Mouse.RIGHT)) }, Modifier.weight(1f), kind = ButtonKind.TONAL, enabled = ui.input == InputStatus.Ready)
        }
        FamilyGroup(null, listOf(
            { place -> SliderRow(place, "Pointer speed", "%.1f x".format(speed), speed, { speed = (it * 10).roundToInt() / 10f },
                range = 0.5f..4f, onChangeFinished = { actions.speed(speed) }) },
            { place -> SwitchRow(place, "Point with the phone", if (gyro) "Turn the phone to move the pointer; tap the pad to click" else "This phone has no gyroscope",
                pointing, enabled = gyro) { pointing = it } },
            { place -> SwitchRow(place, "Volume keys", "The phone's volume keys turn the PC's volume", volumeKeys) { volumeKeys = it } },
        ))
    }
}

@Composable
private fun KeyboardPage(ui: Ui, actions: Actions, back: () -> Unit) {
    InputStream(actions)
    var text by remember { mutableStateOf(TextFieldValue("")) }
    // Modifiers held for the next key, then let go (one-shot, like sticky keys).
    var mods by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val ready = ui.input == InputStatus.Ready
    val context = LocalContext.current
    DisposableEffect(Unit) { actions.openKeyboard(); onDispose { actions.closeKeyboard() } }
    val press = { m: Int, vk: Int -> actions.input(Input.Key(m or mods, vk)); mods = 0 }
    val keyRow = @Composable { keys: List<Pair<String, () -> Unit>> ->
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((label, go) in keys) FamilyButton(label, go, kind = ButtonKind.TONAL, enabled = ready)
        }
    }
    PageScaffold("Keyboard", back) {
        InputStatusCard(ui, actions)
        FamilyTextField(text, { new ->
            val chord = chord(mods, new.text.removePrefix(text.text))
            if (chord != null && new.text.startsWith(text.text)) {
                if (ready) actions.input(chord)
                mods = 0
                return@FamilyTextField
            }
            if (ready) typed(text.text, new.text).forEach(actions::input)
            // A long line is let go locally; the PC keeps what was typed.
            text = if (new.text.length > 400) TextFieldValue("") else new
        }, "Type here; it goes to the PC as you type", singleLine = true, imeAction = ImeAction.Send, onImeAction = {
            press(0, PcKey.ENTER.vk); text = TextFieldValue("")
        })
        FamilyButton("Paste the phone's clipboard", {
            val clip = context.getSystemService(android.content.ClipboardManager::class.java)?.primaryClip
            val t = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
            if (t.isNotEmpty()) actions.input(Input.Text(t))
        }, Modifier.fillMaxWidth(), kind = ButtonKind.TONAL, glyph = Glyph.CONTENT_PASTE, enabled = ready)
        SpeakButton(ready) { actions.input(Input.Text(it)) }
        GroupTitle("Hold for the next key")
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((label, bit) in modifierKeys) FamilyChip(label, mods and bit != 0, { mods = mods xor bit })
        }
        RecordGroup(ui, actions)
        GroupTitle("Keys")
        keyRow(PcKey.editing.map { k -> k.label to { press(k.mods, k.vk) } })
        keyRow(PcKey.arrows.map { k -> k.label to { press(k.mods, k.vk) } })
        GroupTitle("Function keys")
        keyRow(PcKey.function.map { (label, vk) -> label to { press(0, vk) } })
        GroupTitle("Shortcuts")
        keyRow(PcKey.shortcuts.map { k -> k.label to { press(k.mods, k.vk) } })
        ui.keyboard?.let { k ->
            GroupTitle("On the PC")
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FamilyChip("Caps Lock", k.caps, { actions.input(Input.Key(0, 0x14)); actions.loadKeyboard() }, glyph = Glyph.KEYBOARD)
                FamilyChip("Num Lock", k.num, { actions.input(Input.Key(0, 0x90)); actions.loadKeyboard() }, glyph = Glyph.KEYBOARD)
            }
            if (k.layouts.size > 1) FamilyGroup("Layout of the app in front", k.layouts.map { l ->
                { place: RowPlace -> FamilyRow(place, l.name, null, selected = l.id == k.layout, leading = { EntryIcon(Glyph.LANGUAGE) }) {
                    actions.setLayout(l.id) } }
            })
        }
    }
}

// ---- Refresh rate ----

@Composable
private fun RefreshPage(ui: Ui, actions: Actions, back: () -> Unit) {
    val d = (ui.link as? Link.Online)?.state?.display
    if (d == null) {
        PageScaffold("Refresh rate", back) { EmptyState(Glyph.COMPUTER, "No monitor", "The PC reports no monitor now.") }
        return
    }
    ChoicePage("Refresh rate", d.rates.map { "$it Hz" }, d.rates.indexOf(d.refresh), back,
        footer = "The rates ${d.monitor} offers at ${d.width} x ${d.height}.") { actions.refresh(d.rates[it]) }
}

// ---- Settings ----

@Composable
private fun SettingsPage(ui: Ui, actions: Actions, open: (String) -> Unit, back: () -> Unit) {
    val p = ui.paired ?: return
    var asking by remember { mutableStateOf(false) }
    val version = ((ui.link as? Link.Online)?.state?.version) ?: p.version
    PageScaffold("Settings", back) {
        FamilyGroup("Paired PC", listOf(
            { place -> FamilyRow(place, "Name", p.name) },
            { place -> FamilyRow(place, "Home address", p.home ?: "Not connected") },
            { place -> FamilyRow(place, "Tailscale address", p.tailscale ?: "Not on the PC") },
            { place -> FamilyRow(place, "Wired network (MAC)", p.mac.chunked(2).joinToString(":").uppercase().ifEmpty { "None" }) },
            { place -> FamilyRow(place, "PC Agent", version?.let { "Version $it" } ?: "Not seen yet") },
        ))
        FamilyGroup("Pairing", listOf(
            { place -> FamilyRow(place, "Pair again", "Scan a new code from the PC", leading = { EntryIcon(Glyph.QR_CODE) }) { actions.scan() } },
            { place -> FamilyRow(place, "Unpair", "The PC forgets this phone", danger = true, leading = { EntryIcon(Glyph.DELETE) }) { asking = true } },
        ))
        val relay = ui.relay
        FamilyGroup("Away from home", if (relay == null) listOf(
            { place -> FamilyRow(place, "Pair a relay", "Wake and control the PC through a spare phone on your home Wi-Fi.",
                leading = { EntryIcon(Glyph.QR_CODE) }) { actions.scan() } },
        ) else listOf(
            { place -> FamilyRow(place, "Relay", "${relay.name}, ${relay.lan} at home") },
            { place -> FamilyRow(place, "Remote control", when {
                !relay.ready -> "Update PC Relay, then open PC on home Wi-Fi with the computer awake."
                relay.away().isEmpty() -> "Set the address below to connect from outside."
                else -> "Ready. Commands are encrypted to your PC."
            }) },
            { place -> FamilyRow(place, "Address from outside", relay.public ?: "Not set",
                leading = { EntryIcon(Glyph.EDIT) }) { open("relay-address") } },
            { place -> FamilyRow(place, "Wake another device", "Send Wake-on-LAN through PC Relay",
                leading = { EntryIcon(Glyph.POWER_SETTINGS_NEW) }) { open("wake-other") } },
            { place -> FamilyRow(place, "Forget the relay", "Stop using this relay for Wake and control", danger = true,
                leading = { EntryIcon(Glyph.DELETE) }) { actions.forgetRelay() } },
        ))
        (ui.link as? Link.Online)?.state?.logon?.let { logon -> SignInGroup(logon, actions) { open("logon-password") } }
        FamilyGroup("Phone", listOf(
            { place -> FamilyRow(place, "Transfer settings", "Export or import scenes and shortcuts", leading = { EntryIcon(Glyph.STORAGE) }) { open("transfer") } },
            { place -> ua.olex.pc.camera.CameraSetting(place) },
            { place -> WatchSetting(place) },
            { place -> CarSetting(place) },
            { place -> SwitchRow(place, "PC media on the lock screen", "While the PC plays and PC is closed: what plays, with pause and skip",
                ui.lockMedia) { actions.lockMedia(it) } },
        ))
        FamilyGroup("About", listOf(
            { place -> FamilyRow(place, "Licences", "Fonts, symbols and the QR reader", leading = { EntryIcon(Glyph.DESCRIPTION) }) { open("licences") } },
            { place -> FamilyRow(place, "PC", "Version ${BuildConfigVersion.name(LocalContext.current)}") },
        ))
    }
    if (asking) FamilyDialog("Unpair ${p.name}?", { asking = false },
        confirmButton = { FamilyButton("Unpair", { asking = false; actions.unpair() }, kind = ButtonKind.TEXT) },
        dismissButton = { FamilyButton("Cancel", { asking = false }, kind = ButtonKind.TEXT) }) {
        Text("To control it again, pair from the PC's tray.")
    }
}

/** Signing in from the phone (SPEC.md 1.13): the stored Windows password and signing in by itself after a restart. */
@Composable
private fun SignInGroup(logon: Logon, actions: Actions, password: () -> Unit) {
    val rows = mutableListOf<@Composable (RowPlace) -> Unit>(
        { place -> FamilyRow(place, "Windows password", logon.account?.let { "Stored for $it" } ?: "Not stored. Sign in and Unlock need it.",
            leading = { EntryIcon(Glyph.VPN_KEY) }) { password() } },
        { place -> SwitchRow(place, "Sign in after a restart or Wake", "Then locks at once, so apps and the tray run behind the lock screen",
            checked = logon.afterRestart && logon.account != null, enabled = logon.account != null) { actions.logonAuto(it) } },
    )
    if (logon.account != null) rows += { place -> FamilyRow(place, "Remove the password", "The PC forgets it", danger = true,
        leading = { EntryIcon(Glyph.DELETE) }) { actions.forgetLogon() } }
    FamilyGroup("Sign in from the phone", rows)
}

/** Stores the Windows password on the PC, which checks it with Windows first. */
@Composable
private fun LogonPasswordPage(ui: Ui, actions: Actions, back: () -> Unit) {
    var text by remember { mutableStateOf(TextFieldValue()) }
    val saving = ui.logonSave
    LaunchedEffect(saving) { if (saving is Fetch.Ready) { actions.logonSaveSeen(); back() } }
    DisposableEffect(Unit) { onDispose { actions.logonSaveSeen() } }
    val save = { if (text.text.isNotEmpty()) actions.storeLogon(text.text) }
    PageScaffold("Windows password", back) {
        Text("The password you sign in to Windows with. The PC keeps it encrypted, readable only by PC Agent, and uses it when this phone asks to sign in or unlock.",
            style = MaterialTheme.typography.bodyLarge)
        Text("A Windows Hello PIN does not work here: use the account's password.", style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        FamilyTextField(text, { text = it }, "Password", singleLine = true, imeAction = ImeAction.Done, onImeAction = { save() }, secret = true)
        if (saving is Fetch.Failed) Text(saving.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        FamilyButton("Save", save, kind = ButtonKind.PRIMARY, glyph = Glyph.CHECK, enabled = text.text.isNotEmpty(), busy = saving == Fetch.Loading)
    }
}

/** The router's public address and the port it forwards to the relay, which Wake uses from away; empty clears it. */
@Composable
private fun RelayAddressPage(relay: RelayPaired, actions: Actions, back: () -> Unit) {
    var text by remember { mutableStateOf(TextFieldValue().atEnd(relay.public ?: "")) }
    val typed = text.text.trim()
    val ok = typed.isEmpty() || Endpoint.parse(typed) != null
    val save = { actions.relayPublic(typed.ifEmpty { null }); back() }
    PageScaffold("Address from outside", back) {
        Text("The router's public address and the port it forwards to ${relay.name} at ${relay.lan}, port ${relay.port}.",
            style = MaterialTheme.typography.bodyLarge)
        FamilyTextField(text, { text = it }, "Such as 203.0.113.7:51234", singleLine = true, imeAction = ImeAction.Done,
            onImeAction = { if (ok) save() }, autoCorrect = false)
        if (!ok) Text("Type the address, a colon and the port.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        FamilyButton("Save", save, kind = ButtonKind.PRIMARY, glyph = Glyph.CHECK, enabled = ok)
    }
}

internal object BuildConfigVersion {
    fun name(context: android.content.Context): String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
}

@Composable
private fun LicencesPage(back: () -> Unit) {
    val context = LocalContext.current
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    val items = listOf(
        Triple("Google Sans Flex", "SIL Open Font License 1.1", "licenses/GoogleSansFlex-OFL.txt"),
        Triple("Material Symbols", "Apache License 2.0", "licenses/MaterialSymbols-LICENSE.txt"),
        Triple("ZXing core 3.5.4", "Apache License 2.0", "licenses/MaterialSymbols-LICENSE.txt"),
    )
    PageScaffold("Licences", back) {
        FamilyGroup(null, items.map { (name, licence, _) ->
            { place -> FamilyRow(place, name, licence) { open = if (open == name) null else name } }
        })
        items.firstOrNull { it.first == open }?.let { (_, _, file) ->
            val text = remember(file) { runCatching { context.assets.open(file).bufferedReader().readText() }.getOrDefault("") }
            Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
        }
    }
}
