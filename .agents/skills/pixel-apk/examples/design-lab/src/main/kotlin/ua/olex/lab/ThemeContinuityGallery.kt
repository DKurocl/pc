package ua.olex.lab

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import ua.olex.family.*

/** Gallery scene for exercising the foreground Activity across a real uiMode change. */
@Composable
internal fun ThemeContinuityGallery() {
    val scroll = rememberLazyListState()
    var draft by rememberSaveable { mutableStateOf("") }
    var open by rememberSaveable { mutableStateOf(false) }
    val theme = if (isSystemInDarkTheme()) "dark" else "light"
    Surface(Modifier.fillMaxSize(), color = Surfaces.page) {
        Column(Modifier.systemBarsPadding().padding(horizontal = 16.dp)) {
            Text("Theme continuity", style = MaterialTheme.typography.headlineMedium)
            LazyColumn(Modifier.weight(1f), state = scroll) {
                items(80, key = { it }, contentType = { "entry" }) { index -> FamilyRow(RowPlace.Alone, "Entry ${index + 1}", null) }
            }
            FamilyButton("Edit item", { open = true })
        }
        FamilyEditorSheet(open, { open = false }) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val position = "${scroll.firstVisibleItemIndex} ${scroll.firstVisibleItemScrollOffset}"
                Text("Edit item", Modifier.semantics { contentDescription = "Gallery $theme $position" })
                OutlinedTextField(draft, { draft = it }, label = { Text("Label") }, singleLine = true)
                FamilyButton("Done", { open = false })
            }
        }
    }
}
