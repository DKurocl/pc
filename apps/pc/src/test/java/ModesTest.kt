package ua.olex.pc

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ModesTest {
    private fun fixture(suffix: String = "") = File("../../protocol/fixtures/display-modes$suffix.json").readText()

    @Test fun liveModesAndVersionGate() {
        val m = DisplayModes.parse(fixture())
        assertEquals(Resolution(2560, 1440), m.resolution)
        assertEquals(listOf(100, 125, 150, 175), m.scales)
        assertEquals("extend", m.projection)
        assertTrue(m.summary.contains("165 Hz"))
        assertTrue(m.summary.contains("Extend"))
        assertNull(m.trial)
        assertFalse(agentAtLeast("1.15.9", MODES_AGENT))
        assertTrue(agentAtLeast("1.16.0", MODES_AGENT))
        assertEquals(JSONObject(fixture("-change")).toString(), ModeChange.Size(m.resolutions[1]).json())
        assertEquals("""{"action":"rotation","degrees":270}""", ModeChange.Rotate(270).json())
        assertEquals("""{"action":"scale","percent":125}""", ModeChange.Scale(125).json())
        assertEquals("""{"action":"projection","mode":"clone"}""", ModeChange.Project("clone").json())
    }

    @Test fun previewConfirmsOnlyItsOwnId() {
        val raw = JSONObject(fixture()).put("trial", JSONObject().put("id", "a43b78186a006080").put("remainingMs", 15123L))
            .put("multiple", false).put("projection", JSONObject.NULL).put("scale", JSONObject.NULL)
        val m = DisplayModes.parse(raw.toString())
        val trial = checkNotNull(m.trial)
        assertNull(m.projection)
        assertNull(m.scale)
        assertFalse(m.summary.contains("null"))
        assertEquals(15123L, trial.remainingMs)
        assertEquals(JSONObject(fixture("-confirm")).toString(), ModeChange.Confirm(trial.id, true).json())
        assertFalse(JSONObject(ModeChange.Confirm(trial.id, false).json()).getBoolean("keep"))
    }
}
