package owner.performance.gallery

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import ua.olex.family.*

class PerformanceGallery : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { FamilyTheme { Gallery() } }
    }
}
@Composable
private fun Gallery() {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var sheet by rememberSaveable { mutableStateOf(false) }
    var detail by rememberSaveable { mutableStateOf<String?>(null) }
    val tabs = remember { listOf(NavItem("Library","home"), NavItem("Recent","history")) }
    PageHost(detail, { null }, { if (it == null) 0 else 1 }, { detail = null }) { page ->
        if (page != null) {
            Box(Modifier.fillMaxSize().systemBarsPadding(), contentAlignment = androidx.compose.ui.Alignment.Center) {
                Text("Item details")
            }
        } else Column(Modifier.fillMaxSize().systemBarsPadding()) {
            FamilyButton("Edit item", { sheet = true })
            FamilyButton("Open item", { detail = "detail" })
            LazyColumn(Modifier.weight(1f)) {
                items(200, key = { it }, contentType = { "entry" }) {
                    FamilyRow(RowPlace.Alone, if (tab == 0) "Entry $it" else "Recent entry $it",null)
                }
            }
            FamilyNavBar(tabs, tab, { tab = it })
        }
    }
    FamilyEditorSheet(sheet, { sheet = false }) { FamilyButton("Close editor", { sheet = false }) }
}
