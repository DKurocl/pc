package ua.olex.lab

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ua.olex.family.*

/** Render shipping parts at the physical reference's width, density and font scale. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w448dp-h850dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StaticReferenceTest {
    @get:Rule val compose = createComposeRule()

    private fun render(name: String, content: @Composable () -> Unit) {
        compose.setContent {
            check(LocalDensity.current.density == 3f && LocalDensity.current.fontScale == 1f)
            FamilyTheme(dark = true) {
                Surface(modifier = Modifier.fillMaxSize(), color = Surfaces.page, contentColor = MaterialTheme.colorScheme.onSurface) { Box { content() } }
            }
        }
        compose.waitForIdle()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        check(bitmap.width == 1344)
        val out = File("build/reports/lab/pixel-parts").apply { mkdirs() }
        out.resolve("$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    @Test fun typographyRoles() {
        render("type") {
            Column {
                FamilyTopBar("Display and touch", {}, modifier = Modifier.testTag("title-block"))
                Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
                    GroupTitle("Brightness")
                    FamilyRow(RowPlace.Alone, "Brightness level", "60%", Modifier.testTag("type-row"))
                }
                Box(Modifier.testTag("type-bar")) {
                    FamilyNavBar(listOf(NavItem("Alarms", "alarm"), NavItem("World clock", "language"), NavItem("Timers", "timer"),
                        NavItem("Stopwatch", "schedule"), NavItem("Bedtime", "bedtime")), 1, {})
                }
            }
        }
        val result = org.json.JSONObject()
        for ((label, role) in listOf("Display and touch" to "page title", "Brightness" to "section",
            "Brightness level" to "row title", "60%" to "summary", "World clock" to "bar label")) {
            val node = compose.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode()
            val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            compose.runOnUiThread { check(node.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action?.invoke(layouts) == true) }
            val layout = layouts.single(); val bounds = node.boundsInRoot
            val style = layout.layoutInput.style
            result.put(role, org.json.JSONObject().put("baseline_px", (bounds.top + layout.firstBaseline).toDouble())
                .put("bounds_px", org.json.JSONArray(listOf(bounds.left, bounds.top, bounds.right, bounds.bottom)))
                .put("size_sp", style.fontSize.value.toDouble()).put("line_height_sp", style.lineHeight.value.toDouble())
                .put("weight", style.fontWeight?.weight ?: 400).put("tracking_sp", style.letterSpacing.value.toDouble()))
        }
        for (tag in listOf("title-block", "type-row", "type-bar")) {
            val rect = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            result.put(tag, org.json.JSONArray(listOf(rect.left, rect.top, rect.right, rect.bottom)))
        }
        File("build/reports/lab/pixel-parts/type.json").writeText(result.toString(2))
    }

    @Test fun groupedRows() = render("rows") {
        Column(Modifier.fillMaxWidth().padding(horizontal = UiTokens.pageGutter, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(UiTokens.rowGap)) {
            FamilyRow(RowPlace(true, false), "Display", "Brightness and colour")
            FamilyRow(RowPlace(false, false), "Sound", "Playback volume")
            FamilyRow(RowPlace(false, true), "Appearance", "System default")
        }
    }

    @Test fun switches() = render("switches") {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(UiTokens.rowGap)) {
            SwitchRow(RowPlace(true, false), "Automatic mode", "Use the device preference when the display changes", false) {}
            SwitchRow(RowPlace(false, true), "Reminders", "Notify when the next interval begins", true) {}
        }
    }

    @Test fun card() = render("card") {
        Box(Modifier.fillMaxWidth().padding(16.dp)) {
            HeroCard(container = Surfaces.card) { Text("Timer", style = MaterialTheme.typography.titleLarge) }
        }
    }

    private fun bar(name: String, index: Int) = render(name) {
        FamilyNavBar(listOf(NavItem("Alarm", "alarm"), NavItem("World", "language"), NavItem("Timers", "hourglass_empty"),
            NavItem("Watch", "timer"), NavItem("Night", "bedtime")), index, {})
    }

    @Test fun worldBar() = bar("world", 1)
    @Test fun timerBar() = bar("timer", 2)
    @Test fun stopwatchBar() = bar("stopwatch", 3)

    @Test fun search() = render("search") {
        DirectorySearch("Search settings", "", false, {}, {}, {}, Modifier.padding(16.dp))
    }

    @Test fun dialog() = render("dialog") {
        val style = contentTopics().single { it.id == "dialog" }.variants[1]
        Box(Modifier.fillMaxWidth().padding(24.dp)) { style.content(TuneValues(emptyMap())) }
    }

    @Test fun sheet() = render("sheet") {
        val style = contentTopics().single { it.id == "sheet" }.variants.first()
        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black).padding(top = 16.dp)) { style.content(TuneValues(emptyMap())) }
    }

    @Test fun action() = render("action") {
        FamilyIconFab("Add", Glyph.ADD, {})
    }
}
