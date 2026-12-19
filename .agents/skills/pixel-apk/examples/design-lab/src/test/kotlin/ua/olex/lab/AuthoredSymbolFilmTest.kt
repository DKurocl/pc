package ua.olex.lab

import android.graphics.Bitmap
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.semantics.SemanticsActions
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ua.olex.family.*
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
open class AuthoredSymbolFilmTest {
    protected open val dark = true
    @get:Rule val compose = createComposeRule()

    private fun capture(node: SemanticsNodeInteraction) = node.captureToImage().asAndroidBitmap()

    private fun save(bitmap: Bitmap, folder: File, name: String) {
        folder.resolve(name).outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    private fun film(name: String, node: SemanticsNodeInteraction, frames: Int, tapAgain: Int = -1, action: () -> Unit) {
        val folder = File(if (dark) "build/reports/lab/authored-motion" else "build/reports/lab/light/authored-motion", name).apply { mkdirs() }
        val start = compose.mainClock.currentTime
        val initial = capture(node)
        save(initial, folder, "before.png")
        action()
        var changed = false
        repeat(frames) { i ->
            compose.mainClock.advanceTimeByFrame()
            val current = capture(node)
            changed = changed || !initial.sameAs(current)
            val age = compose.mainClock.currentTime - start
            save(current, folder, "$age.png")
            if (i == tapAgain && tapAgain >= 0) {
                assertFalse("Interrupt a moving pose", initial.sameAs(current))
                action()
            }
            if (name == "reference-repeat" && i == 15) {
                assertTrue("Second tap must reverse back to rest before a full stroke", initial.sameAs(current))
            }
        }
        assertTrue("The action never changed its symbol", changed)
        save(capture(compose.onRoot()), folder, "screen.png")
    }

    @Test fun referenceFollowsTheCommittedValueAndDoesNotReplayOnRestore() {
        compose.mainClock.autoAdvance = false
        val restore = StateRestorationTester(compose)
        restore.setContent { FamilyTheme(dark = dark) { ReferenceMarkDemo() } }
        val button = compose.onNodeWithText("Set zero")
        val symbol = compose.onNodeWithTag("reference-mark-symbol", useUnmergedTree = true)
        compose.mainClock.advanceTimeBy(500)
        val rest = capture(symbol)
        film("reference", symbol, 30) { button.performSemanticsAction(SemanticsActions.OnClick) }
        compose.onNodeWithText("Relative to 32°").assertExists()
        assertTrue("One-shot did not settle", rest.sameAs(capture(symbol)))
        compose.onNodeWithContentDescription("Instrument angle").performSemanticsAction(SemanticsActions.SetProgress) { it(46f) }
        film("reference-repeat", symbol, 55, tapAgain = 5) { button.performSemanticsAction(SemanticsActions.OnClick) }
        compose.onNodeWithText("Relative to 46°").assertExists()
        assertTrue(rest.sameAs(capture(symbol)))
        restore.emulateSavedInstanceStateRestore()
        repeat(8) { compose.mainClock.advanceTimeByFrame(); assertTrue(rest.sameAs(capture(symbol))) }
        compose.onNodeWithText("Relative to 46°").assertExists()
    }

    @Test fun torchReversesAndSnapsUnderReducedMotion() {
        compose.mainClock.autoAdvance = false
        val reduced = mutableStateOf(false)
        val restore = StateRestorationTester(compose)
        restore.setContent {
            FamilyTheme(dark = dark) {
                CompositionLocalProvider(LocalAnimationsDisabled provides reduced.value) { InstrumentControlsDemo() }
            }
        }
        compose.onNodeWithText("Light").performClick()
        compose.mainClock.advanceTimeBy(500)
        val switch = compose.onNodeWithContentDescription("Lamp")
        switch.assertIsOn()
        val on = capture(switch)
        switch.performSemanticsAction(SemanticsActions.OnClick) { click -> check(click()) }
        compose.waitForIdle()
        repeat(40) { compose.mainClock.advanceTimeByFrame(); compose.waitForIdle() }
        compose.onNodeWithText("Lamp off").assertExists()
        switch.assertIsOff()
        val off = capture(switch)
        assertFalse(on.sameAs(off))
        film("torch", switch, 32) { switch.performSemanticsAction(SemanticsActions.OnClick) }
        assertTrue(on.sameAs(capture(switch)))
        film("torch-reverse", switch, 34, tapAgain = 4) { switch.performSemanticsAction(SemanticsActions.OnClick) }
        switch.assertIsOn()
        assertTrue(on.sameAs(capture(switch)))
        compose.runOnIdle { reduced.value = true }
        switch.performSemanticsAction(SemanticsActions.OnClick)
        compose.mainClock.advanceTimeBy(48)
        switch.assertIsOff()
        assertTrue("Reduced motion left an intermediate torch pose", off.sameAs(capture(switch)))
        restore.emulateSavedInstanceStateRestore()
        switch.assertIsOff()
    }

    @Test fun reducedMotionStillCommitsTheReference() {
        compose.mainClock.autoAdvance = false
        compose.setContent { FamilyTheme(dark = dark) { CompositionLocalProvider(LocalAnimationsDisabled provides true) { ReferenceMarkDemo() } } }
        val mark = compose.onNodeWithTag("reference-mark-symbol", useUnmergedTree = true)
        compose.mainClock.advanceTimeBy(500)
        val rest = capture(mark)
        compose.onNodeWithText("Set zero").performSemanticsAction(SemanticsActions.OnClick)
        repeat(25) { compose.mainClock.advanceTimeByFrame(); assertTrue(rest.sameAs(capture(mark))) }
        compose.onNodeWithText("Relative to 32°").assertExists()
    }
}

class LightAuthoredSymbolFilmTest : AuthoredSymbolFilmTest() { override val dark = false }
