package ua.olex.pc

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import org.json.JSONObject
import ua.olex.family.*

const val DESK_AGENT = "1.17.0"
internal val deskPages = linkedMapOf("recap" to "While you were away", "network" to "Network tests", "selfTest" to "Self-test", "maintenance" to "Windows tools", "audit" to "Recent requests", "desk" to "Connection check", "omni" to "Omni", "dashboard" to "Dashboard",
    "couch" to "Couch remote", "away" to "Away mode")

internal fun focusRule(key: String, on: Boolean? = null) = if (on == null)
    Json.obj("action" to "notifications", "setting" to key)
else Json.obj("action" to "notifications", "setting" to key, "enabled" to on)

internal fun omniPreset(group: String, value: String) = Json.obj("action" to "set", "group" to group, "value" to value)

internal fun deskChecks(s: PcState, relay: RelayPaired?) = listOf(
    "PC Agent" to ("Connected · " + s.version),
    "Desktop" to if (s.signedIn && s.logon.screen == null) "Unlocked" else "Sign in and unlock the PC",
    "Wake" to if (s.wake.ready) "Ready" else s.wake.missing.joinToString().ifBlank { "Check Wake settings" },
    "PC Relay" to when {
        relay == null -> "Not paired"
        !relay.ready -> "Set up on home Wi-Fi"
        relay.away().isEmpty() -> "Outside address missing"
        else -> "Configured"
    },
    "Tailscale" to (s.addresses.tailscale ?: "Not connected"),
    "Sound" to (s.sound?.outputs?.firstOrNull { it.isDefault }?.name ?: "No active output"),
    "Monitor" to (s.display?.monitor?.ifBlank { null } ?: "Unavailable"),
)

