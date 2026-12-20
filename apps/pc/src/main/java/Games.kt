package ua.olex.pc

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.ImeAction
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ua.olex.family.*

internal sealed interface GamesAction {
    data class Pick(val id: String) : GamesAction
    data class Profile(val profile: GameProfile?) : GamesAction
    data class Watch(val on: Boolean) : GamesAction
    data class Track(val on: Boolean) : GamesAction
    data object Start : GamesAction
    data object Refresh : GamesAction
}

@Composable
internal fun GamesPage(ui: Ui, back: () -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    val link = ui.link as? Link.Online
    val paired = ui.paired
    val reason = gamesIssue(link?.state)
    if (reason != null || paired == null || link == null) {
        PageScaffold("Games", back) { EmptyState(Glyph.APPS, "Games unavailable", reason ?: "Pair the PC first") }
        return
    }
    key(paired.fingerprint, link.address) {
        val settings = remember { GameSettings(context, paired.fingerprint) }
        val scope = rememberCoroutineScope()
        val agent = remember { lazy { Store(context).pc(paired, link.address) } }
        var selected by rememberSaveable { mutableStateOf<String?>(null) }
        var profile by remember(selected) { mutableStateOf(selected?.let { settings.profile(it) }) }
        var library by remember { mutableStateOf<SteamLibrary?>(null) }
        var watching by remember { mutableStateOf(settings.watching) }
        var busy by remember { mutableStateOf(false) }
        var note by remember { mutableStateOf<String?>(null) }

        fun request(action: GamesAction, silent: Boolean = false) {
            if (busy) return
            val game = selected
            val saved = profile
            busy = true
            if (!silent) note = null
            scope.launch {
                try {
                    when (action) {
                        GamesAction.Start -> if (game != null) {
                            withContext(Dispatchers.IO) {
                                val pc = agent.value
                                val state = pc.state()
                                gamesIssue(state)?.let { error(it) }
                                saved?.issue(state)?.let { error(it) }
                                pc.call("POST", "/v1/games", gameLaunch(game, saved?.changes(state)), readMs = 12_000)
                            }
                            note = "Launch sent to Steam"
                        }
                        GamesAction.Refresh, is GamesAction.Track -> {
                            library = withContext(Dispatchers.IO) {
                                val pc = agent.value
                                if (action is GamesAction.Track) pc.call("POST", "/v1/games", gameTime(action.on))
                                pc.games().also { runCatching { settings.check(it) } }
                            }
                        }
                        else -> Unit
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    note = when (e) {
                        is AgentError, is IllegalStateException -> e.message
                        else -> if (action == GamesAction.Start) "Could not confirm launch. Check the PC."
                            else "Could not refresh games. Try again."
                    }
                } finally {
                    busy = false
                }
            }
        }

        fun watch(on: Boolean) {
            val current = library ?: return
            if (settings.watch(current, on)) {
                watching = on
                note = null
            } else note = "Android could not schedule Steam checks"
        }
        val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) watch(true) else note = "Allow notifications for PC in Android settings"
        }
        LaunchedEffect(Unit) { request(GamesAction.Refresh) }
        val polling = library?.let { it.tracking || it.games.any { game -> !game.ready } } == true
        DisposableEffect(polling) {
            val cancel = if (polling) pollGames {
                if (view.hasWindowFocus()) request(GamesAction.Refresh, silent = true)
            } else null
            onDispose { cancel?.invoke() }
        }
        val up = { if (selected == null) back() else { selected = null; note = null } }
        BackHandler(selected != null, up)
        GamesContent(link.state, library, selected, profile, watching, busy, note, up) { action ->
            when (action) {
                is GamesAction.Pick -> { selected = action.id; note = null }
                is GamesAction.Profile -> selected?.let { id ->
                    settings.save(id, action.profile)
                    profile = action.profile
                    note = null
                }
                is GamesAction.Watch -> {
                    val notify = Manifest.permission.POST_NOTIFICATIONS
                    if (action.on && context.checkSelfPermission(notify) != PackageManager.PERMISSION_GRANTED) permission.launch(notify)
                    else watch(action.on)
                }
                else -> request(action)
            }
        }
    }
}

