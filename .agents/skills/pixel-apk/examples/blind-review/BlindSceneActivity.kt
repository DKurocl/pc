package ua.olex.lab

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import kotlinx.coroutines.delay
import ua.olex.family.*

/** A debug-only staging activity. A second singleTop intent plays the prepared scene. */
class BlindSceneActivity : ComponentActivity() {
    private var take by mutableIntStateOf(0)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val scene = intent.getStringExtra("scene") ?: "open"
        setContent {
            FamilyTheme(dark = true) {
                if (scene in setOf("tab", "menu", "snack", "expand", "launch", "clock-card")) {
                    InstrumentSurfaces { Scene(scene) }
                } else Scene(scene)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("play", false)) take++
    }

    private val secondTake get() = intent.getIntExtra("round", 1) == 2

    private suspend fun pressAt(x: Float, y: Float) {
        val down = SystemClock.uptimeMillis()
        fun send(action: Int) {
            val event = android.view.MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                window.decorView.width * x, window.decorView.height * y, 0)
            try { dispatchTouchEvent(event) } finally { event.recycle() }
        }
        send(android.view.MotionEvent.ACTION_DOWN)
        delay(64)
        send(android.view.MotionEvent.ACTION_UP)
    }

    private fun gesture(progress: Float) = BackEventCompat(
        resources.displayMetrics.widthPixels * (if (secondTake && intent.getStringExtra("scene") == "cancel") .55f * progress else 1f - .55f * progress),
        resources.displayMetrics.heightPixels * .5f, progress,
        if (secondTake && intent.getStringExtra("scene") == "cancel") BackEventCompat.EDGE_LEFT else BackEventCompat.EDGE_RIGHT, SystemClock.uptimeMillis()
    )

    @Composable
    private fun Scene(scene: String) {
        var route by remember { mutableStateOf(if (scene in setOf("back", "cancel")) "detail" else null) }
        var shown by remember { mutableStateOf(false) }
        var tabTarget by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
        var selectedTab by remember { mutableIntStateOf(if (secondTake) 2 else 0) }
        var checked by remember { mutableStateOf(!secondTake) }
        val messages = remember { Messages() }
        val reveal = remember { RevealState(0f) }
        LaunchedEffect(scene) {
            if (scene == "cancel") {
                delay(350)
                onBackPressedDispatcher.dispatchOnBackStarted(gesture(0f))
                repeat(24) { withFrameNanos {}; onBackPressedDispatcher.dispatchOnBackProgressed(gesture((it+1)/24f)) }
            }
        }
        LaunchedEffect(take) {
            if (take == 0) return@LaunchedEffect
            when (scene) {
                "open" -> route = "detail"
                "cancel" -> onBackPressedDispatcher.dispatchOnBackCancelled()
                "back" -> {
                    onBackPressedDispatcher.dispatchOnBackStarted(gesture(0f))
                    repeat(4) { withFrameNanos {}; onBackPressedDispatcher.dispatchOnBackProgressed(gesture((it + 1) * .017f)) }
                    onBackPressedDispatcher.onBackPressed()
                }
                "tab" -> pressAt(tabTarget.x / window.decorView.width, tabTarget.y / window.decorView.height)
                "switch" -> pressAt(.87f, .5f)
                "snack" -> messages.show("Alarm deleted", "Undo") {}
                "launch" -> SplashHandoff.revealContent(reveal)
                else -> shown = true
            }
        }
        Box(Modifier.fillMaxSize().background(Surfaces.page)) {
            when (scene) {
                "open", "back", "cancel" -> PageHost(route, { null }, { if (it == null) 0 else 1 },
                    { route = null }, Modifier.fillMaxSize()) { page ->
                    val title = when (scene) {
                        "open" -> if (page == null) "Network and Internet" else if (secondTake) "Internet" else "Adaptive connectivity"
                        "back" -> if (page == null) "Network and Internet" else if (secondTake) "Adaptive connectivity" else "Internet"
                        else -> if (page == null) "Settings" else "Apps"
                    }
                    val rows = when (title) {
                        "Apps" -> listOf("Recently opened apps", "Files", "Google", "See all apps", "Default apps")
                        "Adaptive connectivity" -> listOf("Auto-switch to mobile network", "Optimise network for battery life")
                        "Internet" -> listOf("Mobile data", "Wi-Fi", "Use Wi-Fi")
                        else -> listOf("Internet", "SIMs", "Aeroplane mode", "Hotspot and tethering", "Data Saver", "VPN", "Private DNS", "Adaptive connectivity")
                    }
                    PageScaffold(title, {}) {
                        Column(verticalArrangement = Arrangement.spacedBy(UiTokens.rowGap)) {
                            rows.forEachIndexed { i, name -> FamilyRow(RowPlace(i == 0, i == rows.lastIndex), name, null) {} }
                        }
                    }
                }
                "clock-card" -> androidx.compose.material3.Surface(
                    color = Surfaces.card,
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(UiTokens.outerCorner),
                    modifier = Modifier.align(Alignment.Center).fillMaxWidth().padding(16.dp).height(144.dp)
                ) { Box(Modifier.padding(24.dp)) { Text("07:00") } }
                "tab" -> Box(Modifier.align(Alignment.BottomCenter).onGloballyPositioned {
                    val bounds = it.boundsInWindow()
                    tabTarget = androidx.compose.ui.geometry.Offset(bounds.left + bounds.width * .30f,
                        bounds.top + 24f * resources.displayMetrics.density)
                }) {
                    FamilyNavBar(listOf(NavItem("Alarms", "alarm"), NavItem("World clock", "language"),
                        NavItem("Timers", "hourglass_empty"), NavItem("Stopwatch", "timer"), NavItem("Bedtime", "bedtime")),
                        selectedTab, { selectedTab = it })
                }
                "switch" -> Box(Modifier.align(Alignment.Center).fillMaxWidth().padding(horizontal = 16.dp)) {
                    SwitchRow(RowPlace.Alone, "Always-on display", null, checked) { checked = it }
                }
                "menu" -> Box(Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(top = 12.dp, end = 12.dp)) {
                    Box(Modifier.size(48.dp))
                    FamilyMenu(shown, {}, listOf("Clear history", "Choose theme", "Privacy Policy", "Send feedback", "Help"),
                        leading = { i -> Symbol(listOf(Glyph.HISTORY, Glyph.PALETTE, Glyph.SHIELD, Glyph.INFO, Glyph.HELP)[i]) }) {}
                }
                "dialog" -> if (shown) FamilyChoiceDialog(if (secondTake) "Choose theme" else "Select Private DNS Mode", {}, {
                    FamilyButton("Save", {})
                }, { FamilyButton("Cancel", {}, kind = ButtonKind.TEXT) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        (if (secondTake) listOf("Light", "Dark", "System default") else listOf("Off", "Automatic", "Private DNS provider hostname")).forEachIndexed { i, s ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                androidx.compose.material3.RadioButton(selected = i == 1, onClick = null)
                                Spacer(Modifier.width(12.dp))
                                Text(s)
                            }
                        }
                    }
                }
                "snack" -> MessageHost(messages, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 174.dp))
                "expand" -> if (shown) FamilyEditorSheet({}) {
                    Column(Modifier.fillMaxWidth().fillMaxHeight(.65f).padding(horizontal = 24.dp)) {
                        Text("08:30", style = MaterialTheme.typography.displayMedium)
                        Text("Upcoming alarm")
                    }
                }
                "launch" -> Box(Modifier.fillMaxSize().splashReveal(reveal)) {
                    PageScaffold("Alarms", null) {}
                }
            }
        }
    }
}
