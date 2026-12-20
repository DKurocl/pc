package ua.olex.pc

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import ua.olex.family.*

private const val LIMIT = 1024 * 1024

data class SettingsFile(val scenes: List<Scene>, val keys: Map<String, List<Hotkey>>, val speed: Float,
    val lockMedia: Boolean, val mute: Boolean) {
    fun encode(): String = JSONObject().put("format", "pc-settings-1").put("speed", speed.toDouble())
        .put("lockMedia", lockMedia).put("muteListening", mute)
        .put("scenes", JSONArray(Scenes.encode(scenes))).put("hotkeys", JSONObject(Hotkeys.encode(keys))).toString()

    companion object {
        fun parse(bytes: ByteArray): SettingsFile {
            require(bytes.size <= LIMIT)
            val json = JSONObject(String(bytes, Charsets.UTF_8))
            require(json.getString("format") == "pc-settings-1")
            val list = json.getJSONArray("scenes")
            val keys = json.getJSONObject("hotkeys")
            val scenes = Scenes.decode(list.toString())
            val own = Hotkeys.decode(keys.toString())
            val speed = json.getDouble("speed").toFloat()
            require(speed in 0.5f..4f && scenes.size == list.length() && scenes.size <= 500 && keys.length() == own.size)
            require(scenes.map { it.id }.distinct().size == scenes.size)
            scenes.forEachIndexed { i, s ->
                require(s.id.matches(Regex("[A-Za-z0-9_-]{1,64}")) && s.name.isNotBlank() && s.steps.isNotEmpty())
                require(s.steps.size == list.getJSONObject(i).getJSONArray("steps").length())
            }
            require(own.values.flatten().all { it.mods in 0..15 && it.vk in 1..255 })
            return SettingsFile(scenes, own, speed, json.getBoolean("lockMedia"), json.getBoolean("muteListening"))
        }
    }
}

@Composable
internal fun SettingsFilePage(ui: Ui, actions: Actions, back: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val resolver = context.contentResolver
    var note by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<SettingsFile?>(null) }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            val file = SettingsFile(ui.scenes, ui.hotkeys, ui.speed, ui.lockMedia, Store(context).muteListening())
            note = withContext(Dispatchers.IO) {
                runCatching {
                    val data = file.encode().toByteArray()
                    SettingsFile.parse(data)
                    checkNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(data) }
                    "Settings saved"
                }.getOrDefault("Could not save settings")
            }
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            pending = withContext(Dispatchers.IO) {
                runCatching { checkNotNull(resolver.openInputStream(uri)).use { SettingsFile.parse(it.readNBytes(LIMIT + 1)) } }.getOrNull()
            }
            note = if (pending == null) "Choose a PC settings file up to 1 MB" else null
        }
    }
    PageScaffold("Transfer settings", back) {
        HeroCard {
            Text("${ui.scenes.size} scenes · ${ui.hotkeys.values.sumOf { it.size }} shortcuts")
            Text("Includes pointer speed, lock screen media and the listening preference. Pairings, clipboard history and PC data stay on their devices.")
        }
        Text("The file is plain text. Scene steps may contain private messages. Keep it somewhere you trust.")
        FamilyButton("Export settings", { create.launch("pc-settings.json") }, glyph = Glyph.DOWNLOAD)
        FamilyButton("Import settings", { pick.launch(arrayOf("application/json", "text/plain")) }, glyph = Glyph.STORAGE)
        note?.let { Text(it) }
        pending?.let { file ->
            Text("Review before replacing your settings. Only import your own files. Imported schedules and automatic triggers will be disabled.")
            if (file.scenes.isNotEmpty()) FamilyGroup("Imported scenes", file.scenes.map { scene ->
                @Composable { row: RowPlace -> FamilyRow(row, scene.name, scene.steps.joinToString { it.label() }) }
            })
            FamilyButton("Replace settings", {
                actions.restoreSettings(file)
                pending = null
                note = "Settings restored. Review each scene before running it."
            })
            FamilyButton("Cancel", { pending = null })
        }
    }
}