@Composable
internal fun GamesContent(state: PcState, library: SteamLibrary?, selected: String?, profile: GameProfile?,
    watching: Boolean, busy: Boolean, note: String?, back: () -> Unit, action: (GamesAction) -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    val refresh = { action(GamesAction.Refresh) }
    key(selected) {
        PageScaffold(if (selected == null) "Games" else "Steam game", back, actions = {
            if (!busy) HeaderAction(Glyph.REFRESH, "Refresh", refresh)
        }) {
            if (library == null) {
                if (note == null) HeroCard(container = Surfaces.card) {
                    Text("Reading the Steam library", style = MaterialTheme.typography.titleMedium)
                } else EmptyState(Glyph.APPS, "Could not load games", note, action = "Refresh", onAction = refresh)
                return@PageScaffold
            }
            if (note != null) HeroCard(container = Surfaces.card) { Text(note, style = MaterialTheme.typography.bodyMedium) }
            if (selected != null) {
                val game = library.games.firstOrNull { it.id == selected }
                if (game == null) EmptyState(Glyph.APPS, "Game unavailable", "Go back to the Steam library.")
                else SteamDetails(game, state, profile, busy, action)
                return@PageScaffold
            }
            ConnectedChoice(listOf("Library", "Downloads", "Time"), tab, { tab = it })
            if (tab == 2) {
                ScreenTime(library, busy, action)
                return@PageScaffold
            }
            if (tab == 1 || watching) FamilyGroup(null, listOf({ place ->
                SwitchRow(place, "Steam notifications",
                    "Progress and completed updates. Android checks periodically when the PC is reachable and unlocked.",
                    watching, enabled = library.steam || watching) { action(GamesAction.Watch(it)) }
            }))
            if (!library.steam || library.games.isEmpty()) {
                EmptyState(Glyph.PLAY_ARROW, if (library.steam) "No local games yet" else "Steam not found",
                    "Install a game in Steam on the PC. You can still track time in other apps.")
                return@PageScaffold
            }
            if (tab == 0) FamilySearchField(query, { query = it }, "Search Steam games", ImeAction.Search)
            val filter = if (tab == 0) query else ""
            var count by rememberSaveable(filter, tab) { mutableIntStateOf(24) }
            val shown = library.filtered(filter, tab == 1)
            if (shown.isEmpty()) {
                if (tab == 1) EmptyState(Glyph.DOWNLOAD, "No pending downloads", "Steam reports that your games are ready.")
                else EmptyState(Glyph.APPS, "No matches", "Try another game title.")
            } else {
                val label = if (tab == 0) "Steam games" else "Pending"
                FamilyGroup(label + " (" + shown.size + ")", shown.take(count).map { game ->
                    { place: RowPlace ->
                        val summary = if (!game.ready) game.progress else listOfNotNull(game.playtime?.let { "$it played" },
                            bytes(game.size).takeIf { game.size > 0 }).joinToString(" \u00b7 ").ifBlank { game.progress }
                        FamilyRow(place, game.name, summary, leading = {
                            EntryIcon(if (game.ready) Glyph.PLAY_ARROW else Glyph.DOWNLOAD)
                        }) { action(GamesAction.Pick(game.id)) }
                    }
                })
                if (shown.size > count) FamilyButton("Show more", { count += 24 })
            }
        }
    }
}

