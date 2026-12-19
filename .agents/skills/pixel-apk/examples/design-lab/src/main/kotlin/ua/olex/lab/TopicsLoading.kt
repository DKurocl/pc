package ua.olex.lab

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import ua.olex.family.*

internal enum class LoadDemo(val title: String) {
    FIRST("First load"), REFRESH("Refresh"), EMPTY("Empty result"), FAILED("Failed request"),
    LATE("Late field"), BUSY("Busy button")
}

fun loadingTopics(): List<Topic> = listOf(Topic("loading", "Content", "How does a result arrive?",
    LoadDemo.entries.map { demo -> Variant(demo.title) { LoadingExample(demo) } }))

/** Replay a local data source. The kit owns all indicator timing. */
@Composable
internal fun LoadingExample(demo: LoadDemo) {
    var attempt by remember(demo) { mutableIntStateOf(0) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FamilyButton("Restart", { attempt++ }, kind = ButtonKind.TEXT)
        key(demo, attempt) {
            val messages = remember { Messages() }
            var state by remember { mutableStateOf<Load<String>>(
                when (demo) {
                    LoadDemo.REFRESH -> Load.Ready("Saved copy", refreshing = true)
                    LoadDemo.LATE, LoadDemo.BUSY -> Load.Ready("Device details")
                    else -> Load.Loading
                }
            ) }
            var late by remember { mutableStateOf<Late<String>>(Late.Pending) }
            var busy by remember { mutableStateOf(demo == LoadDemo.BUSY) }
            LaunchedEffect(Unit) {
                delay(800)
                when (demo) {
                    LoadDemo.FIRST, LoadDemo.REFRESH -> state = Load.Ready("Updated just now")
                    LoadDemo.EMPTY -> state = Load.Empty
                    LoadDemo.FAILED -> state = Load.Failed("Offline", { attempt++ })
                    LoadDemo.LATE -> {
                        late = Late.Known("Connected")
                        delay(800)
                        late = Late.Unavailable
                    }
                    LoadDemo.BUSY -> busy = false
                }
            }
            if (demo == LoadDemo.BUSY) {
                FamilyButton("Save", { attempt++ }, glyph = if (busy) Glyph.REFRESH else Glyph.CHECK, busy = busy)
            } else {
                val height = (292 + 140 * (LocalDensity.current.fontScale.coerceAtLeast(1f) - 1f)).dp
                LoadHost(state, messages, Modifier.fillMaxWidth().height(height), skeleton = {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(" ", Modifier.width(116.dp).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f), RoundedCornerShape(6.dp)), style = MaterialTheme.typography.titleMedium)
                        Text(" ", Modifier.width(86.dp).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f), RoundedCornerShape(6.dp)), style = MaterialTheme.typography.bodyMedium)
                    }
                }, empty = { EmptyState(Glyph.SEARCH, "No matches", "Try another search") }) { item ->
                    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(item, style = MaterialTheme.typography.titleMedium)
                        if (demo == LoadDemo.LATE) LateText(late, "Unavailable") { it }
                        else Text("Status", style = MaterialTheme.typography.bodyMedium)
                    }
                }
                MessageHost(messages)
            }
        }
    }
}
