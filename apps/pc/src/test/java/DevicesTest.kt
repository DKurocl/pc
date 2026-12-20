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
class DevicesTest {
    private fun fixture(name: String) = File("../../protocol/fixtures/$name.json").readText()

    @Test fun supportedBluetoothAndPowerActions() {
        val inventory = parseDevices(fixture("devices"))
        val output = inventory.groups.getValue(DeviceCategory.AUDIO)!!.first()
        assertTrue(inventory.allows(output))
        assertEquals(JSONObject(fixture("devices-action")).toString(), JSONObject(output.confirmed()).toString())
        assertFalse(inventory.allows(output.copy(action = DeviceAction.DISCONNECT)))
        assertEquals(DeviceAction.SHUTDOWN, inventory.groups[DeviceCategory.POWER]!!.last().action)
        assertEquals(DeviceAction.PRINTER, inventory.groups[DeviceCategory.PRINTERS]!!.last().action)
        assertTrue(inventory.groups[DeviceCategory.BLUETOOTH]!!.none { it.action != null })
    }

    @Test fun absentSectionsAndUnknownOrMisplacedActions() {
        val fixture = JSONObject(fixture("devices"))
        fixture.remove("ups")
        fixture.put("printers", fixture.getJSONArray("audio"))
        val inventory = parseDevices(fixture.toString().replace("\"disconnect\"", "\"reset\""))
        assertNull(inventory.groups[DeviceCategory.POWER])
        assertNull(inventory.groups[DeviceCategory.AUDIO]!![1].action)
        assertTrue(inventory.groups[DeviceCategory.PRINTERS]!!.all { runCatching { it.confirmed() }.isFailure })
    }

    @Test fun gatedBySessionAndVersion() {
        val pc = Json.state(fixture("state")).copy(version = DEVICES_AGENT)
        assertNull(devicesIssue(pc))
        assertNotNull(devicesIssue(pc.copy(version = "1.16.0")))
        assertNotNull(devicesIssue(pc.copy(signedIn = false)))
        assertNotNull(devicesIssue(null))
    }
}
