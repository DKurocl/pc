package ua.olex.pc

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.PersistableBundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import java.util.Locale
import java.util.concurrent.Executor
import org.json.JSONObject
import ua.olex.family.*

const val CLIPBOARD_AGENT = "1.17.0"

data class ClipView(
    val text: String = "",
    val serial: Long = 0,
    val shared: Boolean = false,
    val history: List<String>? = null,
    val busy: Boolean = false,
    val speaking: Boolean = false,
)

internal object ClipText {
    const val LIMIT = 8192
    fun valid(text: String) = text.length in 1..LIMIT && '\u0000' !in text
    fun write(text: String) = Json.obj("action" to "write", "text" to text)
    fun read(selection: Boolean) = Json.obj("action" to if (selection) "selection" else "read")
    fun reply(json: String) = JSONObject(json).getString("text").also { require(valid(it)) }
    fun add(history: List<String>, text: String) = (listOf(text) + history).filter(::valid).distinct().take(10)

    /** Never open shared content URIs, links or nested intents. Only plain text goes into the draft. */
    fun shared(intent: Intent?): String? {
        if (intent?.action != Intent.ACTION_SEND || intent.type != "text/plain") return null
        return runCatching { intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.takeIf(::valid) }.getOrNull()
    }

    fun issue(state: PcState?): String? = when {
        state == null -> "The PC is not answering"
        !agentAtLeast(state.version, CLIPBOARD_AGENT) -> "Update PC Agent to $CLIPBOARD_AGENT or later"
        !state.signedIn || state.logon.screen != null -> "Sign in and unlock the PC"
        else -> null
    }

    fun parts(text: String, limit: Int): List<String> = buildList {
        require(limit >= 2)
        var start = 0
        while (start < text.length) {
            var end = minOf(start + limit, text.length)
            if (end < text.length && text[end - 1].isHighSurrogate()) end--
            add(text.substring(start, end))
            start = end
        }
    }
}

/** An offline voice lives only while the phone is reading. Late engine callbacks cannot restart playback. */
private class PhoneVoice(private val context: Context, private val main: Handler) {
    private var engine: TextToSpeech? = null
    private var epoch = 0

    fun stop() {
        epoch++
        engine?.stop()
        engine?.shutdown()
        engine = null
    }

    fun speak(text: String, done: (Boolean) -> Unit) {
        stop()
        val ticket = epoch
        fun finish(ok: Boolean) {
            main.post {
                if (ticket != epoch) return@post
                stop()
                done(ok)
            }
        }
        fun ready(status: Int) {
            if (ticket != epoch) return
            val tts = engine
            if (status != TextToSpeech.SUCCESS || tts == null) { finish(false); return }
            val preferred = when {
                text.any { it.lowercaseChar() in "іїєґ" } -> "uk"
                text.any { it.lowercaseChar() in 'а'..'я' } -> if (text.any { it.lowercaseChar() in "ыэъё" }) "ru" else "uk"
                text.any { it.lowercaseChar() in 'a'..'z' } -> "en"
                else -> Locale.getDefault().language
            }
            val voice = tts.voices.orEmpty().filter {
                !it.isNetworkConnectionRequired && it.locale.language == preferred &&
                    TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty()
            }.maxByOrNull { it.quality }
            if (voice == null || tts.setVoice(voice) != TextToSpeech.SUCCESS) { finish(false); return }
            val chunks = ClipText.parts(text, TextToSpeech.getMaxSpeechInputLength())
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) { if (utteranceId == chunks.lastIndex.toString()) finish(true) }
                @Deprecated("Used by older speech engines")
                override fun onError(utteranceId: String?) { finish(false) }
                override fun onError(utteranceId: String?, errorCode: Int) { finish(false) }
                override fun onStop(utteranceId: String?, interrupted: Boolean) { finish(true) }
            })
            chunks.forEachIndexed { index, part ->
                if (tts.speak(part, TextToSpeech.QUEUE_ADD, null, index.toString()) == TextToSpeech.ERROR) {
                    finish(false)
                    return
                }
            }
        }
        runCatching {
            engine = TextToSpeech(context) { status -> main.post { runCatching { ready(status) }.onFailure { finish(false) } } }
        }.onFailure { finish(false) }
    }
}

