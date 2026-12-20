package ua.olex.pc

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Environment
import android.os.Handler
import android.provider.MediaStore
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import java.util.concurrent.Executor
import kotlin.math.roundToInt
import org.json.JSONObject
import ua.olex.family.*

data class MirrorWindow(val id: String, val title: String)

data class MirrorView(
    val source: String = "",
    val frame: Fetch<ImageBitmap> = Fetch.Off,
    val windows: List<MirrorWindow> = emptyList(),
    val saving: Boolean = false,
    val text: Fetch<String> = Fetch.Off,
    val recording: Boolean = false,
    val finishing: Boolean = false,
)

internal object MirrorWire {
    fun frame(window: String, full: Boolean) = Json.obj("action" to "frame", "window" to window, "full" to full)

    fun ocr(window: String) = Json.obj("action" to "ocr", "window" to window)

    fun tap(window: String, x: Int, y: Int) = Json.obj("action" to "tap", "window" to window, "x" to x, "y" to y)

    fun windows(json: String): List<MirrorWindow> {
        val items = JSONObject(json).getJSONArray("windows")
        return List(items.length()) { index ->
            val item = items.getJSONObject(index)
            MirrorWindow(item.getString("id"), item.getString("title"))
        }
    }

    /** Map only the visible image. ContentScale.Fit may leave space above or beside a narrow window. */
    fun point(x: Float, y: Float, width: Int, height: Int, imageWidth: Int, imageHeight: Int): Pair<Int, Int>? {
        if (minOf(width, height, imageWidth, imageHeight) <= 0 || !x.isFinite() || !y.isFinite()) return null
        val scale = minOf(width.toFloat() / imageWidth, height.toFloat() / imageHeight)
        fun coordinate(t: Float, area: Int, pixels: Int): Int? {
            val drawn = pixels * scale
            val fraction = (t - (area - drawn) / 2) / drawn
            return if (fraction in 0f..1f) (fraction * 65535).roundToInt() else null
        }
        return (coordinate(x, width, imageWidth) ?: return null) to (coordinate(y, height, imageHeight) ?: return null)
    }

    fun unavailable(state: PcState?): String? = when {
        state == null -> "The PC is not answering."
        !agentAtLeast(state.version, MIRROR_AGENT) -> "Update PC Agent to $MIRROR_AGENT or newer."
        !state.signedIn || state.logon.screen != null -> "Sign in and unlock the PC first."
        else -> null
    }
}

