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
class StartupTest {
    private fun fixture(name: String) = File("../../protocol/fixtures/$name.json").readText()

    @Test fun confirmedCommandsMatchFixtures() {
        for ((list, action) in listOf("startup" to "startup-action", "services" to "service-action", "tasks" to "task-action")) {
            val items = windowsItems(fixture(list))
            val expected = JSONObject(fixture(action))
            val item = items.single { it.id == expected.getString("id") }
            assertEquals(expected.toString(), JSONObject(item.confirmed()).toString())
        }
    }

    @Test fun searchableReadOnlyService() {
        val list = windowsItems(fixture("services"))
        val printer = list.single { it.matches("SPOOL running") }
        assertNull(printer.verb)
        assertTrue(runCatching { printer.confirmed() }.isFailure)
        assertEquals("Photo sync", list.single { it.matches("stopped") }.name)
        assertNull(list.single { it.detail == "PCAgent" }.action)
    }

    @Test fun versionAndSession() {
        val pc = Json.state(fixture("state")).copy(version = STARTUP_AGENT)
        assertNull(windowsIssue(pc))
        assertNotNull(windowsIssue(pc.copy(version = "1.16.0")))
        assertNotNull(windowsIssue(pc.copy(signedIn = false)))
        assertNotNull(windowsIssue(null))
    }
}
