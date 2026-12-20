package ua.olex.pc

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import org.json.JSONObject
import ua.olex.family.*
import java.util.Locale

internal fun testCapabilities(call: (String) -> ByteArray): List<Pair<String, String?>> {
    val checks = listOf("state" to "Secure connection", "info" to "Hardware", "power/history" to "Power history",
        "health" to "Performance", "keyboard" to "Keyboard", "display/modes" to "Display modes",
        "monitors" to "Monitor controls", "display/color" to "Color profiles", "devices" to "PC devices",
        "windows" to "Open windows", "processes" to "Running apps", "startup" to "Startup programs",
        "services" to "Services", "tasks" to "Scheduled tasks", "games" to "Steam library",
        "game-tools" to "Game tools", "backup" to "Backup status", "repairs" to "Windows repairs",
        "desk" to "Desktop tools", "updates" to "Update catalog", "privacy" to "Privacy report", "journal" to "Windows events", "audit" to "Recent requests")
    return checks.map { (path, label) ->
        val issue = try {
            val json = String(call("/v1/$path")).trim()
            val reply = org.json.JSONTokener(json).nextValue()
            require(reply is JSONObject || reply is org.json.JSONArray)
            null
        } catch (e: AgentError) {
            if (e.status == 401) throw e
            e.message
        } catch (_: Exception) { "No valid reply" }
        label to issue
    }
}

@Composable
internal fun SelfTest(result: Fetch<List<Pair<String, String?>>>, actions: Actions) {
    Text("Read-only checks. Unlock the PC to test desktop controls. No settings will change.")
    FamilyButton("Run checks", actions::selfTest, enabled = result != Fetch.Loading)
    when (result) {
        Fetch.Loading -> Text("Testing the PC")
        Fetch.Off -> Unit
        is Fetch.Failed -> Text(result.message)
        is Fetch.Ready -> FamilyGroup("Last run", result.value.map { (label, issue) ->
            @Composable { row: RowPlace ->
                FamilyRow(row, label, issue, trailing = {
                    Text(if (issue == null) "Pass" else "Failed",
                        color = if (issue == null) Status.good().ink else MaterialTheme.colorScheme.error)
                })
            }
        })
    }
}

internal fun networkRows(v: JSONObject): List<Pair<String, String>> = when {
    v.has("devices") -> v.getJSONArray("devices").let { a ->
        List(a.length()) { i ->
            val d = a.getJSONObject(i)
            d.getString("ip") to ((if (d.getBoolean("reachable")) "Reachable" else "Cached") + " · " + d.getString("mac"))
        }.ifEmpty { listOf("No cached devices" to "Only private IPv4 neighbors appear here") }
    }
    v.has("apps") -> v.getJSONArray("apps").let { a ->
        listOf("IPv4 TCP traffic" to ("Sampled " + v.getInt("sampled") + " of " + v.getInt("eligible") + " connections")) +
            List(a.length()) { i ->
                val d = a.getJSONObject(i)
                d.getString("name") to String.format(Locale.US, "%.1f KiB/s down · %.1f KiB/s up", d.getLong("down") / 1024.0, d.getLong("up") / 1024.0)
            }
    }
    v.has("bytes") -> listOf(String.format(Locale.US, "%.1f Mbps", v.getLong("bytes") * 0.008 / v.getLong("ms").coerceAtLeast(1)) to "PC download including connection time")
    else -> {
        val a = v.getJSONArray("times")
        val sent = v.getInt("sent").coerceAtLeast(1)
        val times = List(a.length()) { a.getInt(it) }
        val summary = if (times.isEmpty()) "No reply" else String.format(Locale.US, "%.1f ms average", times.average())
        listOf(v.getString("ip") to "$summary · ${100 - times.size * 100 / sent}% loss")
    }
}

@Composable
internal fun NetworkTests(result: Fetch<JSONObject>, actions: Actions) {
    var ip by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue()) }
    val ready = result != Fetch.Loading
    when (result) {
        Fetch.Loading -> Text("Checking from the PC")
        Fetch.Off -> Unit
        is Fetch.Failed -> Text(result.message)
        is Fetch.Ready -> {
            val rows = runCatching { networkRows(result.value) }.getOrDefault(listOf("Invalid response" to "Try again"))
            FamilyGroup("Last check", rows.map { (label, detail) ->
                @Composable { row: RowPlace -> FamilyRow(row, label, detail) }
            })
        }
    }
    FamilyGroup("From Windows", listOf(
        { row -> FamilyRow(row, "Home devices", "Read the neighbor cache. Cached devices may be offline.", enabled = ready) { actions.network("local") } },
        { row -> FamilyRow(row, "App traffic", "Sample active IPv4 TCP connections for one second", enabled = ready) { actions.network("traffic") } },
        { row -> FamilyRow(row, "Test download speed", "Download 8 MiB from Cloudflare on the PC", enabled = ready) { actions.network("speed") } }
    ))
    FamilyTextField(ip, { if (it.text.length <= 15) ip = it }, "Game server IPv4 address", singleLine = true, autoCorrect = false)
    FamilyButton("Send 5 pings", { actions.network("ping", ip.text) }, enabled = ready && ip.text.isNotBlank())
    Text("Use a public address. Some servers block ping even when the game is online.")
}
