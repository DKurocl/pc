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
class ProcessesTest {
    private fun fixture(key: String) = File("../../protocol/fixtures/$key.json").readText()

    @Test fun processesMatchWindowsSnapshot() {
        val data = Processes.parse(fixture("processes"))
        assertFalse(agentAtLeast("1.16.0", PROCESSES_AGENT))
        assertTrue(agentAtLeast("1.17.0", PROCESSES_AGENT))
        assertEquals("Racing.exe", data.shown("", 0).first().name)
        assertEquals(978L, data.shown("browser", 1).first().memory)
        assertEquals("Music.exe", data.shown("3644", 0).single().name)
        assertEquals(3, data.shown("", 2).size)
        assertTrue(data.shown("", 2).first().hung)
        assertEquals(2, data.others(data.items[2]).size)
    }

    @Test fun actionsUsePidAndStartTime() {
        val data = Processes.parse(fixture("processes"))
        val p = data.items.first()
        val actions = mapOf(
            "priority" to ProcessAction.Priority(p.id, "aboveNormal"),
            "close" to ProcessAction.Close(p.id, false),
            "hung" to ProcessAction.Close(p.id, true),
            "others" to ProcessAction.Others(p.id, data.others(p).map { it.id }),
        )
        for ((kind, action) in actions) {
            assertEquals(JSONObject(fixture("process-$kind")).toString(), action.json())
        }
    }
}
