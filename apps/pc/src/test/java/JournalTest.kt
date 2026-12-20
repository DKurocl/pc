package ua.olex.pc

import android.content.Intent
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class JournalTest {
    private fun fixture(name: String) = File("../../protocol/fixtures/$name.json").readText()

    @Test fun crashesIncludeTheRecordedFailureAndNotAnInventedCause() {
        val report = windowsReport(WindowsReport.JOURNAL, fixture("journal"))
        val stop = report.sections[0].lines.single()
        assertTrue(stop.label.contains("power state"))
        assertTrue(stop.detail.contains("0x0000009F"))
        val app = report.sections[1].lines.first()
        assertEquals("Notes.exe crashed", app.label)
        assertTrue(app.detail.contains("Editor.dll"))
        assertTrue(app.detail.contains("Invalid memory access"))
        assertTrue(report.sections[2].lines.last().label.contains("retry a disk"))
        val outage = JSONObject(fixture("journal")).getJSONArray("stops").getJSONObject(0).put("code", 0)
        assertEquals("The PC restarted without a clean shutdown", journalLine(outage).label)
        val missing = windowsReport(WindowsReport.JOURNAL, """{"at":1,"stops":[],"system":null}""")
        assertEquals("No matching events", missing.sections[0].lines.single().label)
        assertEquals("Log unavailable", missing.sections[2].lines.single().label)
    }

    @Test fun translationIsAnExplicitReadOnlyTextRequest() {
        val text = ClipText.reply(fixture("clipboard"))
        val intent = translationRequest(text)
        assertEquals(Intent.ACTION_PROCESS_TEXT, intent.action)
        assertEquals("text/plain", intent.type)
        assertTrue(intent.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, false))
        assertEquals(text, intent.getStringExtra(Intent.EXTRA_PROCESS_TEXT))
        assertTrue(runCatching { translationRequest("") }.isFailure)
        assertTrue(runCatching { translationRequest("x".repeat(8193)) }.isFailure)
    }

    @Test fun reminderRequiresAgentAndAnActiveUpdateAndRespectsLater() {
        val states = JSONArray(fixture("update-restart"))
        fun pc(i: Int): PcState {
            val data = JSONObject(fixture("state")).put("monitor", states.getJSONObject(i))
            return Json.state(data.toString()).copy(version = REPORTS_AGENT)
        }
        val pending = pc(1)
        assertFalse(updateWarningDue(null, 0, 600))
        assertFalse(updateWarningDue(pc(0), 0, 600))
        assertFalse(updateWarningDue(pc(2), 0, 600))
        assertFalse(updateWarningDue(pending.copy(version = "1.16.0"), 0, 600))
        assertFalse(updateWarningDue(pending, 601, 600))
        assertTrue(updateWarningDue(pending, 601, 601))
        assertTrue(windowsReport(WindowsReport.UPDATES, fixture("updates")).restart)
    }
}
