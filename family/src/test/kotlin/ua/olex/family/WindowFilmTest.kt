package ua.olex.family

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Sample the actual Compose popup/dialog root. System window alpha is external to this capture. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h600dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
open class WindowFilmTest {
    protected open val dark = true
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun record(name: String, interrupt: Boolean = false) {
        var visible by mutableStateOf(false)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            FamilyTheme(dark = dark) {
                Box(Modifier.fillMaxSize().background(Surfaces.page)) {
                    Box(Modifier.align(Alignment.TopEnd)) {
                        FamilyButton("Actions", { visible = true })
                        if (name == "menu") FamilyMenu(visible, { visible = false },
                            listOf("View history", "Rename", "Archive", "Settings", "Help")) {}
                    }
                    if (visible && name == "dialog") FamilyDialog("Connection", { visible = false },
                        { FamilyButton("Save", { visible = false }) }, { FamilyButton("Cancel", { visible = false }) }) {
                        Text("Use the selected connection mode.")
                    }
                    if (name == "editor" && (interrupt || visible)) {
                        val body: @Composable ColumnScope.() -> Unit = { Column(Modifier.fillMaxWidth().height(320.dp).padding(24.dp)) { Text("Edit timer") } }
                        if (interrupt) FamilyEditorSheet(visible, { visible = false }, body)
                        else FamilyEditorSheet({ visible = false }, body)
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(800)
        val base = File("build/reports", if (dark) "" else "light")
        val out = File(File(base, if (interrupt) "interruptions" else "window-films"), if (interrupt && name == "editor") "sheet" else name).apply { mkdirs() }
        val origin = compose.mainClock.currentTime
        val matcher = if (name == "menu") isPopup() else isDialog()
        val frames = JSONArray()
        fun capture() {
            val ms = compose.mainClock.currentTime - origin
            val match = compose.onAllNodes(matcher, useUnmergedTree = true)
            val count = match.fetchSemanticsNodes().size
            check(count <= 1)
            val row = JSONObject().put("t_ms", ms).put("window", count == 1)
            if (count == 1) {
                val bitmap = match[0].captureToImage().asAndroidBitmap()
                val file = ms.toString().padStart(4, '0') + ".png"
                out.resolve(file).outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                row.put("file", file).put("width_px", bitmap.width).put("height_px", bitmap.height)
            }
            frames.put(row)
        }
        capture()
        compose.runOnUiThread { visible = true }
        repeat(if (interrupt) 54 else 32) { index ->
            compose.mainClock.advanceTimeByFrame(); capture()
            if (interrupt && index == (if (name == "menu") 7 else 9)) compose.runOnUiThread { visible = false }
        }
        check(frames.getJSONObject(frames.length()-1).getBoolean("window") == !interrupt)
        out.resolve("frames.json").writeText(frames.toString(2))
    }

    @Test fun menuActionsAndDismissRemainAccessible() {
        var open by mutableStateOf(false)
        var selected = -1
        compose.setContent {
            FamilyTheme {
                Box {
                    FamilyButton("Actions", { open = true })
                    FamilyMenu(open, { open = false }, listOf("Rename", "Archive")) { selected = it }
                }
            }
        }
        compose.onNodeWithText("Actions").performClick()
        compose.onNodeWithText("Archive").assertHasClickAction().performClick()
        compose.waitForIdle()
        compose.runOnIdle { check(selected == 1 && !open) }
        compose.onNodeWithText("Archive").assertDoesNotExist()
    }

    @Test fun interruptMenu() = record("menu", true)
    @Test fun interruptSheet() = record("editor", true)
    @Test fun menu() = record("menu")
    @Test fun dialog() = record("dialog")
    @Test fun editor() = record("editor")
}

class LightWindowFilmTest : WindowFilmTest() { override val dark = false }
