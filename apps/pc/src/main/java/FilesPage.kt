package ua.olex.pc

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ua.olex.family.*

internal data class PcFolder(val id: String, val title: String, val sort: String = "name", val page: Int = 0)
internal val filesHome = PcFolder("home", "Files")
internal val cameraRoll = PcFolder("camera", "Camera Roll", "newest")
private val places = listOf(PcFolder("downloads", "Downloads", "newest"), PcFolder("recent", "Recent files", "newest"),
    PcFolder("screenshots", "Screenshots", "newest"), PcFolder("videos", "Videos", "newest"), cameraRoll)
private val sorts = linkedMapOf("name" to "Name", "newest" to "Newest", "largest" to "Largest")

internal sealed interface FileEvent {
    data class Browse(val folder: PcFolder, val push: Boolean) : FileEvent
    data class Pick(val file: PcItem) : FileEvent
    data object Camera : FileEvent
    data object Open : FileEvent
    data object Save : FileEvent
    data object Recycle : FileEvent
    data object Refresh : FileEvent
    data object Cancel : FileEvent
}

private fun issue(state: PcState?) = when {
    state == null -> "Connect to the PC"
    !agentAtLeast(state.version, FILES_AGENT) -> "Update PC Agent to $FILES_AGENT or later"
    !state.signedIn || state.logon.screen != null -> "Unlock the PC to browse files"
    else -> null
}

@Composable
internal fun FilesPage(ui: Ui, back: () -> Unit) {
    val context = LocalContext.current
    val paired = ui.paired
    val link = ui.link as? Link.Online
    val unavailable = issue(link?.state)
    if (unavailable != null || paired == null || link == null) {
        PageScaffold("Files", back) {
            EmptyState(Glyph.STORAGE, "Files unavailable", unavailable ?: "Pair the PC first")
        }
        return
    }
    key(paired.fingerprint, link.address) {
        val scope = rememberCoroutineScope()
        val agent = remember { lazy { Store(context).pc(paired, link.address) } }
        var stack by remember { mutableStateOf(listOf(filesHome)) }
        val folder = stack.last()
        var files by remember { mutableStateOf<Fetch<FileListing>>(Fetch.Off) }
        var selected by remember { mutableStateOf<PcItem?>(null) }
        var refresh by remember { mutableIntStateOf(0) }
        var note by remember { mutableStateOf<String?>(null) }
        var transfer by remember { mutableStateOf<Job?>(null) }
        var progress by remember { mutableStateOf<Long?>(null) }
        LaunchedEffect(folder, refresh) {
            files = Fetch.Loading
            files = try {
                withContext(Dispatchers.IO) {
                    Fetch.Ready(FileListing.parse(String(agent.value.files(FilesWire.list(folder.id, folder.sort, folder.page)))))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Fetch.Failed((e as? AgentError)?.message ?: "The PC could not open this folder")
            }
        }
        val up = {
            note = null
            when {
                transfer != null -> transfer?.cancel()
                selected != null -> selected = null
                stack.size > 1 -> stack = stack.dropLast(1)
                else -> back()
            }
            Unit
        }
        BackHandler(selected != null || stack.size > 1 || transfer != null, up)
        key(folder, selected?.id) {
            FilesContent(folder, files, selected, transfer != null, progress, note, up) { event ->
                if (event == FileEvent.Cancel) transfer?.cancel()
                if (transfer != null) return@FilesContent
                note = null
                val file = selected
                when (event) {
                    is FileEvent.Browse -> {
                        files = Fetch.Loading
                        stack = (if (event.push) stack else stack.dropLast(1)) + event.folder
                    }
                    is FileEvent.Pick -> selected = event.file
                    FileEvent.Refresh -> refresh++
                    FileEvent.Camera -> if (folder.id == cameraRoll.id && file == null) {
                        transfer = scope.launch {
                            try {
                                withContext(Dispatchers.IO) { agent.value.files(FilesWire.camera()) }
                                note = "Answer the request on the PC. After taking a photo, refresh and select it."
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                note = (e as? AgentError)?.message ?: "Check the Camera request on the PC."
                            } finally {
                                transfer = null
                            }
                        }
                    }
                    FileEvent.Open -> if (file != null) {
                        runCatching { PcFileProvider.open(context, paired, link.address, file) }
                            .onFailure { note = "No viewer available. Save the file to Downloads instead." }
                    }
                    FileEvent.Save, FileEvent.Recycle -> if (file != null) {
                        val saving = event == FileEvent.Save
                        val photos = (folder.id == "screenshots" || folder.id == cameraRoll.id) && file.mime.startsWith("image/")
                        progress = if (saving) 0L else null
                        transfer = scope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    if (saving) savePcFile(context, agent.value, file, photos) { progress = it }
                                    else agent.value.files(FilesWire.recycle(file.id))
                                }
                                if (saving) {
                                    note = if (photos) "Saved to Pictures/PC" else "Saved to Downloads/PC"
                                    if (Store(context).healthAlerts()) HealthAlerts.notify(context, "File saved on the phone")
                                } else {
                                    selected = null
                                    note = "Moved to the PC's Recycle Bin"
                                    refresh++
                                }
                            } catch (e: CancellationException) {
                                note = if (saving) "Download canceled" else "Refresh to check the PC"
                                throw e
                            } catch (e: Exception) {
                                note = (e as? AgentError)?.message ?: "Could not complete the request. Check the PC."
                            } finally {
                                progress = null
                                transfer = null
                            }
                        }
                    }
                    FileEvent.Cancel -> Unit
                }
            }
        }
    }
}