@Composable
internal fun DeskPage(page: String, ui: Ui, actions: Actions, back: () -> Unit) {
    val link = ui.link as? Link.Online
    val state = link?.state
    val request = page == "desk" || page == "omni"
    val enabled = state != null && state.signedIn && state.logon.screen == null && agentAtLeast(state.version, DESK_AGENT)
    LaunchedEffect(request, enabled, link?.address) { if (request && enabled) actions.desk() }
    val view = LocalView.current
    DisposableEffect(page) {
        val before = view.keepScreenOn
        if (page == "dashboard") view.keepScreenOn = true
        onDispose { if (page == "dashboard") view.keepScreenOn = before }
    }
    PageScaffold(deskPages.getValue(page), back, actions = {
        if (enabled && request && ui.desk != Fetch.Loading) HeaderAction(Glyph.REFRESH, "Refresh", { actions.desk() })
    }) {
        if (state == null) {
            EmptyState(Glyph.STORAGE, "PC unavailable", "Check the connection or wake the PC.")
            if (ui.link == Link.Asleep && (ui.atHome || ui.relay != null)) FamilyButton("Wake PC", actions::wake)
            return@PageScaffold
        }
        when (page) {
            "recap" -> {
                if (!agentAtLeast(state.version, DESK_AGENT)) Text("Update PC Agent to $DESK_AGENT or later")
                else Recap(ui.recap, actions)
            }
            "network", "selfTest" -> {
                if (!agentAtLeast(state.version, DESK_AGENT)) Text("Update PC Agent to $DESK_AGENT or later")
                else if (page == "network") NetworkTests(ui.network, actions)
                else SelfTest(ui.checks, actions)
            }
            "maintenance" -> {
                if (!enabled) {
                    Text("Unlock the PC and use PC Agent $DESK_AGENT or later")
                    return@PageScaffold
                }
                LocalInputTools(state, ui, actions)
                FamilyGroup("Windows theme", listOf(
                    { row -> FamilyRow(row, "Dark", "Apps and system") { actions.desk(Json.obj("action" to "theme", "light" to false)) } },
                    { row -> FamilyRow(row, "Light", "Apps and system") { actions.desk(Json.obj("action" to "theme", "light" to true)) } },
                ))
                Text("Some apps need to reopen before they pick up the new theme.")
                val focus = (ui.desk as? Fetch.Ready)?.value
                FamilyGroup("Do not disturb", listOf("quiet" to "Silence notifications", "playing" to "When playing a game").map { (key, title) ->
                    @Composable { row: RowPlace ->
                        if (focus?.optString("setting") == key) {
                            SwitchRow(row, title, "Windows Settings must stay visible", focus.optBoolean("enabled")) {
                                actions.desk(focusRule(key, it))
                            }
                        } else {
                            FamilyRow(row, title, "Open Windows Settings and read the switch", enabled = ui.desk != Fetch.Loading) {
                                actions.desk(focusRule(key))
                            }
                        }
                    }
                })
                Text("For games, expand the automatic rules in Notifications on the PC first.")
                FamilyGroup("Open Windows Settings on the PC", listOf(
                    "update" to "Windows Update", "history" to "Update history", "drivers" to "Optional updates",
                    "focus" to "Focus assist", "notifications" to "Notifications"
                ).map { (id, name) ->
                    @Composable { row: RowPlace -> FamilyRow(row, name, null) {
                        actions.desk(Json.obj("action" to "settings", "page" to id))
                    } }
                })
                when (val d = ui.desk) {
                    Fetch.Loading -> Text("Contacting the PC")
                    is Fetch.Failed -> Text(d.message)
                    else -> Unit
                }
            }
            "audit" -> RequestLog(ui, actions, state)
            "dashboard" -> {
                HeroCard {
                    Text(state.name, style = MaterialTheme.typography.headlineSmall)
                    Text("Screen stays on while this page is open")
                }
                state.monitor?.let { m ->
                    FamilyGroup("Performance", listOf(
                        { row -> FamilyRow(row, "CPU", "${m.cpuLoad} %") },
                        { row -> FamilyRow(row, "Memory", "${bytes(m.memoryUsed)} of ${bytes(m.memoryTotal)}") },
                        { row -> FamilyRow(row, "Graphics", m.gpu?.let { "${it.load} % · ${it.temp} °C" } ?: "Unavailable") },
                        { row -> FamilyRow(row, "Network", "Down ${bytes(m.netDown)}/s · Up ${bytes(m.netUp)}/s") },
                    ))
                }
                val scenes = ui.scenes.filter { it.pinned }
                if (scenes.isNotEmpty()) FamilyGroup("Pinned", scenes.map { scene ->
                    @Composable { row: RowPlace -> FamilyRow(row, scene.name, scene.summary()) { actions.runScene(scene) } }
                })
            }
            "couch" -> {
                val media = state.media
                val session = media?.sessions?.firstOrNull { it.id == media.current } ?: media?.sessions?.firstOrNull()
                HeroCard { Text(session?.title?.ifBlank { session.app } ?: "No media", style = MaterialTheme.typography.titleLarge) }
                if (session != null) {
                    for ((action, label, allowed) in listOf(
                        Triple(MediaAction.PLAY_PAUSE, if (session.playing) "Pause" else "Play", session.canPlayPause),
                        Triple(MediaAction.PREVIOUS, "Previous track", session.canPrevious),
                        Triple(MediaAction.NEXT, "Next track", session.canNext))) {
                        FamilyButton(label, { actions.media(action, session.id) }, Modifier.fillMaxWidth(), enabled = allowed)
                    }
                }
                state.sound?.let { sound ->
                    FamilyButton("Louder · ${sound.volume} %", { actions.volume((sound.volume + 5).coerceAtMost(100)) }, Modifier.fillMaxWidth())
                    FamilyButton("Quieter", { actions.volume((sound.volume - 5).coerceAtLeast(0)) }, Modifier.fillMaxWidth())
                    FamilyButton(if (sound.muted) "Unmute PC" else "Mute PC", { actions.mute(!sound.muted) }, Modifier.fillMaxWidth())
                }
            }
            "away" -> {
                HeroCard {
                    Text(state.name, style = MaterialTheme.typography.titleLarge)
                    Text(when (link.via) { Via.HOME -> "Home network"; Via.RELAY -> "PC Relay"; Via.TAILSCALE -> "Tailscale" })
                    Text(if (state.logon.screen != null) "Locked or signed out" else "Desktop is open")
                }
                FamilyButton("Lock and mute now", actions::panic, enabled = state.signedIn && state.logon.screen == null)
                val leaving = ui.scenes.firstOrNull { it.trigger == Trigger.LEAVE && it.steps == listOf(Step.Power(PowerAction.LOCK)) }
                FamilyGroup("Home Wi-Fi", listOf({ row ->
                    SwitchRow(row, "Lock when I leave", "Runs a scene when Android detects you left home. May take 15 minutes. Requires a connection to the PC.", leaving != null) {
                        if (leaving == null) {
                            val previous = ui.scenes.firstOrNull { it.trigger == null && it.at == null && it.name == "Lock when I leave" && it.steps == listOf(Step.Power(PowerAction.LOCK)) }
                            actions.saveScene(previous?.copy(trigger = Trigger.LEAVE) ?: Scene(Scenes.newId(), "Lock when I leave", listOf(Step.Power(PowerAction.LOCK)), pinned = false, trigger = Trigger.LEAVE))
                        }
                        else actions.saveScene(leaving.copy(trigger = null))
                    }
                }))
                FamilyButton("Lock PC", { actions.power(PowerAction.LOCK) }, enabled = state.signedIn && state.logon.screen == null)
                FamilyButton("Turn off display", { actions.screen(false) }, enabled = state.display != null)
                FamilyButton("Mute speakers", { actions.mute(true) }, enabled = state.sound != null)
            }
            else -> {
                if (page == "desk") FamilyGroup("Current status", deskChecks(state, ui.relay).map { (label, detail) ->
                    @Composable { row: RowPlace -> FamilyRow(row, label, detail) }
                })
                if (!enabled) {
                    Text(if (!agentAtLeast(state.version, DESK_AGENT)) "Update PC Agent to $DESK_AGENT or later" else "Unlock the PC first")
                    return@PageScaffold
                }
                when (val f = ui.desk) {
                    Fetch.Off, Fetch.Loading -> Text("Checking the desktop")
                    is Fetch.Failed -> Text(f.message)
                    is Fetch.Ready -> if (page == "omni") OmniChoices(f.value.optJSONObject("omni"), actions)
                    else {
                        val net = f.value.getJSONArray("adapters")
                        if (net.length() > 0) FamilyGroup("Network adapters", List(net.length()) { i ->
                            val adapter = net.getJSONObject(i)
                            val ips = adapter.getJSONArray("addresses")
                            val text = if (!adapter.getBoolean("up")) "Disconnected" else
                                (0 until ips.length()).joinToString { ips.getString(it) }.ifBlank { "No IPv4 address" };
                            @Composable { row: RowPlace -> FamilyRow(row, adapter.getString("name"), text) }
                        })
                        FamilyButton("Center pointer", { actions.desk(Json.obj("action" to "cursor")) })
                    }
                }
            }
        }
    }
}