/** Handler-driven by Remote. At most one picture request at a time, even when saving a full screenshot. */
class MirrorSession(
    private val context: Context,
    private val messages: Messages,
    private val main: Handler,
    private val work: Executor,
    private val publish: (MirrorView) -> Unit,
) {
    private var client: Lazy<Agent>? = null
    private var resumed = false
    private var movie: MovieFrames<Bitmap>? = null
    @Volatile private var generation = 0
    private var view = MirrorView()
        set(value) { field = value; publish(value) }

    fun open(pc: Paired, address: String, window: String) {
        client = lazy { Agent(address, pc.port, pc.fingerprint, Store(context).token()) }
        restart(window)
    }

    fun close() {
        client = null
        restart("")
    }

    fun resume() {
        resumed = true
        if (client != null) restart(view.source)
    }

    fun pause() {
        resumed = false
        if (client != null) restart(view.source)
    }

    fun restart(window: String) {
        stopVideo()
        generation++
        main.removeCallbacks(tick)
        val source = client
        if (!resumed || source == null) {
            view = MirrorView(window)
            return
        }
        val g = generation
        view = MirrorView(window, Fetch.Loading)
        work.execute {
            val result = runCatching {
                if (generation != g) return@execute
                val list = source.value.mirror(Json.obj("action" to "windows"))
                MirrorWire.windows(String(list))
            }
            main.post {
                if (generation != g) return@post
                result.onSuccess {
                    view = view.copy(windows = it)
                    tick.run()
                }.onFailure { failed(it) }
            }
        }
    }

    private fun failed(error: Throwable) {
        stopVideo()
        view = view.copy(text = Fetch.Off, frame = Fetch.Failed((error as? AgentError)?.message ?: "Could not get a picture from the PC"), saving = false)
    }

    private val tick = Runnable { next() }

    private fun next() {
        val source = client ?: return
        val g = generation
        val window = view.source
        val full = view.saving
        if (view.text == Fetch.Loading) {
            work.execute {
                val result = runCatching {
                    if (generation != g) return@execute
                    val reply = source.value.mirror(MirrorWire.ocr(window))
                    JSONObject(String(reply)).getString("text")
                }
                main.post {
                    if (generation != g) return@post
                    view = view.copy(text = result.fold({ Fetch.Ready(it) },
                        { Fetch.Failed((it as? AgentError)?.message ?: "Could not read text on the PC") }))
                    main.post(tick)
                }
            }
            return
        }
        work.execute {
            val result = runCatching {
                if (generation != g) return@execute
                val bytes = source.value.mirror(MirrorWire.frame(window, full))
                if (generation != g) return@execute
                if (full) {
                    saveJpeg(context, bytes)
                    null
                } else {
                    checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)).asImageBitmap()
                }
            }
            main.post {
                if (g != generation) return@post
                if (full) {
                    view = view.copy(saving = false)
                    messages.show(result.fold({ "Saved to Pictures/PC" }, { (it as? AgentError)?.message ?: "Could not save the screenshot" }))
                } else {
                    val frame = result.getOrElse { failed(it); return@post } ?: return@post
                    if (view.recording) movie?.offer(frame.asAndroidBitmap())
                    view = view.copy(frame = Fetch.Ready(frame))
                }
                main.postDelayed(tick, if (full || view.saving || view.text == Fetch.Loading) 0L else 100L)
            }
        }
    }

    fun record() {
        val first = (view.frame as? Fetch.Ready)?.value ?: return
        if (movie != null || !resumed || client == null) return
        val frames = MovieFrames<Bitmap>()
        movie = frames
        view = view.copy(recording = true)
        work.execute {
            val result = runCatching { recordMirror(context, first.asAndroidBitmap(), frames) }
            main.post {
                movie = null
                if (view.recording || view.finishing) view = view.copy(recording = false, finishing = false)
                messages.show(if (result.isSuccess) "Saved to Movies/PC" else "Could not save the video")
            }
        }
    }

    fun stopVideo() {
        if (!view.recording) return
        movie?.stop()
        view = view.copy(recording = false, finishing = true)
    }

    fun readText() {
        if (view.frame is Fetch.Ready && view.text != Fetch.Loading) view = view.copy(text = Fetch.Loading)
    }

    fun save() {
        if (view.frame is Fetch.Ready && !view.saving) view = view.copy(saving = true)
    }

    fun tap(window: String, x: Int, y: Int) {
        val source = client ?: return
        if (window != view.source || view.frame !is Fetch.Ready) return
        val g = generation
        work.execute {
            if (g != generation) return@execute
            runCatching { source.value.mirror(MirrorWire.tap(window, x, y)) }.onFailure {
                if (g == generation) messages.show((it as? AgentError)?.message ?: "Could not click on the PC")
            }
        }
    }

    private fun Agent.mirror(body: String) = call("POST", "/v1/mirror", body, readMs = 5000)
}

/** Publish only completed, user-requested screenshots. Regular mirror frames never go to disk. */
internal fun saveJpeg(context: Context, jpeg: ByteArray) {
    require(jpeg.size >= 4 && jpeg[0] == 0xff.toByte() && jpeg[1] == 0xd8.toByte() &&
        jpeg[jpeg.lastIndex - 1] == 0xff.toByte() && jpeg.last() == 0xd9.toByte())
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "PC-${System.currentTimeMillis()}.jpg")
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/PC")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
    try {
        checkNotNull(resolver.openOutputStream(uri)).use { it.write(jpeg) }
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        check(resolver.update(uri, values, null, null) == 1)
    } catch (e: Exception) {
        resolver.delete(uri, null, null)
        throw e
    }
}

