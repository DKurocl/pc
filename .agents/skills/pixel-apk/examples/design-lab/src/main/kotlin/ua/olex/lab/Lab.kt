@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package ua.olex.lab

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ua.olex.family.FamilyChip
import ua.olex.family.Glyph
import ua.olex.family.Surfaces
import ua.olex.family.Symbol
import ua.olex.family.rememberHaptics

/** One adjustable number of a variant (a corner, a gap): its value goes into the verdict. */
class Tune(val label: String, val min: Float, val max: Float, val default: Float, val unit: String = "dp")

/** The values of a topic's tunes, by label. */
class TuneValues(private val values: Map<String, Float>) {
    operator fun get(label: String): Float = values[label] ?: 0f
}

/** One way to do a thing, drawn live. */
class Variant(val label: String, val tunes: List<Tune> = emptyList(), val content: @Composable (TuneValues) -> Unit)

/** One question to the owner: look at the variants, pick the one that feels right (or none), say why. */
class Topic(val id: String, val category: String, val question: String, val variants: List<Variant>)

/** Everything the owner decided, kept on the phone. */
class Verdict(private val context: Context) {
    private val prefs = context.getSharedPreferences("verdict", Context.MODE_PRIVATE)
    val choice = mutableStateMapOf<String, String>()
    val notes = mutableStateMapOf<String, String>()
    val tunes = mutableStateMapOf<String, Float>()

    init {
        prefs.all.forEach { (k, v) ->
            when {
                k.startsWith("c:") -> choice[k.drop(2)] = v as String
                k.startsWith("n:") -> notes[k.drop(2)] = v as String
                k.startsWith("t:") -> tunes[k.drop(2)] = (v as Number).toFloat()
            }
        }
    }

    fun choose(topic: String, variant: String?) {
        if (variant == null) choice.remove(topic) else choice[topic] = variant
        prefs.edit().apply { if (variant == null) remove("c:$topic") else putString("c:$topic", variant) }.apply()
    }
    fun note(topic: String, text: String) {
        notes[topic] = text
        prefs.edit().putString("n:$topic", text).apply()
    }
    fun tune(key: String, value: Float) {
        tunes[key] = value
        prefs.edit().putFloat("t:$key", value).apply()
    }
    fun clear() { choice.clear(); notes.clear(); tunes.clear(); prefs.edit().clear().apply() }

    fun report(topics: List<Topic>, settings: LabSettings): String = buildString {
        appendLine("# Design Lab verdict")
        appendLine("Device settings: theme=${settings.theme}, font scale=${settings.fontScale}, ROND=${settings.rond.toInt()}, motion=${settings.motion}")
        appendLine("Answered ${topics.count { it.id in choice }} of ${topics.size}")
        appendLine()
        val icons = choice.filterKeys { it.startsWith("icon.") }
        if (icons.isNotEmpty()) {
            appendLine("## Morph icons (tapped through)")
            icons.toSortedMap().forEach { (k, v) -> appendLine("- ${k.removePrefix("icon.")}: $v${notes[k]?.takeIf { it.isNotBlank() }?.let { "  (note: $it)" } ?: ""}") }
            appendLine()
        }
        topics.groupBy { it.category }.forEach { (category, list) ->
            appendLine("## $category")
            list.forEach { t ->
                val picked = choice[t.id]
                appendLine("- ${t.question}")
                appendLine("  -> ${picked ?: "(not answered)"}")
                val variant = t.variants.firstOrNull { it.label == picked }
                variant?.tunes?.forEach { tune ->
                    val value = tunes["${t.id}/${variant.label}/${tune.label}"] ?: tune.default
                    appendLine("     ${tune.label}: ${if (value % 1f == 0f) value.toInt() else "%.2f".format(value)} ${tune.unit}")
                }
                notes[t.id]?.takeIf { it.isNotBlank() }?.let { appendLine("     note: $it") }
            }
            appendLine()
        }
    }
}

@Composable
private fun Demo(content: @Composable () -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = Surfaces.page, tonalElevation = 0.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Box(Modifier.padding(12.dp)) { content() }
    }
}

/** A topic card: the question, one chip per variant, the variant drawn live with its sliders, then "This one" and a note. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TopicCard(topic: Topic, verdict: Verdict) {
    var shown by remember(topic.id) { mutableStateOf(verdict.choice[topic.id] ?: topic.variants.first().label) }
    val variant = topic.variants.first { it.label == shown }
    val haptics = rememberHaptics()
    var noteOpen by remember(topic.id) { mutableStateOf(!verdict.notes[topic.id].isNullOrBlank()) }
    val picked = verdict.choice[topic.id]
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp), color = Surfaces.card) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(topic.question, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (picked != null) Symbol(Glyph.CHECK_CIRCLE, color = MaterialTheme.colorScheme.primary, filled = true)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                topic.variants.forEach { v -> FamilyChip(v.label, shown == v.label, { shown = v.label }) }
            }
            val values = TuneValues(variant.tunes.associate { t -> t.label to (verdict.tunes["${topic.id}/${variant.label}/${t.label}"] ?: t.default) })
            Demo { variant.content(values) }
            variant.tunes.forEach { t ->
                val key = "${topic.id}/${variant.label}/${t.label}"
                val value = verdict.tunes[key] ?: t.default
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(t.label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(0.45f))
                    Slider(value, { verdict.tune(key, it) }, valueRange = t.min..t.max, modifier = Modifier.weight(1f))
                    Text("${if (value % 1f == 0f) value.toInt() else "%.1f".format(value)}${t.unit}", style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(start = 8.dp))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (picked == shown) FilledTonalButton(onClick = { haptics.tick(); verdict.choose(topic.id, null) }) { Text("Chosen: ${variant.label}") } // family-allow: MOT-5 Verdict controls retain their distinct selection and confirmation haptics.
                else Button(onClick = { haptics.confirm(); verdict.choose(topic.id, shown) }) { Text("This one") } // family-allow: MOT-5 Verdict controls retain their distinct selection and confirmation haptics.
                TextButton(onClick = { noteOpen = !noteOpen }) { Text(if (noteOpen) "Hide note" else "Add note") } // family-allow: MOT-5 Verdict controls retain their distinct selection and confirmation haptics.
            }
            if (noteOpen) OutlinedTextField(verdict.notes[topic.id].orEmpty(), { verdict.note(topic.id, it) }, modifier = Modifier.fillMaxWidth(),
                label = { Text("What is wrong or what I want instead") }, minLines = 2, shape = RoundedCornerShape(20.dp))
        }
    }
}

/** Copies the verdict or sends it to a chat, so the answers reach the agent as text. */
fun shareVerdict(context: Context, text: String, copyOnly: Boolean) {
    if (copyOnly) {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Design Lab verdict", text))
    } else {
        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Send verdict"))
    }
}

