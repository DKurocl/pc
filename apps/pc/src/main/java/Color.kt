package ua.olex.pc

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import org.json.JSONObject
import ua.olex.family.*

data class DisplayColor(
    val monitor: String, val hdr: Boolean, val current: String?, val profiles: List<String>?,
    val gsync: String?, val vsync: String?, val vrr: String?,
) {
    fun choose(name: String): String? = if (name in profiles.orEmpty())
        Json.obj("monitor" to monitor, "hdr" to hdr, "profile" to name) else null

    companion object {
        fun parse(data: String): DisplayColor {
            val obj = JSONObject(data)
            fun text(key: String) = if (obj.isNull(key)) null else obj.getString(key)
            return DisplayColor(obj.getString("monitor"), obj.getBoolean("hdr"), text("current"),
                obj.optJSONArray("profiles")?.let { a -> List(a.length()) { a.getString(it) } },
                text("gsync"), text("vsync"), text("vrr"))
        }
    }
}

internal fun syncMode(value: String?): String = when (value) {
    "off" -> "Off"
    "on", "enabled" -> "On"
    "active" -> "Active"
    "unsupported" -> "Unsupported"
    "fullscreen" -> "Full screen only"
    "windowed" -> "Windowed and full screen"
    "app" -> "Controlled by each app"
    "half" -> "Half refresh rate"
    "third" -> "One third of refresh rate"
    "quarter" -> "One quarter of refresh rate"
    "fast" -> "Fast"
    else -> "Unavailable"
}

@Composable
internal fun ColorPage(ui: Ui, actions: Actions, back: () -> Unit) {
    val link = ui.link as? Link.Online
    val state = link?.state
    val problem = when {
        state == null -> "Connect to the PC first."
        !agentAtLeast(state.version, COLOR_AGENT) -> "Update PC Agent to $COLOR_AGENT or later."
        !state.signedIn -> "Sign in on the PC."
        else -> null
    }
    val refresh = { actions.color(null) }
    LaunchedEffect(link?.address, problem, state?.display?.hdr) { if (problem == null) refresh() }
    PageScaffold("Color and sync", back, actions = {
        if (problem == null) HeaderAction(Glyph.REFRESH, "Refresh", refresh)
    }) {
        if (problem != null) {
            EmptyState(Glyph.TV, "Display unavailable", problem)
            return@PageScaffold
        }
        when (val read = ui.color) {
            Fetch.Off, Fetch.Loading -> HeroCard { androidx.compose.material3.Text("Checking display settings") }
            is Fetch.Failed -> EmptyState(Glyph.TV, "Could not read display settings", read.message,
                action = "Try again", onAction = refresh)
            is Fetch.Ready -> {
                val d = read.value
                FamilyGroup(d.monitor, listOf(
                    { p -> FamilyRow(p, if (d.hdr) "HDR profile" else "SDR profile", d.current ?: when {
                        d.profiles == null -> "Windows did not report profiles"
                        d.profiles.isEmpty() -> "No profiles assigned in Windows"
                        else -> "Windows default"
                    }) },
                ))
                if (!d.profiles.isNullOrEmpty()) FamilyGroup("Color profile", d.profiles.map { name ->
                    @Composable { p: RowPlace ->
                        FamilyRow(p, name, null, selected = name == d.current, highlighted = name == d.current,
                            trailing = { if (name == d.current) Symbol(Glyph.CHECK) }) {
                            if (name != d.current) actions.color(name)
                        }
                    }
                })
                if (d.gsync != null || d.vsync != null || d.vrr != null) FamilyGroup("NVIDIA", listOf(
                    { p -> FamilyRow(p, "G-Sync", syncMode(d.gsync)) },
                    { p -> FamilyRow(p, "V-Sync", syncMode(d.vsync)) },
                    { p -> FamilyRow(p, "Variable refresh rate", syncMode(d.vrr)) },
                ))
            }
        }
    }
}
