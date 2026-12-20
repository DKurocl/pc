package ua.olex.pc

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.json.JSONObject
import ua.olex.family.*

const val DEVICES_AGENT = "1.17.0"

enum class DeviceCategory(val key: String, val title: String, val empty: String) {
    AUDIO("audio", "Audio", "No audio endpoints"),
    POWER("ups", "Backup power", "Windows reports no UPS"),
    PRINTERS("printers", "Printers", "No local print queues"),
    DISPLAYS("displays", "Displays", "No active displays"),
    BLUETOOTH("bluetooth", "Classic Bluetooth", "No saved devices reported"),
}

enum class DeviceAction(val wire: String, val category: DeviceCategory, val label: String, val warning: String) {
    CONNECT("connect", DeviceCategory.AUDIO, "Connect", "Windows will try to connect this Bluetooth audio output. It may take a few seconds."),
    DISCONNECT("disconnect", DeviceCategory.AUDIO, "Disconnect", "Audio playing on the PC may switch to its speakers."),
    PRINTER("defaultPrinter", DeviceCategory.PRINTERS, "Set as default", "New print jobs will use this printer by default. Queued jobs stay where they are."),
    SHUTDOWN("autoShutdown", DeviceCategory.POWER, "Enable auto shutdown", "Windows will shut down at the critical battery level. Unsaved work may be lost. This changes the active power plan for all batteries."),
    HIBERNATE("autoHibernate", DeviceCategory.POWER, "Use hibernation", "Windows will hibernate at the critical battery level. This changes the active power plan for all batteries."),
}

data class PcDevice(val id: String, val name: String, val detail: String, val action: DeviceAction?) {
    fun confirmed(): String {
        val command = checkNotNull(action)
        return Json.obj("id" to id, "action" to command.wire, "confirmed" to true)
    }
}

data class DeviceInventory(val groups: Map<DeviceCategory, List<PcDevice>?>) {
    fun allows(item: PcDevice) = item.action != null && groups[item.action.category]?.contains(item) == true
}

internal fun parseDevices(text: String): DeviceInventory {
    val data = JSONObject(text)
    return DeviceInventory(DeviceCategory.entries.associateWith { category ->
        val list = data.optJSONArray(category.key) ?: return@associateWith null
        List(list.length()) { i ->
            val row = list.getJSONObject(i)
            val id = row.optString("id")
            val action = DeviceAction.entries.singleOrNull {
                it.category == category && it.wire == row.optString("action") && id.matches(Regex("[0-9a-f]{16}"))
            }
            PcDevice(id, row.getString("name"), row.getString("detail"), action)
        }
    })
}

internal fun devicesIssue(state: PcState?) = when {
    state == null -> "Connect to the PC"
    !agentAtLeast(state.version, DEVICES_AGENT) -> "Update PC Agent to $DEVICES_AGENT or later"
    !state.signedIn -> "Sign in on the PC"
    else -> null
}

@Composable
internal fun DevicesPage(ui: Ui, actions: Actions, back: () -> Unit) {
    val link = ui.link as? Link.Online
    val issue = devicesIssue(link?.state)
    val refresh = { actions.devices(null) }
    var confirm by remember(link?.address, issue, ui.devices) { mutableStateOf<PcDevice?>(null) }
    LaunchedEffect(link?.address, issue) { if (issue == null) refresh() }
    PageScaffold("PC devices", back) {
        if (issue != null) {
            EmptyState(Glyph.BLUETOOTH, "Unavailable", issue)
            return@PageScaffold
        }
        when (val result = ui.devices) {
            Fetch.Loading, Fetch.Off -> HeroCard(container = Surfaces.card) {
                Text("Checking devices", style = MaterialTheme.typography.titleMedium)
            }
            is Fetch.Failed -> EmptyState(Glyph.BLUETOOTH, "Could not read devices", result.message,
                action = "Refresh", onAction = refresh)
            is Fetch.Ready -> {
                Text("Connect and disconnect are available for supported Bluetooth audio outputs.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FamilyButton("Refresh", refresh, glyph = Glyph.REFRESH)
                for (category in DeviceCategory.entries) {
                    val rows = result.value.groups[category]
                    if (rows.isNullOrEmpty()) {
                        FamilyGroup(category.title, listOf({ place ->
                            FamilyRow(place, if (rows == null) "Could not read from Windows" else category.empty, null)
                        }))
                    } else {
                        FamilyGroup(category.title, rows.map { device ->
                            @Composable { place: RowPlace ->
                                val label = device.action?.label
                                if (label == null) FamilyRow(place, device.name, device.detail)
                                else FamilyRow(place, device.name, "${device.detail} · $label") { confirm = device }
                            }
                        })
                    }
                }
            }
        }
    }
    confirm?.let { item ->
        val action = item.action ?: return@let
        FamilyDialog("${action.label}?", { confirm = null },
            confirmButton = { FamilyButton(action.label, { confirm = null; actions.devices(item) }, kind = ButtonKind.TEXT) },
            dismissButton = { FamilyButton("Cancel", { confirm = null }, kind = ButtonKind.TEXT) }) {
            Text("${item.name}\n${item.detail}\n\n${action.warning}")
        }
    }
}
