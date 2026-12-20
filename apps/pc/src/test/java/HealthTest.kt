package ua.olex.pc

import java.io.File
import org.json.JSONObject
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
class HealthTest {
    private fun fixture(name: String) = File("../../protocol/fixtures/$name.json").readText()
    private fun current(): PcState {
        val state = JSONObject(fixture("state"))
        state.getJSONObject("monitor").put("gpu", JSONObject(fixture("gpu-sensors")))
        return Json.state(state.toString()).copy(version = HEALTH_AGENT)
    }

    @Test fun legacyAndOptionalSensors() {
        val old = Json.state(fixture("state"))
        assertNotNull(healthIssue(null))
        assertNotNull(healthIssue(old))
        assertNull(old.monitor?.gpu?.fan)
        val pc = current()
        assertNull(healthIssue(pc))
        val gpu = checkNotNull(pc.monitor?.gpu)
        assertEquals(64, gpu.fan)
        assertEquals(162000L, gpu.milliwatts)
        assertEquals(false, gpu.throttled)
        assertEquals(10.8, estimatedGpuCost(100L, 4.5, 1), 0.00001)
        assertEquals(324.0, estimatedGpuCost(100L, 4.5, 30), 0.00001)
    }

    @Test fun hourAndDayPreserveGapsAndZero() {
        val report = healthReport(fixture("health"))
        val cpu = report.series(Reading.CPU, false)
        assertEquals(60, cpu.size)
        assertEquals(40L, cpu.first())
        assertNull(cpu[19])
        assertNull(cpu[26])
        assertNotNull(cpu[27])
        assertTrue(report.series(Reading.POWER, true).take(57).all { it == null })
        val mixed = report.copy(points = listOf(
            HealthMinute(report.at - 1440 * 60, mapOf(Reading.GPU to 40L)),
            HealthMinute(report.at - 60, mapOf(Reading.GPU to 50L)),
            HealthMinute(report.at, mapOf(Reading.GPU to 0L)),
        ))
        assertEquals(0L, mixed.series(Reading.GPU, false).last())
        assertEquals(listOf(25L), mixed.series(Reading.GPU, true).filterNotNull())
        assertTrue(mixed.series(Reading.MEMORY, true).all { it == null })
        assertEquals("Operating System: Planned restart", report.shutdown?.reason)
        assertEquals(7023, report.error?.id)
        assertTrue(report.drives.first().summary.contains("39 °C"))
        assertTrue(report.drives.last().summary.contains("SMART unavailable"))
    }

    @Test fun powerAlertsRequireAChangeReportedByWindows() {
        val changes = org.json.JSONArray(fixture("mains"))
        val alerts = HealthAlerts()
        val rows = List(changes.length()) { index ->
            val data = JSONObject(fixture("state"))
            val sample = changes.getJSONObject(index)
            if (sample.has("mains")) data.getJSONObject("monitor").put("mains", sample.getBoolean("mains"))
            val pc = Json.state(data.toString()).copy(version = HEALTH_AGENT)
            alerts.accept(Link.Online(pc, Via.HOME, "192.0.2.10"))
        }
        assertEquals(listOf("PC switched to battery power", "PC mains power restored"), rows.flatten())
    }

    @Test fun alertsAreEdgeTriggeredAndReset() {
        val pc = current()
        val m = checkNotNull(pc.monitor)
        val alerts = HealthAlerts()
        val normal = Link.Online(pc, Via.HOME, "192.0.2.10")
        val warning = normal.copy(state = pc.copy(monitor = m.copy(
            gpu = m.gpu?.copy(temp = 85, throttled = true), disks = listOf(Disk("E:", "Data", 96, 100)))))
        assertTrue(alerts.accept(normal).isEmpty())
        assertEquals(3, alerts.accept(warning).size)
        assertTrue(alerts.accept(warning).isEmpty())
        assertTrue(alerts.accept(normal).isEmpty())
        assertEquals(3, alerts.accept(warning).size)
        assertFalse(alerts.accept(Link.Asleep).isEmpty())
        assertTrue(alerts.accept(Link.Asleep).isEmpty())
        assertEquals(listOf("PC is reachable again"), alerts.accept(normal))
        alerts.reset()
        assertTrue(alerts.accept(Link.Asleep).isEmpty())
    }
}