@Composable
private fun ScreenTime(library: SteamLibrary, busy: Boolean, action: (GamesAction) -> Unit) {
    FamilyGroup(null, listOf({ place ->
        SwitchRow(place, "Track screen time",
            "Counts the active app on this PC. Pauses when locked or idle for 5 minutes. Turning this off or ending the session clears the list.",
            library.tracking, enabled = !busy) { action(GamesAction.Track(it)) }
    }))
    if (!library.tracking) return
    val usage = library.seconds.entries.sortedByDescending { it.value }
    if (usage.isEmpty()) EmptyState(Glyph.SCHEDULE, "Waiting for activity", "Use an app on the PC for a few seconds.")
    else {
        var count by rememberSaveable { mutableIntStateOf(24) }
        FamilyGroup("This session", usage.take(count).map { entry ->
            { place: RowPlace ->
                val seconds = entry.value
                FamilyRow(place, entry.key, if (seconds < 60) "$seconds sec" else gameMinutes(seconds / 60))
            }
        })
        if (usage.size > count) FamilyButton("Show more", { count += 24 })
    }
}

private fun stamp(unix: Long) = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
    .withZone(ZoneId.systemDefault()).format(Instant.ofEpochSecond(unix.coerceIn(0, 4_294_967_295L)))

private fun GameProfile.description(state: PcState) = listOfNotNull(
    hz?.let { "$it Hz" }, hdr?.let { if (it) "HDR on" else "HDR off" },
    output?.let { id -> state.sound?.outputs?.find { it.id == id }?.name ?: "Output unavailable" },
    micMuted?.let { if (it) "Mic muted" else "Mic on" }
).joinToString(" \u00b7 ")

@Composable
private fun SteamDetails(game: SteamGame, state: PcState, profile: GameProfile?, busy: Boolean, action: (GamesAction) -> Unit) {
    HeroCard {
        Text(game.name, style = MaterialTheme.typography.titleLarge)
        Text(game.progress, style = MaterialTheme.typography.bodyLarge)
        if (game.size > 0) Text(bytes(game.size) + " on disk", style = MaterialTheme.typography.bodyMedium)
    }
    if (game.ready) {
        val issue = profile?.issue(state)
        FamilyButton(if (profile == null) "Play on PC" else "Play with profile", { action(GamesAction.Start) },
            Modifier.fillMaxWidth(), kind = ButtonKind.PRIMARY, glyph = Glyph.PLAY_ARROW, enabled = !busy && issue == null)
        val current = GameProfile.current(state).copy(discordMute = profile?.discordMute == true)
        val rows = ArrayList<@Composable (RowPlace) -> Unit>()
        if (profile != null) rows += { place -> FamilyRow(place, issue ?: "Applied before launch", profile.description(state)) }
        if (!current.empty && current != profile) rows += { place ->
            FamilyRow(place, if (profile == null) "Save current settings" else "Replace with current settings",
                current.description(state), enabled = !busy) { action(GamesAction.Profile(current)) }
        }
        if (profile != null) rows += { place ->
            SwitchRow(place, "Mute Discord before launch", "Show the Discord microphone control on the PC. The game waits for mute.",
                profile.discordMute, enabled = !busy) { action(GamesAction.Profile(profile.copy(discordMute = it))) }
        }
        if (profile != null) rows += { place ->
            FamilyRow(place, "Remove profile", "Play without changing PC settings", enabled = !busy) { action(GamesAction.Profile(null)) }
        }
        if (rows.isNotEmpty()) FamilyGroup("Launch profile", rows)
    }
    val rows = ArrayList<@Composable (RowPlace) -> Unit>()
    rows += { place -> FamilyRow(place, "Playtime", game.playtime ?: "Unavailable for the active Steam account") }
    game.lastPlayed?.let { time -> rows += { place -> FamilyRow(place, "Last played", stamp(time)) } }
    if (game.updated > 0) rows += { place -> FamilyRow(place, "Last updated", stamp(game.updated)) }
    if (game.build > 0) rows += { place -> FamilyRow(place, "Build", game.build.toString()) }
    FamilyGroup("Steam", rows)
}
