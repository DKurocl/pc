package ua.olex.pc

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MirrorTest {
    private fun fixture(name: String) = File("../../protocol/fixtures/$name").readText().trim()

    @Test fun sharedRequestsAndWindowList() {
        assertEquals(fixture("mirror-frame.json"), MirrorWire.frame("", false))
        val windows = MirrorWire.windows(fixture("mirror-windows.json"))
        assertEquals(listOf(MirrorWindow("2024:10504", "Notes"), MirrorWindow("1028:2084", "Music")), windows)
        assertEquals(fixture("mirror-tap.json"), MirrorWire.tap(windows.first().id, 32768, 65535))
        assertEquals(fixture("mirror-ocr.json"), MirrorWire.ocr(windows.first().id))
        assertEquals("""{"action":"frame","window":"1028:2084","full":true}""", MirrorWire.frame(windows.last().id, true))
    }

    @Test fun tapsIgnoreBordersAndScaleOnlyThePicture() {
        assertEquals(32768 to 65535, MirrorWire.point(80f, 90f, 160, 90, 1920, 1080))
        assertEquals(0 to 0, MirrorWire.point(25f, 0f, 100, 100, 50, 100))
        assertNull(MirrorWire.point(24f, 10f, 100, 100, 50, 100))
        assertNull(MirrorWire.point(50f, 90f, 100, 100, 100, 50))
        assertNull(MirrorWire.point(1f, 0f, 0, 0, 100, 50))
        assertNull(MirrorWire.point(Float.NaN, 20f, 100, 100, 100, 50))
    }

    @Test fun onlyCurrentAgentsOnAnUnlockedPc() {
        val old = Json.state(fixture("state.json"))
        assertNotNull(MirrorWire.unavailable(null))
        assertNotNull(MirrorWire.unavailable(old))
        val pc = old.copy(version = MIRROR_AGENT)
        assertNull(MirrorWire.unavailable(pc))
        assertNotNull(MirrorWire.unavailable(pc.copy(signedIn = false)))
        assertNotNull(MirrorWire.unavailable(pc.copy(logon = pc.logon.copy(screen = LogonScreen.LOCKED))))
    }
}
