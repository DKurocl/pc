package ua.olex.pc

import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MonitorTest {
    private fun fixture(name: String) = File("../../protocol/fixtures/$name.json").readText()

    @Test fun levelsAndPorts() {
        val monitors = monitorsFrom(fixture("monitor-ddc"))
        val first = monitors.first()
        assertEquals(MonitorLevel(30, 50), first.contrast)
        assertEquals(listOf("HDMI 1", "DisplayPort 1"), first.inputs.map(::monitorPort))
        assertEquals(15, first.input)
        assertNull(first.asleep)
        assertEquals(false, monitors[1].asleep)
        assertNull(monitors[1].input)
        assertEquals(JSONObject(fixture("monitor-ddc-set")).toString(), JSONObject(monitorChange(first.id, "input", 17)).toString())
    }

    @Test fun requiresTheNewHelper() {
        val state = Json.state(fixture("state")).copy(version = MONITOR_AGENT)
        assertNull(monitorRequirement(state))
        assertNotNull(monitorRequirement(null))
        assertNotNull(monitorRequirement(state.copy(version = "1.15.0")))
        assertNotNull(monitorRequirement(state.copy(signedIn = false)))
    }

    @Test fun hidesUnusableRangesAndUnknownInputs() {
        val list = JSONObject(fixture("monitor-ddc"))
        val m = list.getJSONArray("monitors").getJSONObject(0)
        m.getJSONObject("brightness").put("max", 0)
        m.put("input", 255)
        val first = monitorsFrom(list.toString()).first()
        assertNull(first.brightness)
        assertTrue(first.inputs.isEmpty())
        assertNull(first.input)
        assertEquals("Input 0x1B", monitorPort(27))
    }
}