@Composable
internal fun MirrorPage(ui: Ui, actions: Actions, active: Boolean, back: () -> Unit) {
    val link = ui.link as? Link.Online
    val reason = MirrorWire.unavailable(link?.state)
    val session = actions.mirror
    val view = ui.mirror
    var window by rememberSaveable { mutableStateOf("") }
    var control by remember { mutableStateOf(false) }
    val enabled = active && reason == null && link != null && ui.paired != null
    DisposableEffect(enabled, link?.address, ui.paired?.fingerprint, window, session) {
        if (enabled && link != null && ui.paired != null) session?.open(ui.paired, link.address, window)
        onDispose { session?.close() }
    }
    PageScaffold("Mirror", back, actions = {
        if (enabled && !view.recording) HeaderAction(Glyph.REFRESH, "Refresh windows", { session?.restart(window) })
    }) {
        if (reason != null) {
            EmptyState(Glyph.TV, "Mirror unavailable", reason)
            return@PageScaffold
        }
        val frame = (view.frame as? Fetch.Ready)?.value
        val ratio = frame?.let { (it.width.toFloat() / it.height).coerceIn(.65f, 2.4f) } ?: (16f / 9)
        val slot = Modifier.fillMaxWidth().aspectRatio(ratio)
        val feedback = remember { Messages() }
        val haptics = rememberHaptics()
        val canTap = enabled && control && view.source == window && frame != null
        if (view.frame is Fetch.Failed) {
            EmptyState(Glyph.TV, "Mirror paused", view.frame.message, action = "Try again", onAction = { session?.restart(window) })
        } else {
            key(view.source, frame != null) {
                LoadHost(frame?.let { Load.Ready(it) } ?: Load.Loading, feedback, slot,
                    skeleton = { Box(Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp)).background(Surfaces.control)) },
                    empty = { EmptyState(Glyph.TV, "No picture", "Check the display on the PC.") }) { picture ->
                    Image(picture, if (window.isEmpty()) "PC screen" else "PC window",
                        Modifier.fillMaxSize().pointerInput(canTap, window, picture.width, picture.height) {
                            if (canTap) detectTapGestures { p ->
                                MirrorWire.point(p.x, p.y, size.width, size.height, picture.width, picture.height)?.let { (x, y) ->
                                    haptics.tick()
                                    session?.tap(window, x, y)
                                }
                            }
                        }, contentScale = ContentScale.Fit)
                }
            }
        }
        val busy = view.saving || view.text == Fetch.Loading || view.finishing
        if (view.recording) {
            FamilyButton("Stop", { session?.stopVideo() }, Modifier.fillMaxWidth(), kind = ButtonKind.PRIMARY, glyph = Glyph.MOVIE)
            Text("Recording without sound. Leaving Mirror stops and saves the video.",
                Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            FamilyButton("Record video", { session?.record() }, Modifier.fillMaxWidth(), glyph = Glyph.MOVIE,
                enabled = enabled && frame != null && !busy, busy = view.finishing)
            Text("Silent video, saved to Movies/PC", Modifier.padding(horizontal = 16.dp),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        FamilyButton("Save screenshot", { session?.save() }, Modifier.fillMaxWidth(), kind = ButtonKind.PRIMARY,
            glyph = Glyph.DOWNLOAD, enabled = enabled && frame != null && !busy && !view.recording, busy = view.saving)
        FamilyButton("Read text", { session?.readText() }, Modifier.fillMaxWidth(), glyph = Glyph.TEXT_SNIPPET,
            enabled = enabled && frame != null && !busy && !view.recording, busy = view.text == Fetch.Loading)
        when (val result = view.text) {
            is Fetch.Ready -> {
                GroupTitle("Text from the screenshot")
                SelectionContainer {
                    Text(result.value.ifBlank { "No text found" }, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.onSurface)
                }
            }
            is Fetch.Failed -> Text(result.message, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error)
            else -> Unit
        }
        FamilyGroup(null, listOf({ place ->
            SwitchRow(place, "Tap to click", "Send clicks to the PC", control, enabled = enabled && frame != null) { control = it }
        }))
        val choices = listOf(MirrorWindow("", "Main display")) + view.windows
        FamilyGroup("Show", choices.map { option ->
            @Composable { place: RowPlace ->
                val selected = option.id == window
                FamilyRow(place, option.title, null, selected = selected, highlighted = selected, enabled = !view.recording,
                    trailing = { if (selected) Symbol(Glyph.CHECK, size = 24.dp, color = MaterialTheme.colorScheme.onSecondaryContainer) }) {
                    if (!selected) { haptics.tick(); control = false; window = option.id }
                }
            }
        }, Modifier.selectableGroup())
        Text("Only open, unminimized windows are listed. Some apps hide protected content.",
            Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
