package ua.olex.family

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription

/** A search field as Material 3 draws it: a pill in the card tone, a search symbol, no outline and no underline. Address and map search share it. */
@Composable
fun FamilySearchField(value: String, onValue: (String) -> Unit, label: String, ime: ImeAction, modifier: Modifier = Modifier, onSearch: (() -> Unit)? = null) {
    TextField(
        value, onValue, modifier.fillMaxWidth(), placeholder = { Text(label) }, singleLine = true,
        leadingIcon = { Symbol(Glyph.SEARCH, color = MaterialTheme.colorScheme.onSurfaceVariant) },
        trailingIcon = if (value.isEmpty()) null else ({
            IconButton(onClick = { onValue("") }, modifier = Modifier.semantics { contentDescription = "Clear search" }) {
                Symbol(Glyph.CLOSE)
            }
        }),
        shape = RoundedCornerShape(50), keyboardOptions = KeyboardOptions(imeAction = ime),
        keyboardActions = if (onSearch == null) androidx.compose.foundation.text.KeyboardActions.Default
            else androidx.compose.foundation.text.KeyboardActions(onSearch = { onSearch() }),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Surfaces.card, unfocusedContainerColor = Surfaces.card,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, disabledIndicatorColor = Color.Transparent,
        ),
    )
}

/** Answer text and evidence must be rendered from app data, including after a model selection. */
data class BriefAnswer(val heading: String, val text: String, val source: String)

/** Apps supply the answer lookup and the allowlist. A null prompt always means local handling only. */
@Composable
fun <T : Enum<T>> FamilyAskPage(
    title: String, placeholder: String, examples: List<Pair<String, Glyph>>, footer: String,
    enabled: Boolean, visible: Boolean, back: () -> Unit, engine: NanoEngine<T>, topics: List<T>,
    promptFor: (String) -> String?, unavailable: (String) -> String,
    answerFor: (String, T?) -> BriefAnswer?,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val focus = LocalFocusManager.current
    // Deliberately not saveable. The question never goes to disk, analytics or the activity state.
    var query by remember { mutableStateOf("") }
    var submitted by remember { mutableStateOf("") }
    var generation by remember { mutableIntStateOf(0) }
    val local = if (submitted.isEmpty()) null else answerFor(submitted, null)
    val prompt = if (enabled && !LocalPowerSave.current && local == null && submitted.isNotEmpty() && topics.isNotEmpty())
        promptFor(submitted) else null
    val canAskNano = prompt != null
    var route by remember(generation, prompt, topics) { mutableStateOf<T?>(null) }
    var pending by remember(generation, prompt, topics) { mutableStateOf(canAskNano) }
    LaunchedEffect(visible, generation, prompt, topics, lifecycle, engine) {
        if (visible && prompt != null && pending) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                if (pending) {
                    route = engine.choose(context, prompt, topics)?.takeIf { it in topics }
                    pending = false
                }
            }
        }
    }
    fun submit(text: String) {
        if (text.isBlank()) return
        focus.clearFocus()
        query = text
        submitted = text
        generation++
    }
    val answer = local ?: route?.let { answerFor(submitted, it) }
    val top = remember { BringIntoViewRequester() }
    LaunchedEffect(generation) {
        if (generation > 0) top.bringIntoView()
    }
    PageScaffold(title, back, modifier = Modifier.imePadding()) {
        FamilySearchField(query, { query = it.take(160); submitted = "" }, placeholder, ImeAction.Search,
            modifier = Modifier.bringIntoViewRequester(top), onSearch = { submit(query) })
        if (query.isNotBlank() && (submitted.isEmpty() || pending || canAskNano && answer == null)) {
            FamilyButton(if (pending) "Checking" else if (submitted.isNotEmpty()) "Try again" else "Ask", { submit(query) }, Modifier.fillMaxWidth(),
                kind = ButtonKind.PRIMARY, glyph = Glyph.ARROW_FORWARD, busy = pending)
        }
        if (submitted.isNotEmpty() && !pending) {
            HeroCard(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                if (answer != null) {
                    Text(answer.heading, style = MaterialTheme.typography.titleMedium)
                    Text(answer.text, style = MaterialTheme.typography.bodyLarge)
                    Text(answer.source + if (route != null) " · Topic picked by Gemini Nano" else "", style = MaterialTheme.typography.labelMedium)
                } else {
                    Text(unavailable(submitted), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        FamilyGroup("Try asking", examples.map { (question, glyph) ->
            { place -> FamilyRow(place, question, null, leading = { EntryIcon(glyph) }, onClick = { submit(question) }) }
        })
        Text(footer,
            Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
