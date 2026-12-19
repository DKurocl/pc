package ua.olex.family

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w448dp-h998dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
open class LosslessPartTest {
    protected open val dark = false
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun capture(name: String, node: SemanticsMatcher, content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            FamilyTheme(dark = dark) {
                val palette = if (dark) darkColorScheme(surfaceContainerHigh = Color(0xff1d1f26),
                    surfaceContainerLow = Color(0xff121318), surfaceContainerHighest = Color(0xff23252e),
                    error = Color(0xfffa746f)) else lightColorScheme(surfaceContainerHigh = Color(0xffe7e7f1),
                    surfaceContainerHighest = Color(0xffe1e2ed), primary = Color(0xff4d5e8b),
                    onPrimary = Color(0xfff9f8ff), outline = Color(0xff797a84))
                MaterialTheme(colorScheme = palette) {
                    Box(Modifier.fillMaxSize().background(Surfaces.page)) { content() }
                }
            }
        }
        compose.mainClock.advanceTimeBy(800)
        val bitmap = compose.onNode(node, useUnmergedTree = true).captureToImage().asAndroidBitmap()
        val out = File("build/reports/lossless-parts/" + if (dark) "dark" else "light").apply { mkdirs() }
        out.resolve("$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    @Test fun switches() = capture("switch", hasTestTag("part")) {
        Row(Modifier.testTag("part"), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            PixelSwitch(true); PixelSwitch(false)
        }
    }
    @Test fun dialog() = capture("dialog", isDialog()) {
        FamilyChoiceDialog("Choose a network setting", {}, { FamilyButton("Save", {}, kind = ButtonKind.PRIMARY) },
            { FamilyButton("Cancel", {}, kind = ButtonKind.TEXT) }) {
            Column {
                listOf("Off", "Automatic", "Provider hostname").forEachIndexed { i, label ->
                    Row(verticalAlignment = Alignment.CenterVertically) { RadioButton(i == 2, {}); Text(label) }
                }
                OutlinedTextField("example.test", {}, singleLine = true)
            }
        }
    }
    @Test fun menu() = capture("menu", isPopup()) {
        FamilyMenu(true, {}, listOf("History", "Choose theme", "Settings", "Help", "Feedback"),
            leading = { EntryIcon(listOf(Glyph.HISTORY, Glyph.EDIT, Glyph.SETTINGS, Glyph.HELP, Glyph.INFO)[it]) }) {}
    }
    @Test fun snackbar() = capture("snackbar", hasTestTag("part")) {
        val messages = remember { Messages() }
        LaunchedEffect(messages) { messages.show("Item deleted", "Undo") {} }
        Column(Modifier.fillMaxWidth().testTag("part"), horizontalAlignment = Alignment.End) {
            MessageHost(messages)
            Spacer(Modifier.height(18.dp))
            FamilyIconFab("Add", Glyph.ADD, {}, Modifier.padding(end = 16.dp))
        }
    }
    @Test fun editor() = capture("editor", isDialog()) {
        FamilyItemEditor(true, {}, {}, {}) {
            Text("Edit alarm")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                listOf("M","T","W","T","F","S","S").forEachIndexed { i, day -> FamilyChip(day, i < 5, {}) }
            }
            listOf("Sound", "Vibration", "Label").forEach { label ->
                Box(Modifier.fillMaxWidth().height(48.dp), contentAlignment = Alignment.CenterStart) { Text(label) }
            }
        }
    }
    @Test fun picker() = capture("picker", isDialog()) {
        FamilyTimePickerDialog(7, 30, false, {}) { _, _ -> }
    }
    @Test fun delete() = capture("swipe", hasTestTag("part")) {
        Box(Modifier.size(248.dp, 155.dp).testTag("part")) { DeleteBackground() }
    }
}

class DarkLosslessPartTest : LosslessPartTest() { override val dark = true }
