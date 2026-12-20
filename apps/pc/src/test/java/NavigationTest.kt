package ua.olex.pc

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.Role
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ua.olex.family.*

/** Coming back from a page finds the page under it where it was left. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w448dp-h950dp-xhdpi")
class NavigationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val paired = Paired("DESKTOP 7800X3D", "192.168.31.166", "100.101.102.103", PORT, "60cf8476588f", "192.168.31.255",
        "ab".repeat(32), "192.168.31.166", "1.0.0")

    @Test fun backKeepsTheScrollPosition() = scrolledHomeComesBack {
        compose.onNodeWithContentDescription("Back").performClick()
    }

    /** The phone's Back gesture: the page is pulled away with the home page drawn under it, then let go. */
    @Test fun backGestureKeepsTheScrollPosition() = scrolledHomeComesBack {
        val back = compose.activity.onBackPressedDispatcher
        compose.runOnUiThread { back.dispatchOnBackStarted(BackEventCompat(10f, 500f, 0f, BackEventCompat.EDGE_LEFT)) }
        for (i in 1..10) {
            compose.runOnUiThread { back.dispatchOnBackProgressed(BackEventCompat(10f + i * 30, 500f, i / 10f, BackEventCompat.EDGE_LEFT)) }
            compose.mainClock.advanceTimeBy(16)
        }
        compose.runOnUiThread { back.onBackPressed() }
    }

    private fun scrolledHomeComesBack(goBack: () -> Unit) {
        val online = Json.state(File("../../protocol/fixtures/state.json").readText())
        val ui = Ui(paired, Link.Online(online, Via.HOME, "192.168.31.166"), atHome = true)
        compose.setContent {
            FamilyTheme(dark = false) {
                Surface(Modifier.fillMaxSize(), color = Surfaces.page) { PcApp(ui, Actions.None, Messages(), now = { 1766180400L }) }
            }
        }
        tab("Control")
        compose.onNodeWithText("Keyboard").performScrollTo()
        compose.onNodeWithText("Media").assertIsNotDisplayed()
        compose.onNodeWithText("Keyboard").performClick()
        compose.mainClock.advanceTimeBy(1000)
        goBack()
        compose.mainClock.advanceTimeBy(1000)
        compose.waitForIdle()
        compose.onNodeWithText("Keyboard").assertIsDisplayed()
        compose.onNodeWithText("Media").assertIsNotDisplayed()
    }

    /** The PC drops off for a moment (the stream reconnecting after the app was away): the page is short, then full again. */
    @Test fun aMomentarilyShortPageComesBackWhereItWas() {
        val full = Ui(paired, Link.Online(Json.state(File("../../protocol/fixtures/state.json").readText()), Via.HOME, "192.168.31.166"), atHome = true)
        var ui by mutableStateOf(full)
        compose.setContent {
            FamilyTheme(dark = false) {
                Surface(Modifier.fillMaxSize(), color = Surfaces.page) { PcApp(ui, Actions.None, Messages(), now = { 1766180400L }) }
            }
        }
        tab("Control")
        compose.onNodeWithText("Keyboard").performScrollTo()
        ui = full.copy(link = Link.Checking)
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        ui = full
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        compose.onNodeWithText("Keyboard").assertIsDisplayed()
        compose.onNodeWithText("Media").assertIsNotDisplayed()
    }

    /** Scrolling back up by hand stays up: only a page that shrank by itself is put back. */
    @Test fun scrollingUpByHandIsKept() {
        var ui by mutableStateOf(Ui(paired, Link.Online(Json.state(File("../../protocol/fixtures/state.json").readText()), Via.HOME, "192.168.31.166"), atHome = true))
        compose.setContent {
            FamilyTheme(dark = false) {
                Surface(Modifier.fillMaxSize(), color = Surfaces.page) { PcApp(ui, Actions.None, Messages(), now = { 1766180400L }) }
            }
        }
        tab("Control")
        compose.onNodeWithText("Keyboard").performScrollTo()
        compose.onNodeWithText("Media").performScrollTo()
        ui = ui.copy(atHome = false)
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        compose.onNodeWithText("Media").assertIsDisplayed()
    }

    /** Each tab keeps its own scroll; Back on another tab goes Home first. */
    @Test fun tabsKeepTheirScrollAndBackGoesHome() {
        val ui = Ui(paired, Link.Online(Json.state(File("../../protocol/fixtures/state.json").readText()), Via.HOME, "192.168.31.166"), atHome = true)
        compose.setContent {
            FamilyTheme(dark = false) {
                Surface(Modifier.fillMaxSize(), color = Surfaces.page) { PcApp(ui, Actions.None, Messages(), now = { 1766180400L }) }
            }
        }
        tab("Control")
        compose.onNodeWithText("Keyboard").performScrollTo()
        tab("Home")
        compose.onNodeWithText("Power").assertIsDisplayed()
        tab("Control")
        compose.onNodeWithText("Keyboard").assertIsDisplayed()
        compose.onNodeWithText("Media").assertIsNotDisplayed()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithText("Power").assertIsDisplayed()
    }

    private fun tab(label: String) {
        compose.onNode(hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
    }
}
