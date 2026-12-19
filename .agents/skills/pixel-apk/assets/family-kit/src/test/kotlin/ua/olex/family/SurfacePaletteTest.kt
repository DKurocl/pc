package ua.olex.family

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SurfacePaletteTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Composable
    private fun samples(screen: String) {
        for ((role, color) in listOf("page" to Surfaces.page, "card" to Surfaces.card, "control" to Surfaces.control)) {
            Box(Modifier.size(20.dp).testTag("$screen-$role").background(color))
        }
    }

    private fun checkPixel(tag: String, expected: Color, tolerance: Int = 0) {
        val bitmap = compose.onNodeWithTag(tag).captureToImage()
        val actual = bitmap.toPixelMap()[bitmap.width / 2, bitmap.height / 2].toArgb()
        val target = expected.toArgb()
        for (shift in listOf(16, 8, 0)) {
            val error = abs(((actual shr shift) and 255) - ((target shr shift) and 255))
            assertTrue("$tag expected ${target.toUInt().toString(16)}, got ${actual.toUInt().toString(16)}", error <= tolerance)
        }
    }

    @Test fun lightRolesRenderInBothScreenFamilies() {
        // Numeric fixture measured on the owner palette, shots 03 through 06.
        val palette = androidx.compose.material3.lightColorScheme(
            surfaceContainer = Color(0xFFEDEDF6), surfaceBright = Color(0xFFFAF8FE),
            surfaceContainerHighest = Color(0xFFE1E2ED), primary = Color(0xFF4D5E8B),
            onPrimary = Color(0xFFF9F8FF), onSurface = Color(0xFF30323B),
            onSurfaceVariant = Color(0xFF5D5F68), outline = Color(0xFF797A84),
            surfaceContainerHigh = Color(0xFFE7E7F1), surfaceContainerLow = Color(0xFFF1F0F8),
            surfaceContainerLowest = Color.White)
        compose.setContent {
            FamilyTheme(dark = false) {
                MaterialTheme(colorScheme = palette) {
                    Row { samples("settings"); InstrumentSurfaces { samples("instrument") } }
                }
            }
        }
        for (screen in listOf("settings", "instrument")) {
            checkPixel("$screen-page", palette.surfaceContainer)
            checkPixel("$screen-card", palette.surfaceBright)
            checkPixel("$screen-control", palette.surfaceContainerHighest)
        }
    }

    @Test fun screenRolesFollowPaletteChanges() {
        val pixel = darkColorScheme(surface = Color(0xFF0D0E12), surfaceContainer = Color(0xFF181920),
            surfaceContainerLow = Color(0xFF121318), surfaceBright = Color(0xFF2A2C34),
            surfaceContainerHighest = Color(0xFF23252E))
        val palette = mutableStateOf(pixel)
        compose.setContent {
            FamilyTheme(dark = true) {
                MaterialTheme(colorScheme = palette.value) {
                    Row {
                        samples("settings")
                        InstrumentSurfaces { samples("instrument") }
                    }
                }
            }
        }
        checkPixel("settings-page", pixel.surfaceContainer)
        checkPixel("settings-card", pixel.surfaceBright)
        checkPixel("settings-control", pixel.surfaceContainerHighest)
        checkPixel("instrument-page", pixel.surface)
        checkPixel("instrument-card", Color(0xFF15171D), tolerance = 2)
        checkPixel("instrument-control", pixel.surfaceContainerHighest)

        // A second palette exercises role selection independently of the measured RGB values.
        val other = pixel.copy(surface = Color(0xFF101B15), surfaceContainer = Color(0xFF263E30),
            surfaceContainerLow = Color(0xFF263E30), surfaceBright = Color(0xFF546B60),
            surfaceContainerHighest = Color(0xFF42584C))
        compose.runOnIdle { palette.value = other }
        checkPixel("settings-page", other.surfaceContainer)
        checkPixel("settings-card", other.surfaceBright)
        checkPixel("settings-control", other.surfaceContainerHighest)
        checkPixel("instrument-page", other.surface)
        checkPixel("instrument-card", other.surfaceContainer)
        checkPixel("instrument-control", other.surfaceContainerHighest)
    }
}