/** No listeners, background reads or automatic pastes. Only an explicit Save writes phone history. */
class ClipboardTools(
    private val context: Context, private val store: Store, private val main: Handler, private val work: Executor,
    private val messages: Messages, private val ui: () -> Ui, private val publish: (ClipView) -> Unit,
) {
    private val voice = PhoneVoice(context, main)
    @Volatile private var generation = 0L
    private var view = ClipView()
        set(value) { field = value; publish(value) }

    fun leave() {
        generation++
        voice.stop()
        view = ClipView(serial = generation)
    }

    fun share(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val text = ClipText.shared(intent)
        when {
            ui().paired == null -> messages.show("Pair a PC first, then share the text again")
            text == null -> messages.show("Share up to 8192 characters of plain text")
            else -> draft(text, true)
        }
    }

    fun draft(text: String, shared: Boolean = false) {
        generation++
        voice.stop()
        view = ClipView(text, generation, shared, if (shared) null else view.history)
    }

    fun opened() { if (view.shared) view = view.copy(shared = false) }

    fun pc(selection: Boolean = false, send: String? = null) {
        val current = ui()
        val link = current.link as? Link.Online ?: return
        val paired = current.paired ?: return
        if (ClipText.issue(link.state) != null || view.busy || (send != null && !ClipText.valid(send))) return
        val body = send?.let(ClipText::write) ?: ClipText.read(selection)
        run({
            val bytes = store.pc(paired, link.address).call("POST", "/v1/clipboard", body)
            if (send == null) ClipText.reply(String(bytes)) else null
        }) { text -> if (text == null) messages.show("Copied to the PC") else draft(text) }
    }

    fun fromPhone() {
        val text = runCatching {
            val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
            clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
        }.getOrNull()
        if (text != null && ClipText.valid(text)) draft(text) else messages.show("Copy up to 8192 characters of plain text on the phone")
    }

    fun toPhone(text: String) {
        if (!ClipText.valid(text)) return
        runCatching {
            val clip = ClipData.newPlainText("PC", text)
            clip.description.extras = PersistableBundle().apply { putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true) }
            checkNotNull(context.getSystemService(ClipboardManager::class.java)).setPrimaryClip(clip)
        }.onFailure { messages.show("Could not copy to the phone") }
    }

    fun speak(text: String) {
        if (view.speaking) {
            voice.stop()
            view = view.copy(speaking = false)
        } else if (ClipText.valid(text)) {
            view = view.copy(speaking = true)
            voice.speak(text) { ok ->
                view = view.copy(speaking = false)
                if (!ok) messages.show("Check the installed offline voices on the phone")
            }
        }
    }

    fun history(text: String? = null, clear: Boolean = false) {
        if (view.busy) return
        if (text == null && !clear && view.history != null) { view = view.copy(history = null); return }
        run({
            when {
                clear -> emptyList<String>().also { store.clipHistory(it) }
                text != null -> ClipText.add(store.clipHistory(), text).also { store.clipHistory(it) }
                else -> store.clipHistory()
            }
        }) { list -> view = view.copy(history = list) }
    }

    private fun <T> run(block: () -> T, success: (T) -> Unit) {
        val ticket = ++generation
        view = view.copy(busy = true)
        work.execute {
            if (ticket != generation) return@execute
            val result = runCatching(block)
            main.post {
                if (ticket != generation) return@post
                view = view.copy(busy = false)
                result.onSuccess(success).onFailure { messages.show((it as? AgentError)?.message ?: "Could not complete the clipboard action") }
            }
        }
    }
}

@Composable
internal fun ClipboardPage(ui: Ui, actions: Actions, back: () -> Unit) {
    val view = ui.clips
    val tools = actions.clips
    val issue = ClipText.issue((ui.link as? Link.Online)?.state)
    var value by remember(view.serial) { mutableStateOf(TextFieldValue(view.text)) }
    val text = value.text
    val fits = ClipText.valid(text)
    val enabled = !view.busy && !view.speaking
    DisposableEffect(tools) { onDispose { tools?.leave() } }
    PageScaffold("Clipboard", back, actions = {
        if (text.isNotEmpty() && enabled) HeaderAction(Glyph.CLOSE, "Clear text", { tools?.draft("") })
    }) {
        FamilyTextField(value, { if (enabled) value = it }, "Text to copy or read", Modifier.heightIn(max = 210.dp), autoCorrect = false)
        if (text.isNotEmpty() && !fits) Text("Use up to 8192 characters of plain text.", color = MaterialTheme.colorScheme.error)
        FamilyButton("Copy to PC", { tools?.pc(send = text) }, Modifier.fillMaxWidth(), kind = ButtonKind.PRIMARY,
            glyph = Glyph.CONTENT_COPY, enabled = enabled && fits && issue == null)
        if (issue != null) Text(issue, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FamilyGroup("Get text", listOf(
            { p -> FamilyRow(p, "PC clipboard", "Preview text from the PC", enabled = enabled && issue == null) { tools?.pc() } },
            { p -> FamilyRow(p, "Selected text on PC", "From the focused app, if supported", enabled = enabled && issue == null) { tools?.pc(selection = true) } },
            { p -> FamilyRow(p, "Phone clipboard", "Preview text from this phone", enabled = enabled) { tools?.fromPhone() } },
        ))
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FamilyButton("Copy to phone", { tools?.toPhone(text) }, glyph = Glyph.CONTENT_COPY, enabled = enabled && fits)
            FamilyButton(if (view.speaking) "Stop reading" else "Read aloud", { tools?.speak(text) },
                glyph = Glyph.VOLUME_UP, enabled = view.speaking || (enabled && fits))
            TranslateButton(text, enabled)
        }
        FamilyGroup("History on this phone", listOf(
            { p -> FamilyRow(p, "Save text", "Only text you save is kept, up to 10 entries", enabled = enabled && fits) { tools?.history(text) } },
            { p -> FamilyRow(p, if (view.history == null) "Show history" else "Hide history", null, enabled = enabled) { tools?.history() } },
        ))
        view.history?.let { entries ->
            if (entries.isEmpty()) Text("No saved text", style = MaterialTheme.typography.bodyMedium)
            else {
                FamilyGroup(null, entries.map { entry ->
                    @Composable { p: RowPlace ->
                        FamilyRow(p, entry.replace('\n', ' ').take(80), "Load into the editor", enabled = enabled) { tools?.draft(entry) }
                    }
                })
                FamilyButton("Clear history", { tools?.history(clear = true) }, glyph = Glyph.DELETE, enabled = enabled)
            }
        }
    }
}
