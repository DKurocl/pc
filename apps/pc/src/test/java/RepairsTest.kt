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
class RepairsTest {
    private fun fixture(name: String) = File("../../protocol/fixtures/$name.json").readText()

    @Test fun confirmationOnlyForAvailableTargets() {
        val report = parseRepairReport(fixture("repairs"))
        val dns = RepairChoice(RepairKind.DNS)
        val update = report.updates.first()
        assertTrue(report.allows(dns))
        assertTrue(report.allows(update))
        assertEquals(JSONObject(fixture("repairs-dns")).toString(), JSONObject(dns.confirmed()).toString())
        assertEquals(JSONObject(fixture("repairs-install")).toString(), JSONObject(update.confirmed()).toString())
        assertFalse(report.allows(update.copy(id = "1234567890abcdef")))
        assertFalse(report.copy(active = "Checking").allows(dns))
        assertTrue(runCatching { dns.copy(id = "service").confirmed() }.isFailure)
        assertTrue(runCatching { update.copy(id = "path").confirmed() }.isFailure)
    }

    @Test fun onlyCycleActiveAdaptersAndHandleMissingDevices() {
        val report = parseRepairReport(fixture("repairs"))
        assertEquals(listOf(RepairKind.CYCLE, RepairKind.ENABLE), report.adapters!!.map { it.kind })
        assertFalse(report.copy(drive = null).allows(RepairChoice(RepairKind.SCAN)))
        assertFalse(report.copy(adapters = null).allows(report.adapters.first()))
        val running = parseRepairReport(JSONObject(fixture("repairs")).put("active", "restore").toString())
        assertEquals("Create restore point", running.active)
        assertTrue(report.succeeded)
    }

    @Test fun agentAndSessionAreRequired() {
        val pc = Json.state(fixture("state")).copy(version = REPAIRS_AGENT)
        assertNull(repairIssue(pc))
        assertNotNull(repairIssue(pc.copy(version = "1.16.0")))
        assertNotNull(repairIssue(pc.copy(signedIn = false)))
        assertNotNull(repairIssue(null))
    }
}
