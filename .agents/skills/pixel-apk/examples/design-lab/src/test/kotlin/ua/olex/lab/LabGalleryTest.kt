package ua.olex.lab

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ua.olex.family.FamilyTheme
import ua.olex.family.Surfaces
import java.io.File

/** Renders the lab's pages so the layout can be reviewed without a phone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LabGalleryTest {
    @get:Rule val compose = createComposeRule()
    private val out = File("build/reports/lab").apply { mkdirs() }

    private fun shot(name: String, dark: Boolean = false, content: @Composable () -> Unit) {
        compose.setContent { FamilyTheme(dark = dark) { androidx.compose.material3.Surface(color = Surfaces.page, modifier = Modifier.fillMaxSize()) { Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) { content() } } } }
        compose.waitForIdle()
        val b = compose.onRoot().captureToImage().asAndroidBitmap()
        out.resolve("$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun loading(theme: String, dark: Boolean, scale: Float) {
        compose.mainClock.autoAdvance = false
        val scenario = mutableStateOf(LoadDemo.FIRST)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale)) {
                FamilyTheme(dark = dark) {
                    androidx.compose.material3.Surface(Modifier.fillMaxSize(), color = Surfaces.page) {
                        Column(Modifier.padding(16.dp)) {
                            Text(scenario.value.title, style = MaterialTheme.typography.headlineSmall)
                            key(scenario.value) { LoadingExample(scenario.value) }
                        }
                    }
                }
            }
        }
        fun save(stage: String) {
            val name = "loading-" + theme + "-" + scenario.value.name.lowercase() + "-" + stage
            val expected = when (stage) {
                "known" -> "Connected"
                "unavailable" -> "Unavailable"
                "running" -> if (scenario.value == LoadDemo.REFRESH) "Saved copy" else scenario.value.title
                "result" -> when (scenario.value) {
                    LoadDemo.FIRST, LoadDemo.REFRESH -> "Updated just now"
                    LoadDemo.EMPTY -> "No matches"
                    LoadDemo.FAILED -> "Retry"
                    else -> "Save"
                }
                else -> scenario.value.title
            }
            compose.onNodeWithText(expected).assertIsDisplayed()
            val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
            out.resolve("$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        }
        fun step(frames: Int) {
            repeat(frames) {
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
            }
        }
        for (demo in LoadDemo.entries) {
            compose.runOnUiThread { scenario.value = demo }
            step(20)
            save(if (demo == LoadDemo.LATE) "pending" else "running")
            step(40)
            save(if (demo == LoadDemo.LATE) "known" else "result")
            if (demo == LoadDemo.LATE) {
                step(50)
                save("unavailable")
            }
        }
    }

    @Test fun loadingLight() = loading("light", false, 1f)
    @Test fun loadingDark() = loading("dark", true, 1f)
    @Test fun loadingLarge() = loading("large", false, 2f)

    private fun verdict() = Verdict(RuntimeEnvironment.getApplication())

    @Test fun round2a() { shot("h-round2a") { TopicList(round2Topics().take(4), verdict()) } }
    @Test fun round2b() { shot("h-round2b") { TopicList(round2Topics().drop(4), verdict()) } }
    @Test fun morphGallery() { shot("i-morph") { MorphGallery(verdict()) } }
    @Test fun settingsTopicsShot() { shot("a-settings") { TopicList(settingsTopics().take(4), verdict()) } }
    @Test fun settingsTopicsDark() { shot("a-settings-dark", dark = true) { TopicList(settingsTopics().take(4), verdict()) } }
    @Test fun controls() { shot("b-controls") { TopicList(controlTopics().take(4), verdict()) } }
    @Test fun buttons() { shot("c-buttons") { TopicList(controlTopics().drop(4), verdict()) } }
    @Test fun content() { shot("d-content") { TopicList(contentTopics().take(4), verdict()) } }
    @Test fun motion() { shot("e-motion") { GlyphGallery(); HapticsLab(); TopicList(motionTopics().take(2), verdict()) } }
    @Test fun type() { shot("f-type") { TopicList(typeTopics().take(3), verdict()) } }
    @Test fun screens() { shot("g-screens") { ScreensPage(verdict()) } }
}
