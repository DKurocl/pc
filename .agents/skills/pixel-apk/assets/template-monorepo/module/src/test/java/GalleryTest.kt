package @PACKAGE@

import android.graphics.Bitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import kotlin.math.ceil
import kotlin.math.floor
import org.json.JSONArray
import org.json.JSONObject
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ua.olex.family.*
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w448dp-h950dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GalleryTest {
    @get:Rule val compose = createComposeRule()

    /** Capture the incoming tab in this app at the Compose clock's actual timestamps. */
    @Test @Config(qualifiers = "w448dp-h997dp-xxhdpi")
    fun appTabFilm() = recordTab(true)

    @Test @Config(qualifiers = "w448dp-h997dp-xxhdpi")
    fun appTabFilmLight() = recordTab(false)

    private fun recordTab(dark: Boolean) {
        compose.setContent { FamilyTheme(dark = dark) { CounterApp("Counter") } }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        val tab = compose.onNode(androidx.compose.ui.test.hasText("Settings") and androidx.compose.ui.test.isSelectable())
        val bounds = tab.fetchSemanticsNode().boundsInRoot
        val folder = File(if (dark) "build/reports/app-tab-film" else "build/reports/light/app-tab-film").apply { mkdirs() }
        val contentFolder = folder.resolve("content").apply { mkdirs() }
        val times = mutableListOf<Long>()
        val origin = compose.mainClock.currentTime
        fun captureTab() {
            val t = compose.mainClock.currentTime - origin
            val root = compose.onRoot().captureToImage().asAndroidBitmap()
            // Compare only the page body. Omit the moving FAB, bar, system insets and status text.
            val body = Bitmap.createBitmap(root, root.width / 10, root.height / 5,
                root.width * 4 / 5, root.height / 3)
            val reduced = Bitmap.createScaledBitmap(body, 180, 180 * body.height / body.width, true)
            contentFolder.resolve("$t.png").outputStream().use { check(reduced.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val b = Bitmap.createBitmap(root, bounds.left.toInt(), bounds.top.toInt(), bounds.width.toInt(), bounds.height.toInt())
            folder.resolve("$t.png").outputStream().use { check(b.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            check(t == compose.mainClock.currentTime - origin)
            times.add(t)
        }
        captureTab()
        val action = tab.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action
        compose.runOnUiThread { check(action?.invoke() == true) }
        repeat(24) { compose.mainClock.advanceTimeByFrame(); captureTab() }
        val data = org.json.JSONObject().put("density", compose.density.density.toDouble()).put("times_ms", org.json.JSONArray(times))
        folder.resolve("capture.json").writeText(data.toString())
    }

    private fun capture(screen: String, variant: String, regions: Map<String, SemanticsNodeInteraction> = emptyMap()) {
        compose.waitForIdle()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        val folder = File("build/reports/ui-previews").apply { mkdirs() }
        folder.resolve("$screen-$variant.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        if (regions.isNotEmpty()) {
            val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
            val bounds = JSONObject()
            regions.forEach { (name, node) ->
                val box = node.fetchSemanticsNode().boundsInRoot
                val x = floor(box.left - root.left).toInt()
                val y = floor(box.top - root.top).toInt()
                val right = ceil(box.right - root.left).toInt()
                val bottom = ceil(box.bottom - root.top).toInt()
                require(x in 0 until right && y in 0 until bottom && right <= bitmap.width && bottom <= bitmap.height)
                bounds.put(name, JSONArray(listOf(x, y, right - x, bottom - y)))
            }
            val report = JSONObject().put("size_px", JSONArray(listOf(bitmap.width, bitmap.height)))
                .put("density", compose.density.density.toDouble()).put("regions", bounds)
            folder.resolve("$screen-$variant.regions.json").writeText(report.toString(2))
        }
    }

    private fun captureWithNavigation(screen: String, variant: String) {
        // This specimen is the settled state. Gesture timing belongs to the frame-stepped films.
        compose.mainClock.advanceTimeBy(1000)
        val nav = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)
            and hasAnyDescendant(hasText("Count")), useUnmergedTree = true)
        capture(screen, variant, mapOf("bottom-bar" to nav))
    }

    private fun tab(label: String) {
        // Select through the same accessibility action without starting a native touch ripple.
        // The native ripple has its own clock on Linux and can outlive a Compose clock advance.
        compose.onNodeWithText(label).assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
            .performSemanticsAction(SemanticsActions.OnClick)
    }

    /** Drive the activity's own composable, including empty, populated and selection states. */
    private fun gallery(variant: String, dark: Boolean, scale: Float) {
        var specimens by androidx.compose.runtime.mutableStateOf(false)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale)) {
                FamilyTheme(dark = dark) {
                    Surface(Modifier.fillMaxSize(), color = Surfaces.page) {
                        if (specimens) AdditionalStates() else CounterApp("Counter")
                    }
                }
            }
        }
        capture("count", variant)
        tab("History")
        capture("empty-history", variant)
        compose.onNodeWithText("Open counter").performClick()
        compose.onNodeWithContentDescription("Add").performClick()
        compose.onNodeWithText("Count increased to 1").assertExists()
        capture("added", variant)
        val action = compose.onNodeWithContentDescription("Add").fetchSemanticsNode().boundsInRoot
        val message = compose.onNodeWithText("Count increased to 1").fetchSemanticsNode().boundsInRoot
        org.junit.Assert.assertTrue("Snackbar covers the FAB", action.bottom <= message.top)
        compose.mainClock.advanceTimeBy(6000)
        tab("Settings")
        compose.onNodeWithText("Enable counting").assertIsOn()
        captureWithNavigation("settings", variant)
        compose.onNodeWithText("Unit").performClick()
        compose.onNodeWithText("Sets").performClick().assertIsSelected()
        capture("choose-unit", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        tab("History")
        captureWithNavigation("history-total", variant)
        compose.onNodeWithText("Entries").performClick()
        captureWithNavigation("history-entries", variant)
        compose.runOnIdle { specimens = true }
        capture("component-states", variant)
    }

    @Test fun light() = gallery("light", false, 1f)
    @Test fun dark() = gallery("dark", true, 1f)
    @Test fun largeLight() = gallery("light-200", false, 2f)
    @Test fun largeDark() = gallery("dark-200", true, 2f)
}

/** States that the counter's default session does not display together. */
@Composable
private fun AdditionalStates() {
    val reveal = remember { RevealState(1f) }
    val compact = remember { FabState().apply { expanded = false } }
    Column(Modifier.splashReveal(reveal)) {
        FamilyTopBar("Status", null, actions = { HeaderAction(Glyph.SETTINGS, "Settings", {}) })
        val bad = Status.bad()
        HeroCard(Modifier.cardPress(), container = bad.paper) {
            androidx.compose.material3.Text("Needs attention", color = bad.ink)
        }
        val warning = Status.warn()
        HeroCard(container = warning.paper) { androidx.compose.material3.Text("Paused", color = warning.ink) }
        SwitchRow(RowPlace.Alone, "Use notifications", "Permission required", false, enabled = false) {}
        FamilyFab("Add", Glyph.ADD, compact, {})
        FamilyNavBar(listOf(NavItem("Count", "home"), NavItem("Settings", "settings"), NavItem("History", "history")), 1, {}, floating = true)
    }
}
