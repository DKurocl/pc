package ua.olex.pc

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import ua.olex.family.*

const val MODES_AGENT = "1.16.0"

data class Resolution(val width: Int, val height: Int) {
    val label get() = "$width x $height"
}

data class ModeTrial(val id: String, val remainingMs: Long)

data class DisplayModes(
    val resolution: Resolution, val hz: Int, val rotation: Int, val resolutions: List<Resolution>,
    val scale: Int?, val scales: List<Int>, val multiple: Boolean, val projection: String?, val trial: ModeTrial?,
) {
    val summary get() = listOfNotNull(resolution.label, "$hz Hz", "$rotation°", scale?.let { "$it%" },
        projections[projection]).joinToString(" \u00b7 ")

    companion object {
        fun parse(text: String): DisplayModes {
            val root = JSONObject(text)
            val sizes = root.getJSONArray("resolutions")
            val scales = root.getJSONArray("scales")
            return DisplayModes(
                Resolution(root.getInt("width"), root.getInt("height")), root.getInt("hz"), root.getInt("rotation"),
                List(sizes.length()) { i -> sizes.getJSONArray(i).let { Resolution(it.getInt(0), it.getInt(1)) } },
                if (root.isNull("scale")) null else root.getInt("scale"), List(scales.length()) { scales.getInt(it) },
                root.getBoolean("multiple"), if (root.isNull("projection")) null else root.getString("projection"),
                root.optJSONObject("trial")?.let { ModeTrial(it.getString("id"), it.getLong("remainingMs").coerceIn(0L, 20_000L)) },
            )
        }
    }
}

sealed interface ModeChange {
    fun json(): String

    data class Size(val value: Resolution) : ModeChange {
        override fun json() = Json.obj("action" to "resolution", "width" to value.width, "height" to value.height)
    }
    data class Rotate(val degrees: Int) : ModeChange {
        override fun json() = Json.obj("action" to "rotation", "degrees" to degrees)
    }
    data class Scale(val percent: Int) : ModeChange {
        override fun json() = Json.obj("action" to "scale", "percent" to percent)
    }
    data class Project(val mode: String) : ModeChange {
        override fun json() = Json.obj("action" to "projection", "mode" to mode)
    }
    data class Confirm(val id: String, val keep: Boolean) : ModeChange {
        override fun json() = Json.obj("action" to "confirm", "id" to id, "keep" to keep)
    }
}

internal fun Agent.modes(change: ModeChange?): DisplayModes {
    val path = "/v1/display/modes"
    val data = if (change == null) call("GET", path) else call("POST", path, change.json(), readMs = 12_000)
    return DisplayModes.parse(String(data))
}

private val projections = linkedMapOf("internal" to "PC screen only", "clone" to "Duplicate",
    "extend" to "Extend", "external" to "Second screen only")
private val rotations = listOf(0, 90, 180, 270)

@Composable
internal fun ModesPage(ui: Ui, actions: Actions, back: () -> Unit) {
    val state = (ui.link as? Link.Online)?.state
    val unavailable = when {
        state == null -> "The PC is not answering"
        !state.signedIn -> "Sign in on the PC"
        !agentAtLeast(state.version, MODES_AGENT) -> "Update PC Agent to $MODES_AGENT or later"
        else -> null
    }
    val refresh = { actions.modes(null) }
    LaunchedEffect(unavailable) { if (unavailable == null) refresh() }
    val preview = (ui.modes as? Fetch.Ready)?.value?.trial
    // A preview gets its own scroll so Keep and Revert are visible after selecting a mode far down the list.
    key(preview?.id) {
        PageScaffold("Display modes", back, actions = {
            if (unavailable == null && ui.modes != Fetch.Loading) HeaderAction(Glyph.REFRESH, "Refresh", refresh)
        }) {
            if (unavailable != null) {
                EmptyState(Glyph.TV, unavailable, "Display modes are read from Windows.")
                return@PageScaffold
            }
            when (val f = ui.modes) {
                Fetch.Off, Fetch.Loading -> HeroCard(container = Surfaces.card) {
                    Text("Checking the display", style = MaterialTheme.typography.titleMedium)
                }
                is Fetch.Failed -> EmptyState(Glyph.TV, "Could not check the display", f.message,
                    action = "Try again", onAction = refresh)
                is Fetch.Ready -> if (preview != null) ConfirmMode(f.value, preview, actions)
                    else ModeOptions(f.value, actions)
            }
        }
    }
}

@Composable
private fun ConfirmMode(m: DisplayModes, trial: ModeTrial, actions: Actions) {
    var seconds by remember(trial) { mutableIntStateOf(((trial.remainingMs + 999) / 1000).toInt()) }
    // Windows owns the deadline and restores the display even if this phone goes away.
    LaunchedEffect(trial) {
        withContext(Dispatchers.Default) {
            val start = System.nanoTime()
            while (seconds > 0) {
                delay(200)
                val left = trial.remainingMs - (System.nanoTime() - start) / 1_000_000
                seconds = ((left.coerceAtLeast(0L) + 999) / 1000).toInt()
            }
            delay(250)
        }
        actions.modes(null)
    }
    HeroCard {
        Text("Keep these settings?", style = MaterialTheme.typography.titleLarge)
        Text(m.summary, style = MaterialTheme.typography.bodyLarge)
        Text("Windows will restore the previous settings in $seconds s.", style = MaterialTheme.typography.bodyMedium)
    }
    FamilyButton("Keep changes", { actions.modes(ModeChange.Confirm(trial.id, true)) },
        Modifier.fillMaxWidth(), kind = ButtonKind.PRIMARY, enabled = seconds > 0)
    FamilyButton("Revert", { actions.modes(ModeChange.Confirm(trial.id, false)) }, Modifier.fillMaxWidth())
}

@Composable
private fun ModeOptions(m: DisplayModes, actions: Actions) {
    HeroCard {
        Text(m.summary, style = MaterialTheme.typography.titleLarge)
        Text("Try a change for 20 seconds. Keep it from this phone or the PC will switch back.",
            style = MaterialTheme.typography.bodyMedium)
    }
    GroupTitle("Rotation")
    ConnectedChoice(rotations.map { "$it°" }, rotations.indexOf(m.rotation), { actions.modes(ModeChange.Rotate(rotations[it])) })
    if (m.scale != null && m.scales.size > 1) {
        GroupTitle("Scale")
        ConnectedChoice(m.scales.map { "$it%" }, m.scales.indexOf(m.scale), { actions.modes(ModeChange.Scale(m.scales[it])) })
    }
    if (m.multiple) {
        GroupTitle("Projection")
        ConnectedChoice(projections.values.toList(), projections.keys.indexOf(m.projection),
            { actions.modes(ModeChange.Project(projections.keys.elementAt(it))) })
    } else {
        FamilyGroup(null, listOf({ place -> FamilyRow(place, "Projection", "Connect a second display to the PC") }))
    }
    GroupTitle("Resolution")
    ConnectedChoice(m.resolutions.map { it.label }, m.resolutions.indexOf(m.resolution),
        { actions.modes(ModeChange.Size(m.resolutions[it])) })
}