@Composable
private fun OmniChoices(omni: JSONObject?, actions: Actions) {
    for ((group, label) in listOf("lighting" to "Lighting", "fans" to "Fans", "batteries" to "Peripheral batteries")) {
        val info = omni?.optJSONObject(group)
        val options = if (group == "batteries") omni?.optJSONArray(group) else info?.optJSONArray("choices")
        if (options == null || options.length() == 0) {
            HeroCard {
                Text(label, style = MaterialTheme.typography.titleMedium)
                Text(if (omni == null) "Needs Omni on the PC" else "No devices reported")
            }
        } else FamilyGroup(label, List(options.length()) { i ->
            @Composable { row: RowPlace ->
                if (group == "batteries") {
                    val b = options.optJSONObject(i)
                    FamilyRow(row, b?.optString("name") ?: "Device", b?.optInt("percent")?.takeIf { it in 0..100 }?.let { "$it %" } ?: "Unavailable")
                } else {
                    val value = options.optString(i)
                    FamilyRow(row, value, if (info?.optString("current") == value) "Selected" else null) {
                        actions.desk(omniPreset(group, value))
                    }
                }
            }
        })
    }
}

@Composable
private fun RequestLog(ui: Ui, actions: Actions, state: PcState) {
    if (!agentAtLeast(state.version, DESK_AGENT)) {
        Text("Update PC Agent to $DESK_AGENT or later")
        return
    }
    LaunchedEffect(Unit) { actions.audit() }
    Text("Last 100 change requests since the agent started. Excludes pairing and live streams. Contents stay private.")
    FamilyButton("Refresh", { actions.audit() }, glyph = Glyph.REFRESH, enabled = ui.audit != Fetch.Loading)
    when (val result = ui.audit) {
        Fetch.Off, Fetch.Loading -> Text("Reading the request log")
        is Fetch.Failed -> Text(result.message)
        is Fetch.Ready -> {
            val rows = result.value.getJSONArray("requests")
            if (rows.length() == 0) Text("No recent requests")
            else FamilyGroup("Newest first", List(rows.length()) { i ->
                val r = rows.getJSONObject(i)
                val status = r.getInt("status")
                val time = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(r.getLong("time") * 1000))
                val label = r.getString("method") + " " + r.getString("path")
                val detail = r.getString("phone") + " · $time · HTTP $status"
                @Composable { row: RowPlace -> FamilyRow(row, label, detail, danger = status >= 400) }
            })
        }
    }
}

internal fun deviceMac(text: String): String? {
    val mac = text.trim().lowercase().replace(":", "").replace("-", "")
    return mac.takeIf { it.matches(Regex("[a-f0-9]{12}")) && it != "000000000000" && it.take(2).toInt(16) and 1 == 0 }
}

@Composable
internal fun WakeDevicePage(actions: Actions, back: () -> Unit) {
    var value by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue("")) }
    val mac = deviceMac(value.text)
    PageScaffold("Wake another device", back) {
        Text("Enter the wired MAC address of a TV, NAS or another device on your home network. Enable Wake-on-LAN on that device first.")
        FamilyTextField(value, { value = it }, "MAC address", singleLine = true, autoCorrect = false)
        FamilyButton("Send wake packet", { mac?.let(actions::wakeDeviceMac) }, enabled = mac != null)
        Text("The relay can confirm that it sent the packet. It cannot check whether this device woke up.")
    }
}
