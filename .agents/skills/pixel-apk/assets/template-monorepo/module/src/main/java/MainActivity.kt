package @PACKAGE@

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import ua.olex.family.*

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val reveal = RevealState(start = 1f)
        SplashHandoff.install(this, reveal)
        setContent {
            FamilyTheme { CounterApp(stringResource(R.string.app_name), Modifier.splashReveal(reveal)) }
        }
    }
}

private val tabs = listOf(NavItem("Count", "home"), NavItem("Settings", "settings"), NavItem("History", "history"))
private val units = listOf("Items", "Sets", "Steps")

/** A session counter. The same composable is the activity entry point and the gallery subject. */
@Composable
internal fun CounterApp(title: String, modifier: Modifier = Modifier) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var detail by rememberSaveable { mutableStateOf<String?>(null) }
    var count by rememberSaveable { mutableIntStateOf(0) }
    var unit by rememberSaveable { mutableIntStateOf(0) }
    var enabled by rememberSaveable { mutableStateOf(true) }
    var showTotal by rememberSaveable { mutableStateOf(true) }
    var mode by rememberSaveable { mutableIntStateOf(0) }
    var recentOnly by rememberSaveable { mutableStateOf(false) }
    val messages = remember { Messages() }
    val fab = rememberFabState()
    Box(modifier.fillMaxSize()) {
        PageHost(detail, { null }, { if (it == null) 0 else 1 }, { detail = null }) { shown ->
            if (shown != null) {
                ChoicePage("Unit", units, unit, { detail = null }) { unit = it }
            } else {
                PageScaffold(if (tab == 0) title else tabs[tab].label, null,
                    bottomBar = { MessageBar(messages) { FamilyNavBar(tabs, tab, { tab = it }) } },
                    fab = fab,
                    floatingActionButton = {
                        if (tab == 0 && enabled) FamilyFab("Add", Glyph.ADD, fab, {
                            count++
                            messages.show("Count increased to $count")
                        })
                    }) {
                    when (tab) {
                        0 -> {
                            val tone = if (enabled) Status.good() else Status.warn()
                            HeroCard(container = tone.paper) {
                                Text(if (enabled) "Counting" else "Paused", color = tone.ink)
                                if (showTotal) RollingNumber(count.toString(), MaterialTheme.typography.displaySmall, color = tone.ink)
                            }
                            FamilyGroup("Session", listOf(
                                { place -> FamilyRow(place, "Unit", units[unit], leading = { AccentDisc(Glyph.SETTINGS, Accent.SYSTEM) }) { detail = "unit" } },
                            ))
                        }
                        1 -> {
                            MainSwitchBar("Enable counting", enabled) { enabled = it }
                            FamilyGroup("Display", listOf(
                                { place -> SwitchRow(place, "Show total", "Include the total on the count screen", showTotal) { showTotal = it } },
                                { place -> FamilyRow(place, "Unit", units[unit], leading = { EntryIcon(Glyph.SETTINGS) }) { detail = "unit" } },
                            ))
                        }
                        2 -> {
                            if (count == 0) EmptyState(Glyph.HISTORY, "No counts yet", "Add the first count to start this session.",
                                action = "Open counter", onAction = { tab = 0 })
                            else {
                                ConnectedChoice(listOf("Total", "Entries"), mode, { mode = it })
                                ChoiceContent(mode) { index ->
                                    if (index == 0) StatTile("Session total", count.toString(), Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(UiTokens.outerCorner))
                                    else {
                                        androidx.compose.foundation.layout.Row {
                                            FamilyChip("Recent", !recentOnly, { recentOnly = false })
                                            FamilyChip("Latest", recentOnly, { recentOnly = true }, motion = MotionGlyph.FOCUS)
                                        }
                                        val first = if (recentOnly) count else (count - 4).coerceAtLeast(1)
                                        FamilyGroup("Recent counts", (count downTo first).map { number ->
                                            { place -> FamilyRow(place, units[unit], number.toString()) }
                                        })
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
