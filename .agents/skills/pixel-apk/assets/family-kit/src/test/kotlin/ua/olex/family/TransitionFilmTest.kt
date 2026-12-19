package ua.olex.family

import androidx.activity.ComponentActivity
import androidx.activity.BackEventCompat
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ua.olex.family.film.FilmSpec
import ua.olex.family.film.film

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h300dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
open class TransitionFilmTest {
    protected open val dark = true
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val probe by lazy { ua.olex.family.film.FilmProbe(if (dark) "" else "light/") }
    private var pageColor = 0

    private fun scene(content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            FamilyTheme(dark = dark) {
                pageColor = Surfaces.page.toArgb()
                CompositionLocalProvider(LocalMotionProbe provides probe, androidx.compose.material3.LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                    Box(Modifier.fillMaxSize().background(Surfaces.page)) { content() }
                }
            }
        }
        compose.mainClock.advanceTimeBy(800)
    }

    private fun tabs(region: String) {
        var selected by mutableIntStateOf(0)
        scene {
            Column {
                Box(Modifier.weight(1f).fillMaxWidth().testTag("page")
                    .background(if (selected == 0) Color.White else Color.DarkGray)) {
                    Text(if (selected == 0) "First page" else "Second page")
                }
                Box(Modifier.width(180.dp).testTag("bar")) {
                    FamilyNavBar(listOf(NavItem("Home", "home"), NavItem("Apps", "apps")), selected, { selected = it })
                }
            }
        }
        val page = region == "page"
        compose.film(FilmSpec("tab-" + region, if (page) "cut" else "move", if (page) 64 else 480,
            pageColor, region, listOf(region)), probe) { click("Apps") }
    }

    private fun click(label: String) {
        val action = compose.onNodeWithText(label).fetchSemanticsNode().config[SemanticsActions.OnClick].action
        compose.runOnUiThread { check(action?.invoke() == true) }
    }

    private fun clockTab(icon: String) {
        var selected by mutableIntStateOf(0)
        scene {
            Box(Modifier.width(180.dp).testTag("clock-area")) {
                FamilyNavBar(listOf(NavItem("First", "home"), NavItem("Next", icon)), selected, { selected = it })
            }
        }
        compose.film(FilmSpec(icon, "move", if (icon == "bedtime") 880 else 640, pageColor, region = "clock-area", collection = "clock-films"), probe) { click("Next") }
    }

    private fun interrupt(part: String, at: Long) {
        var active by mutableStateOf(false)
        val fab = FabState()
        scene {
            Box(Modifier.fillMaxSize().testTag("interrupt")) {
                when (part) {
                    "pill" -> FamilyNavBar(listOf(NavItem("Home","home"), NavItem("Apps","apps")),
                        if (active) 1 else 0, { active = it == 1 })
                    "page" -> PageHost(if (active) "Child" else null, { null }, { if (it == null) 0 else 1 }, { active = false }) {
                        Text(it ?: "Home", Modifier.padding(16.dp))
                    }
                    "switch" -> PixelSwitch(active, onCheckedChange = { active = it })
                    "fab" -> FamilyFab("Create entry", Glyph.ADD, fab, {})
                    "expand" -> Box(Modifier.familyExpand().background(Surfaces.card)
                        .size(140.dp, if (active) 112.dp else 40.dp))
                }
            }
        }
        fun change(value: Boolean) = compose.runOnUiThread { active = value; fab.expanded = !value }
        compose.film(FilmSpec(part, "move", 640, pageColor, region = "interrupt",
            collection = "interruptions"), probe, atTime = { if (it == at) change(false) }) { change(true) }
        check(!active)
    }
    @Test fun interruptPill() = interrupt("pill",96)
    @Test fun interruptPage() = interrupt("page",128)
    @Test fun interruptSwitch() = interrupt("switch",192)
    @Test fun interruptFab() = interrupt("fab",128)
    @Test fun interruptExpand() = interrupt("expand",96)

    @Test fun globeTurn() = clockTab("language")
    @Test fun hourglassFlip() = clockTab("hourglass_empty")
    @Test fun stopwatchSweep() = clockTab("timer")
    @Test fun alarmFill() = clockTab("alarm")
    @Test fun bedtimeFill() = clockTab("bedtime")

    @Test fun selectedTabReversesItsGesture() {
        var selected by mutableIntStateOf(0)
        scene {
            FamilyNavBar(listOf(NavItem("First", "home"), NavItem("Map", "radar", true)), selected, { selected = it })
        }
        fun phase() = compose.runOnIdle { probe.read().getJSONObject("symbol:radar").getDouble("phase") }
        fun advance(frames: Int) = repeat(frames) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
        click("Map")
        advance(14)
        val moving = phase()
        check(moving > 0.1 && moving < 0.8) { "Expected an intermediate radar pose, got $moving (tab $selected)" }
        click("Map")
        advance(7)
        val returning = phase()
        check(returning > 0 && returning < moving) { "Expected reversal from $moving, got $returning" }
        advance(45)
        check(phase() == 0.0 && selected == 1)
    }

    @Test fun launchContent() {
        val reveal = RevealState()
        scene {
            Box(Modifier.fillMaxSize().splashReveal(reveal)) {
                Text("Clock", Modifier.padding(16.dp), style = MaterialTheme.typography.titleLarge)
            }
        }
        compose.film(FilmSpec("launch-content", "move", 416, pageColor, collection = "phone-films"), probe, atTime = { ms ->
            val age = ((ms + 16 - FamilyMotion.revealDelay).toFloat() / FamilyMotion.reveal).coerceIn(0f, 1f)
            compose.runOnUiThread { reveal.value = age }
        }) {}
    }

    @Test fun clockTabPress() {
        scene {
            Box(Modifier.width(180.dp).testTag("pressed-bar")) {
                FamilyNavBar(listOf(NavItem("First", "home"), NavItem("Next", "language")), 0, {})
            }
        }
        val bar = compose.onNodeWithTag("pressed-bar")
        compose.film(FilmSpec("tab-hold", "move", 944, pageColor, region = "pressed-bar", collection = "phone-films"), probe, atTime = { time ->
            if (time == 496L) bar.performTouchInput { up() }
        }) {
            bar.performTouchInput { down(Offset(width * .75f, 66f)) }
        }
    }

    @Test fun tabPage() = tabs("page")
    @Test fun tabBar() = tabs("bar")

    @Test @Config(qualifiers = "w448dp-h997dp-mdpi")
    fun pixelB1() = navigate("pixel-b1", listOf(80L to 0.000000f, 87L to 0.000000f, 96L to 0.001880f, 104L to 0.009801f))
    @Test @Config(qualifiers = "w448dp-h997dp-mdpi")
    fun pixelB2() = navigate("pixel-b2", listOf(29L to 0.000000f, 37L to 0.000000f, 46L to 0.000652f, 54L to 0.005572f, 62L to 0.012634f, 71L to 0.022477f, 79L to 0.032258f, 87L to 0.043430f, 96L to 0.055396f, 104L to 0.067940f))

    @Test @Config(qualifiers = "w448dp-h997dp-mdpi")
    fun pixelFullHoldLeft() = checkFullHold(BackEventCompat.EDGE_LEFT, .8511f, 25.32f, 1f)

    @Test @Config(qualifiers = "w448dp-h997dp-mdpi")
    fun pixelFullHoldRight() = checkFullHold(BackEventCompat.EDGE_RIGHT, .8509f, -.10f, -1f)

    @Test @Config(qualifiers = "w448dp-h997dp-mdpi")
    fun fullLeftCancelFilm() = fullCancelFilm(BackEventCompat.EDGE_LEFT, "hold-left")

    @Test @Config(qualifiers = "w448dp-h997dp-mdpi")
    fun fullRightCancelFilm() = fullCancelFilm(BackEventCompat.EDGE_RIGHT, "hold-right")

    private fun fullCancelFilm(edge: Int, name: String) {
        var popped = false
        scene {
            CompositionLocalProvider(LocalPageWindowRadius provides 49.25.dp) {
                PageHost("Child", { null }, { 1 }, { popped = true }) { Text(it ?: "Root") }
            }
        }
        val dispatcher = compose.activity.onBackPressedDispatcher
        compose.film(FilmSpec(name, "move", 576, pageColor, holds = listOf(64 to 192), collection = "phone-films"), probe, atTime = { time ->
            if (time == 32L) compose.runOnUiThread {
                dispatcher.dispatchOnBackProgressed(BackEventCompat(224f, 500f, 1f, edge, time))
            }
            if (time == 192L) compose.runOnUiThread { dispatcher.dispatchOnBackCancelled() }
        }) {
            compose.runOnUiThread {
                val event = BackEventCompat(0f, 500f, 0f, edge, 1L)
                dispatcher.dispatchOnBackStarted(event)
                dispatcher.dispatchOnBackProgressed(event)
            }
        }
        check(!popped)
    }

    private fun checkFullHold(edge: Int, measuredScale: Float, measuredX: Float, direction: Float) {
        var popped = false
        scene {
            CompositionLocalProvider(LocalPageWindowRadius provides 49.25.dp) {
                PageHost("Child", { null }, { 1 }, { popped = true }) { Text(it ?: "Root") }
            }
        }
        val dispatcher = compose.activity.onBackPressedDispatcher
        compose.runOnUiThread {
            val start = BackEventCompat(0f, 500f, 0f, edge, 16L)
            dispatcher.dispatchOnBackStarted(start)
            dispatcher.dispatchOnBackProgressed(start)
        }
        compose.mainClock.advanceTimeByFrame()
        fun progress(y: Float, time: Long) {
            compose.runOnUiThread {
                dispatcher.dispatchOnBackProgressed(BackEventCompat(224f, y, 1f, edge, time))
            }
            compose.mainClock.advanceTimeBy(48)
        }
        progress(500f, 32L)
        val hold = compose.runOnIdle { probe.read().getJSONObject("foreground") }
        check(kotlin.math.abs(hold.getDouble("scale") - measuredScale) * 448 <= 1)
        check(kotlin.math.abs(hold.getDouble("offsetXdp") - measuredX) <= 1)
        check(hold.getDouble("offsetYdp") == 0.0)
        check(kotlin.math.abs(hold.getDouble("cornerDp") - 49.25) < .01)
        // Source control: at half a screen of vertical drag, both layers stop at the 8 dp margin.
        progress(500f + direction * 600f, 80L)
        val height = compose.onRoot().fetchSemanticsNode().boundsInRoot.height
        val expectedY = direction * (height * .075 - 8)
        val layers = compose.runOnIdle { probe.read() }
        for (key in listOf("foreground", "under:root")) {
            check(kotlin.math.abs(layers.getJSONObject(key).getDouble("offsetYdp") - expectedY) < 1)
        }
        compose.runOnUiThread { dispatcher.dispatchOnBackCancelled() }
        compose.mainClock.advanceTimeBy(1200)
        val settled = compose.runOnIdle { probe.read() }
        check(!popped && !settled.has("under:root"))
        check(settled.getJSONObject("foreground").getDouble("scale") == 1.0)
    }

    private fun navigate(name: String, phone: List<Pair<Long, Float>>? = null) {
        val predictive = phone != null || name.startsWith("predictive-")
        val edge = if (phone != null) BackEventCompat.EDGE_RIGHT else BackEventCompat.EDGE_LEFT
        var finger = 0f
        var released = false
        var route by mutableStateOf(if (name == "page-forward") null else "Child")
        scene {
            if (predictive) probe.observe("gesture") { mapOf("input" to finger, "released" to if (released) 1 else 0) }
            CompositionLocalProvider(
                LocalPageWindowRadius provides (if (phone != null) 49.25.dp else null),
                LocalPageRefreshRate provides (if (phone != null) 120f else null),
            ) {
                PageHost(route, { null }, { if (it == null) 0 else 1 }, { route = null }) { key ->
                    Column(Modifier.fillMaxSize().background(Surfaces.page).padding(16.dp)) {
                        Text(key ?: "Home", style = MaterialTheme.typography.titleLarge)
                        SwitchRow(RowPlace.Alone, key ?: "Root setting", "Allow notifications", key != null) {}
                        SwitchRow(RowPlace.Alone, if (key == null) "Sound" else "Vibration", "Use system settings", key == null) {}
                        SwitchRow(RowPlace.Alone, if (key == null) "Appearance" else "Dark theme", null, key != null) {}
                    }
                }
            }
        }
        val dispatcher = compose.activity.onBackPressedDispatcher
        val release: (Long) -> Unit = { time ->
            if (phone != null) {
                for ((sampleTime, progress) in phone) {
                    if (sampleTime <= time - 16 || sampleTime > time) continue
                    compose.runOnUiThread {
                        finger = progress
                        val event = BackEventCompat(180f * progress, 80f, progress, edge, sampleTime)
                        if (sampleTime == phone.first().first) dispatcher.dispatchOnBackStarted(event)
                        dispatcher.dispatchOnBackProgressed(event)
                    }
                }
            } else if (predictive && time in 16L..304L) compose.runOnUiThread {
                finger = time / 304f
                dispatcher.dispatchOnBackProgressed(BackEventCompat(180f * finger, 80f, finger, edge, time))
            }
            if (predictive && time == (if (phone != null) 112L else 384L)) compose.runOnUiThread {
                released = true
                if (name.endsWith("cancel")) dispatcher.dispatchOnBackCancelled() else dispatcher.onBackPressed()
            }
        }
        compose.film(FilmSpec(name, "move", if (predictive) 864 else 512, pageColor, overshoot = name.endsWith("cancel"), holds = if (phone != null) emptyList() else if (predictive) listOf(320 to 400) else emptyList()), probe, release) {
            compose.runOnUiThread {
                if (!predictive) route = if (name == "page-forward") "Child" else null
                else if (phone == null) dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 80f, 0f, edge))
            }
        }
        check((route == null) == (name == "page-back" || (name.endsWith("commit") || phone != null)))
    }

    @Test fun pageForward() = navigate("page-forward")
    @Test fun pageBack() = navigate("page-back")
    @Test fun predictiveCommit() = navigate("predictive-back-commit")
    @Test fun predictiveCancel() = navigate("predictive-back-cancel")

    private fun fab(expand: Boolean) {
        val state = FabState().apply { expanded = !expand }
        val dispatch = NestedScrollDispatcher()
        scene {
            Box(Modifier.size(144.dp, 92.dp).testTag("fab-area").background(Surfaces.page).fabScroll(state)) {
                Box(Modifier.nestedScroll(remember { object : NestedScrollConnection {} }, dispatch)) {
                    FamilyFab("Add", Glyph.ADD, state, {})
                }
            }
        }
        compose.film(FilmSpec(if (expand) "fab-expand" else "fab-collapse", "move", 480, pageColor, region = "fab-area"), probe) {
            compose.runOnUiThread {
                dispatch.dispatchPreScroll(Offset(0f, if (expand) 24f else -24f), NestedScrollSource.UserInput)
            }
        }
        check(state.expanded == expand)
    }

    @Test fun fabCollapse() = fab(false)
    @Test fun fabExpand() = fab(true)

    @Test fun switchToggle() = toggle(false)
    @Test fun switchOff() = toggle(true)

    private fun toggle(initial: Boolean) {
        var on by mutableStateOf(initial)
        scene {
            Box(Modifier.width(180.dp)) {
                SwitchRow(RowPlace.Alone, "Alarm", null, on) { on = it }
                // Transparent fixed crop over the trailing switch. It does not intercept input.
                Spacer(Modifier.align(Alignment.CenterEnd).padding(end = 12.dp).size(60.dp, 44.dp).testTag("thumb"))
            }
        }
        val name = if (initial) "switch-off" else "switch-toggle"
        compose.film(FilmSpec(name, "move", 400, pageColor, "thumb", collection = if (initial) "phone-films" else "film"), probe) { click("Alarm") }
        check(on != initial)
    }

    @Test fun symbolGesture() {
        var active by mutableStateOf(false)
        val icon = MorphIcons.of(MorphIcons.moving.sorted().first())
        check(icon.onMs > 0)
        scene { Box(Modifier.size(48.dp).testTag("symbol")) { MorphSymbol(icon, active, size = 48.dp) } }
        compose.film(FilmSpec("symbol-gesture", "move", icon.onMs + 80, pageColor, "symbol", overshoot = true), probe) {
            compose.runOnUiThread { active = true }
        }
    }

    private fun message(dismiss: Boolean) {
        val messages = Messages()
        scene {
            Box(Modifier.fillMaxSize()) {
                Spacer(Modifier.align(Alignment.BottomCenter).padding(bottom = 90.dp).fillMaxWidth().height(64.dp).testTag("message-area"))
                FamilyFab("Add", Glyph.ADD, rememberFabState(), {}, Modifier.align(Alignment.BottomEnd))
                MessageHost(messages, above = 90.dp, modifier = Modifier.align(Alignment.BottomCenter))
            }
        }
        if (dismiss) {
            compose.runOnUiThread { messages.show("Saved") }
            compose.mainClock.advanceTimeBy(400)
        }
        compose.film(FilmSpec(if (dismiss) "snackbar-out" else "snackbar-in", "move", 420, pageColor, "message-area"), probe) {
            if (dismiss) {
                val action = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss))
                    .fetchSemanticsNode().config[SemanticsActions.Dismiss].action
                compose.runOnUiThread { check(action?.invoke() == true) }
            } else compose.runOnUiThread { messages.show("Saved") }
        }
    }

    @Test fun snackbarIn() = message(false)
    @Test fun snackbarOut() = message(true)

    @Test fun choiceChange() {
        var option by mutableIntStateOf(0)
        scene { ConnectedChoice(listOf("One", "Two"), option, { option = it }, Modifier.testTag("choices")) }
        compose.film(FilmSpec("choice-change", "move", 420, pageColor, "choices"), probe) { click("Two") }
        check(option == 1)
    }

    @Test fun numberTick() {
        var number by mutableStateOf("19")
        scene { Box(Modifier.size(84.dp, 72.dp).testTag("digits")) { RollingNumber(number, MaterialTheme.typography.displayLarge) } }
        compose.film(FilmSpec("number-tick", "move", 420, pageColor, "digits", overshoot = true), probe) {
            compose.runOnUiThread { number = "20" }
        }
    }

    private fun loadFilm(refresh: Boolean) {
        var load by mutableStateOf<Load<String>>(if (refresh) Load.Ready("Cached") else Load.Loading)
        val messages = Messages()
        scene {
            LoadHost(load, messages, Modifier.size(144.dp, 64.dp).testTag("result-area"),
                skeleton = { Box(Modifier.padding(8.dp).size(80.dp, 24.dp).background(Surfaces.control)) },
                empty = { Text("No results") }) { title ->
                Text(title, Modifier.padding(8.dp), style = MaterialTheme.typography.titleLarge)
            }
        }
        val name = if (refresh) "load-refresh" else "load-first"
        compose.film(FilmSpec(name, if (refresh) "move" else "cut", if (refresh) 688 else 96, pageColor,
            region = "result-area", stable = listOf("result-area")), probe, atTime = { time ->
            if (refresh && time == 416L) compose.runOnUiThread { load = Load.Ready("Updated") }
        }) {
            compose.runOnUiThread { load = if (refresh) Load.Ready("Cached", refreshing = true) else Load.Ready("Updated") }
        }
    }

    @Test fun skeletonToContent() = loadFilm(false)
    @Test fun refreshContent() = loadFilm(true)

    @Test fun busyButton() {
        var busy by mutableStateOf(false)
        var glyph by mutableStateOf(Glyph.REFRESH)
        scene {
            Box(Modifier.size(118.dp, 56.dp).testTag("busy-area")) {
                FamilyButton("Save", {}, Modifier.testTag("action"), glyph = glyph, busy = busy)
            }
        }
        compose.film(FilmSpec("load-busy", "move", 688, pageColor, region = "busy-area",
            stable = listOf("action")), probe, atTime = { time ->
            if (time == 416L) compose.runOnUiThread { glyph = Glyph.CHECK; busy = false }
        }) { compose.runOnUiThread { busy = true } }
    }
}

class LightTransitionFilmTest : TransitionFilmTest() { override val dark = false }
