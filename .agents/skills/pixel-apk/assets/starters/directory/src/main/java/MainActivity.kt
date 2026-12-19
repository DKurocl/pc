package @PACKAGE@

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import ua.olex.family.*

internal data class Device(val id: String, val label: String, val kind: String)

// Synthetic directory for the starter. Integrations supply stable IDs and real entries here.
internal val sampleDevices = listOf(
    Device("desk", "Desk speaker", "Speaker"), Device("kitchen", "Kitchen speaker", "Speaker"),
    Device("studio", "Studio headphones", "Headphones"), Device("watch", "Travel watch", "Watch"),
    Device("keyboard", "Wireless keyboard", "Keyboard"), Device("buds", "Workout earbuds", "Headphones"),
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val store = getSharedPreferences("device-labels", MODE_PRIVATE)
        val devices = mutableStateListOf<Device>().apply {
            addAll(sampleDevices.map { it.copy(label = store.getString(it.id, it.label) ?: it.label) })
        }
        val reveal = RevealState(start = 1f)
        SplashHandoff.install(this, reveal)
        setContent {
            FamilyTheme {
                DeviceDirectory(stringResource(R.string.app_name), devices, { id, label ->
                    val index = devices.indexOfFirst { it.id == id }
                    if (index >= 0) {
                        store.edit().putString(id, label).apply()
                        devices[index] = devices[index].copy(label = label)
                    }
                }, Modifier.splashReveal(reveal))
            }
        }
    }
}

@Composable
internal fun DeviceDirectory(title: String, devices: List<Device>, rename: (String, String) -> Unit, modifier: Modifier = Modifier) {
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var requestKeyboard by remember { mutableStateOf(false) }
    val browseList = rememberLazyListState()
    val resultList = rememberLazyListState()
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val messages = remember { Messages() }
    val latestDevices by rememberUpdatedState(devices)
    val latestRename by rememberUpdatedState(rename)
    fun closeSearch() {
        keyboard?.hide()
        focus.clearFocus()
        query = ""
        searching = false
        requestKeyboard = false
    }
    BackHandler(enabled = selected == null && searching) { closeSearch() }
    LaunchedEffect(selected, devices.any { it.id == selected }) {
        if (selected != null && devices.none { it.id == selected }) selected = null
    }
    Box(modifier.fillMaxSize()) {
        PageHost(selected, { null }, { if (it == null) 0 else 1 }, { selected = null }) { id ->
            if (id == null) {
                val term = query.trim()
                val shown = if (!searching || term.isEmpty()) devices else devices.filter {
                    it.label.contains(term, ignoreCase = true) || it.kind.contains(term, ignoreCase = true)
                }
                val list = if (searching) resultList else browseList
                Column(Modifier.fillMaxSize().background(Surfaces.page).safeDrawingPadding().imePadding()) {
                    DirectorySearch("Search devices", query, searching, {
                        query = it
                        resultList.requestScrollToItem(0)
                    }, {
                        resultList.requestScrollToItem(0)
                        searching = true
                        requestKeyboard = true
                    }, ::closeSearch, Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag("search-entry"),
                        requestKeyboard = requestKeyboard, onKeyboardRequested = { requestKeyboard = false })
                    if (shown.isEmpty()) {
                        if (devices.isEmpty()) EmptyState(Glyph.SEARCH, "No devices yet", "Saved devices appear here.")
                        else EmptyState(Glyph.SEARCH, "No matches", "Try another name or device type.",
                            action = "Clear search", onAction = { query = ""; requestKeyboard = true })
                    } else LazyColumn(state = list, modifier = Modifier.weight(1f).testTag("device-list"),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        itemsIndexed(shown, key = { _, item -> item.id }) { index, item ->
                            FamilyRow(RowPlace(index == 0, index == shown.lastIndex), item.label, item.kind,
                                leading = { EntryIcon(when (item.kind) {
                                    "Speaker" -> Glyph.SPEAKER
                                    "Watch" -> Glyph.WATCH
                                    "Keyboard" -> Glyph.KEYBOARD
                                    "Headphones" -> Glyph.HEADPHONES
                                    else -> Glyph.BLUETOOTH
                                }) }) {
                                focus.clearFocus()
                                keyboard?.hide()
                                selected = item.id
                            }
                        }
                    }
                }
            } else {
                devices.firstOrNull { it.id == id }?.let { device ->
                    DeviceDetail(device, { selected = null }) { label ->
                        val previous = device.label
                        rename(id, label)
                        messages.show("Device renamed", "Undo") {
                            if (latestDevices.any { it.id == id && it.label == label }) latestRename(id, previous)
                        }
                    }
                }
            }
        }
        Box(Modifier.align(androidx.compose.ui.Alignment.BottomCenter).navigationBarsPadding().imePadding()) {
            MessageHost(messages)
        }
    }
}

@Composable
private fun DeviceDetail(device: Device, back: () -> Unit, save: (String) -> Unit) {
    var editing by rememberSaveable(device.id) { mutableStateOf(false) }
    var draft by rememberSaveable(device.id) { mutableStateOf("") }
    PageScaffold(device.label, back) {
        FamilyGroup("Device", listOf(
            { place -> FamilyRow(place, "Type", device.kind) },
            { place -> FamilyRow(place, "Rename", device.label, leading = { EntryIcon(Glyph.EDIT) }) {
                draft = device.label
                editing = true
            } },
        ))
    }
    if (editing) {
        val requester = remember { FocusRequester() }
        FamilyDialog(title = "Rename device", onDismiss = { editing = false },
            content = { OutlinedTextField(draft, { draft = it }, Modifier.fillMaxWidth().focusRequester(requester),
                label = { Text("Device name") }, singleLine = true) },
            confirmButton = { FamilyButton("Save", {
                save(draft.trim())
                editing = false
            }, enabled = draft.isNotBlank() && draft.trim() != device.label) },
            dismissButton = { FamilyButton("Cancel", { editing = false }, kind = ButtonKind.TEXT) })
        LaunchedEffect(Unit) { requester.requestFocus() }
    }
}
