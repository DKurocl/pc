package @PACKAGE@

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ua.olex.family.FamilyTheme
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w448dp-h997dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GalleryTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val data = mutableStateListOf<Device>().apply { addAll(sampleDevices) }

    private fun start(dark: Boolean = false, scale: Float = 1f): StateRestorationTester {
        RuntimeEnvironment.setFontScale(scale)
        val restore = StateRestorationTester(compose)
        restore.setContent {
            FamilyTheme(dark = dark) {
                    DeviceDirectory("Devices", data, { id, label ->
                        val index = data.indexOfFirst { it.id == id }
                        data[index] = data[index].copy(label = label)
                    })
            }
        }
        return restore
    }
    private fun shot(name: String, node: SemanticsNodeInteraction = compose.onRoot()) {
        val image = node.captureToImage().asAndroidBitmap()
        val folder = File("build/reports/ui-previews").apply { mkdirs() }
        folder.resolve("$name.png").outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }
    private fun back() = compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
    private fun field() = compose.onNode(hasSetTextAction())
    private fun openSearch() = compose.onNodeWithText("Search devices").performClick()

    @Test fun largeDarkDetail() {
        start(dark = true, scale = 2f)
        compose.onNodeWithText("Kitchen speaker").performClick()
        compose.onNodeWithText("Rename").assertIsDisplayed()
        shot("detail-dark-200")
    }

    @Test fun browseAtPhoneDensity() {
        start(dark = true)
        shot("browse-dark")
    }

    // Robolectric #8460 affects editable dialogs with a custom wide viewport.
    @Config(qualifiers = "w320dp-h850dp-xxhdpi")
    @Test fun queryRenameUndoAndReturn() {
        val restore = start(dark = true)
        openSearch()
        field().assertIsFocused().performTextInput("speaker")
        compose.onNodeWithText("Studio headphones").assertDoesNotExist()
        compose.onNodeWithText("Desk speaker").performClick()
        compose.onNodeWithText("Rename").assertIsDisplayed()
        shot("detail-dark")
        compose.onNodeWithText("Rename").performSemanticsAction(SemanticsActions.OnClick)
        shot("rename-dialog-dark", compose.onNode(isDialog()))
        field().performTextReplacement("   ")
        compose.onNodeWithText("Save").assertIsNotEnabled()
        field().performTextReplacement(" Office speaker ")
        compose.onNodeWithText("Save").performClick()
        compose.onAllNodesWithText("Office speaker").assertCountEquals(2)
        compose.onNodeWithText("Undo").performClick()
        compose.onAllNodesWithText("Desk speaker").assertCountEquals(2)
        compose.onNodeWithText("Rename").performSemanticsAction(SemanticsActions.OnClick)
        field().performTextReplacement("discard me")
        compose.onNodeWithText("Cancel").performClick()
        restore.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Rename").assertIsDisplayed()
        back()
        field().assertTextContains("speaker")
        compose.onNodeWithText("Kitchen speaker").assertIsDisplayed()
        shot("results-dark")
        back()
        compose.onNodeWithText("Search devices").assertIsDisplayed()
    }

    @Test fun largeTextNoMatchesAndClear() {
        start(scale = 2f)
        openSearch()
        field().performTextInput("Missing device")
        compose.onNodeWithText("No matches").assertIsDisplayed()
        shot("empty-light-200")
        compose.onNodeWithContentDescription("Clear search").performClick()
        field().assertIsFocused()
        compose.onNodeWithText("Desk speaker").assertIsDisplayed()
    }

    @Test fun filteredScrollSurvivesDetailAndRecreation() {
        data.clear()
        repeat(90) { data.add(Device("id-$it", "Speaker $it", "Speaker")) }
        val restore = start()
        openSearch()
        field().performTextInput("speaker")
        compose.onNodeWithTag("device-list").performScrollToKey("id-60")
        val row = compose.onNodeWithText("Speaker 60")
        val before = row.fetchSemanticsNode().boundsInRoot.top
        row.performClick()
        restore.emulateSavedInstanceStateRestore()
        back()
        field().assertTextContains("speaker")
        check(kotlin.math.abs(row.fetchSemanticsNode().boundsInRoot.top - before) <= compose.density.density)
    }

    @Config(qualifiers = "w320dp-h850dp-xxhdpi")
    @Test fun largeFontReachesDialogWindow() {
        start(dark = true, scale = 2f)
        compose.onNodeWithText("Desk speaker").performClick()
        compose.onNodeWithText("Rename").performClick()
        compose.onNodeWithText("Rename device").assertIsDisplayed()
        val height = compose.onNodeWithText("Rename device").fetchSemanticsNode().boundsInRoot.height
        // A 2x headline must be taller than the normal 32 dp line at this density.
        check(height > 40 * compose.density.density)
        shot("rename-dialog-dark-200", compose.onNode(isDialog()))
    }

    @Test fun emptyDirectoryAndMissingSelectionRecover() {
        start()
        compose.onNodeWithText("Desk speaker").performClick()
        compose.runOnIdle { data.clear() }
        compose.onNodeWithText("No devices yet").assertIsDisplayed()
        compose.onNodeWithText("Rename").assertDoesNotExist()
    }
}
