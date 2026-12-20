package ua.olex.pc

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WindowsReportsTest {
    private fun fixture(name: String) = File("../../protocol/fixtures/$name.json").readText()

    @Test fun appUsageRequiresUnlockedSessionAndBothReportsNeedANewAgent() {
        val old = Json.state(fixture("state"))
        val pc = old.copy(version = REPORTS_AGENT)
        for (report in WindowsReport.entries) {
            assertNotNull(report.issue(null))
            assertNotNull(report.issue(old))
            assertNull(report.issue(pc))
        }
        val locked = pc.copy(logon = pc.logon.copy(screen = LogonScreen.LOCKED))
        assertNotNull(WindowsReport.PRIVACY.issue(locked))
        assertNotNull(WindowsReport.PRIVACY.issue(pc.copy(signedIn = false)))
        assertNull(WindowsReport.UPDATES.issue(locked))
    }

    @Test fun appActivityKeepsUnknownAndEmptySeparate() {
        val report = windowsReport(WindowsReport.PRIVACY, fixture("privacy"))
        assertEquals("Example.Camera", report.sections.first().lines.single().label)
        assertEquals(listOf("Meeting.exe", "VoiceNotes.exe"), report.sections.last().lines.map { it.label })
        val other = windowsReport(WindowsReport.PRIVACY, """{"at":1,"mic":[],"camera":null}""")
        assertEquals("Unavailable", other.sections.first().lines.single().label)
        assertEquals("No active apps reported", other.sections.last().lines.single().label)
    }

    @Test fun updatesDistinguishCatalogHistoryAndRestartStatus() {
        val report = windowsReport(WindowsReport.UPDATES, fixture("updates"))
        assertEquals("Restart required", report.heading)
        assertEquals("Driver · Download needed", report.sections.first().lines.last().detail)
        val history = report.sections.last().lines
        assertTrue(history[0].detail.startsWith("Installation succeeded"))
        assertTrue(history[1].detail.startsWith("Installation failed"))
        assertTrue(history[2].detail.startsWith("Removal succeeded"))
        val missing = windowsReport(WindowsReport.UPDATES, """{"at":1,"catalog":null,"history":[],"reboot":null}""")
        assertEquals("Restart status unavailable", missing.heading)
        assertEquals("Catalog unavailable", missing.sections.first().lines.single().label)
        val bad = JSONObject(fixture("updates"))
        bad.getJSONObject("catalog").put("count", 3)
        assertTrue(runCatching { windowsReport(WindowsReport.UPDATES, bad.toString()) }.isFailure)
    }
}