private fun PcItem.detail(): String {
    val time = if (modified > 0) Instant.ofEpochSecond(modified).atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)) else null
    return listOfNotNull(if (folder) "Folder" else bytes(size), time).joinToString(" \u00b7 ")
}

@Composable
internal fun FilesContent(folder: PcFolder, result: Fetch<FileListing>, file: PcItem?, busy: Boolean, progress: Long?,
    note: String?, back: () -> Unit, send: (FileEvent) -> Unit) {
    val home = folder == filesHome
    var confirm by remember(file?.id) { mutableStateOf(false) }
    PageScaffold(if (file != null) "File" else folder.title, back, actions = {
        if (file == null && result !is Fetch.Loading) HeaderAction(Glyph.REFRESH, "Refresh", { send(FileEvent.Refresh) })
    }) {
        if (note != null) HeroCard { Text(note, style = MaterialTheme.typography.bodyLarge) }
        if (file != null) {
            val photos = (folder.id == "screenshots" || folder.id == cameraRoll.id) && file.mime.startsWith("image/")
            val video = file.mime.startsWith("video/")
            HeroCard {
                Text(file.name, style = MaterialTheme.typography.titleLarge)
                Text(file.detail(), style = MaterialTheme.typography.bodyMedium)
                if (progress != null) Text(bytes(progress) + " of " + bytes(file.size), style = MaterialTheme.typography.bodyLarge)
            }
            if (busy) {
                if (progress != null) FamilyButton("Cancel download", { send(FileEvent.Cancel) }, Modifier.fillMaxWidth())
                else Text("Moving to the Recycle Bin", style = MaterialTheme.typography.bodyMedium)
                return@PageScaffold
            }
            FamilyButton(if (video) "Play from the PC" else "Open on this phone", { send(FileEvent.Open) },
                Modifier.fillMaxWidth(), kind = ButtonKind.PRIMARY, glyph = if (video) Glyph.PLAY_ARROW else Glyph.APPS)
            FamilyButton(if (photos) "Save to gallery" else "Save to Downloads", { send(FileEvent.Save) },
                Modifier.fillMaxWidth(), glyph = Glyph.DOWNLOAD)
            if (file.recycle) FamilyGroup(null, listOf(
                { place -> FamilyRow(place, "Move to Recycle Bin", "On the PC", danger = true) { confirm = true } }
            ))
            return@PageScaffold
        }
        if (folder.id == cameraRoll.id) {
            if (note == null) Text("Approve on the PC and take the photo in Windows Camera. Refresh here to choose a photo.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FamilyButton("Ask to open Camera", { send(FileEvent.Camera) }, Modifier.fillMaxWidth(),
                glyph = Glyph.IMAGE, enabled = !busy)
        }
        if (home) FamilyGroup("On the PC", places.map { location ->
            { place: RowPlace -> FamilyRow(place, location.title, null, leading = {
                EntryIcon(when (location.id) { "recent" -> Glyph.HISTORY; "screenshots", "camera" -> Glyph.IMAGE
                    "videos" -> Glyph.MOVIE; else -> Glyph.DOWNLOAD })
            }) { send(FileEvent.Browse(location, true)) } }
        })
        else ConnectedChoice(sorts.values.toList(), sorts.keys.indexOf(folder.sort), {
            send(FileEvent.Browse(folder.copy(sort = sorts.keys.elementAt(it), page = 0), false))
        })
        when (result) {
            Fetch.Off, Fetch.Loading -> HeroCard(container = Surfaces.card) { Text("Reading the PC") }
            is Fetch.Failed -> EmptyState(Glyph.STORAGE, "Files unavailable", result.message, action = "Try again",
                onAction = { send(FileEvent.Refresh) })
            is Fetch.Ready -> {
                val items = result.value.items
                if (home) items.firstOrNull { !it.folder }?.let { last ->
                    FamilyGroup("Last download", listOf(
                        { place -> FamilyRow(place, last.name, last.detail(), leading = { EntryIcon(Glyph.DOWNLOAD) }) {
                            send(FileEvent.Pick(last)) } }
                    ))
                }
                val rows = if (home) items.filter { it.folder } else items
                if (rows.isEmpty()) EmptyState(Glyph.STORAGE, "No items", "Only local, visible files are listed.")
                else FamilyGroup(if (home) "Local drives" else null, rows.map { item ->
                    { place: RowPlace -> FamilyRow(place, item.name, if (home) null else item.detail(),
                        leading = { EntryIcon(if (item.folder) Glyph.STORAGE else Glyph.TEXT_SNIPPET) }) {
                        if (item.folder) send(FileEvent.Browse(PcFolder(item.id, item.name), true))
                        else send(FileEvent.Pick(item))
                    } }
                })
                if (folder.page > 0) FamilyButton("Previous page", {
                    send(FileEvent.Browse(folder.copy(page = folder.page - 1), false))
                })
                if (result.value.more) FamilyButton("Next page", {
                    send(FileEvent.Browse(folder.copy(page = folder.page + 1), false))
                })
            }
        }
    }
    if (confirm && file != null) FamilyDialog("Move to Recycle Bin?", { confirm = false },
        confirmButton = { FamilyButton("Move", { confirm = false; send(FileEvent.Recycle) }, kind = ButtonKind.TEXT) },
        dismissButton = { FamilyButton("Cancel", { confirm = false }, kind = ButtonKind.TEXT) }) {
        Text("Move " + file.name + " from Downloads to the PC's Recycle Bin?")
    }
}
