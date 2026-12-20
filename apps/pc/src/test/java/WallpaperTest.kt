package ua.olex.pc

import android.graphics.ImageDecoder
import java.io.File
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WallpaperTest {
    @Test fun resizesBeforeDecode() {
        assertEquals(2560 to 1440, wallpaperSize(2560, 1440))
        assertEquals(3000 to 3000, wallpaperSize(6000, 6000))
        for ((w, h) in listOf(8192 to 4096, 9000 to 12000, 1 to 8000)) {
            val (x, y) = wallpaperSize(w, h)
            assertTrue(x in 1..4096 && y in 1..4096 && x * y <= 9_000_000)
        }
    }

    @Test fun preparesRealJpegForTheHelper() {
        val data = Base64.getDecoder().decode(File("../../protocol/fixtures/wallpaper.b64").readText().trim())
        val photo = prepareWallpaper(ImageDecoder.createSource(data))
        assertEquals(16, photo.width)
        assertEquals(9, photo.height)
        assertTrue(photo.bytes.size in 1..WALLPAPER_MAX)
        assertEquals(0xff, photo.bytes[0].toInt() and 255)
        assertEquals(0xd8, photo.bytes[1].toInt() and 255)
        assertEquals(0xd9, photo.bytes.last().toInt() and 255)
    }

    @Test fun requiresSignedInAgent() {
        val state = Json.state(File("../../protocol/fixtures/state.json").readText()).copy(version = WALLPAPER_AGENT)
        assertNull(wallpaperIssue(state))
        assertNotNull(wallpaperIssue(state.copy(signedIn = false)))
        assertNotNull(wallpaperIssue(state.copy(version = "1.15.0")))
        assertNotNull(wallpaperIssue(null))
    }
}
