package ua.olex.pc

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WindowsTest {
    private fun fixture(name: String) = File("../../protocol/fixtures/$name.json").readText().trim()

    @Test fun availableActionsReflectTheSelectedWindow() {
        val desktop = desktopWindows(fixture("windows"))
        val notes = desktop.windows.first()
        val music = desktop.windows.last()
        assertEquals("Notepad · In front · Display 1", desktop.summary(notes))
        assertEquals(listOf(WindowAction.MINIMIZE, WindowAction.MAXIMIZE), notes.controls())
        assertEquals(listOf(WindowAction.FOCUS, WindowAction.RESTORE), music.controls())
        assertTrue(notes.canSnap)
        assertFalse(music.canSnap)
        assertEquals(fixture("windows-snap"), WindowAction.TOP_RIGHT.body(notes.id))
        assertEquals(fixture("windows-move"), WindowAction.MOVE.body(notes.id, desktop.monitors.last().id))
        assertEquals(fixture("windows-close"), WindowAction.CLOSE.body(music.id))
        assertTrue(runCatching { WindowAction.MOVE.body(notes.id) }.isFailure)
        assertTrue(runCatching { WindowAction.LEFT.body(notes.id, "DISPLAY1") }.isFailure)
    }

    @Test fun onlyUnlockedCurrentAgents() {
        val old = Json.state(fixture("state"))
        assertNotNull(windowsRequirement(old))
        assertNotNull(windowsRequirement(null))
        val pc = old.copy(version = WINDOWS_AGENT)
        assertNull(windowsRequirement(pc))
        assertNotNull(windowsRequirement(pc.copy(signedIn = false)))
        assertNotNull(windowsRequirement(pc.copy(logon = pc.logon.copy(screen = LogonScreen.LOCKED))))
    }
}
