package ua.olex.pc

import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35])
class NetworkTestsTest {
    @Test fun checksStayReadOnlyAndContinueAfterAnError() {
        val checks = testCapabilities { require(it.startsWith("/v1/") && it != "/v1/keyboard"); "{}".toByteArray() }
        assertEquals(listOf("Keyboard"), checks.filter { it.second != null }.map { it.first })
        assertNull(checks.last().second)
    }
    @Test fun recapStartsAtPreviousSuccessfulCheck() {
        val v = JSONObject().put("at", 1000)
        val items = listOf(500L, 501L, 1001L).map { PowerEvent(it, EventKind.WAKE, By.PHONE, null) }
        assertEquals(1, recentEvents(500, v, items).rows.size)
        assertTrue(recentEvents(1000, v, items).rows.isEmpty())
        assertEquals(2, recentEvents(0, v, items).rows.size)
    }

    @Test fun reports() {
        val rows = networkRows(JSONObject(File("../../protocol/fixtures/network.json").readText()))
        assertEquals("192.168.1.1", rows.first().first)
        assertTrue(rows.last().second.startsWith("Cached"))
        fun sample(text: String) = networkRows(JSONObject(text)).last()
        assertEquals("8.0 Mbps", sample("""{"bytes":1000000,"ms":1000}""").first)
        assertEquals("No reply · 100% loss", sample("""{"ip":"a","sent":5,"times":[]}""").second)
        assertEquals("4.5 ms average · 60% loss", sample("""{"ip":"a","sent":5,"times":[4,5]}""").second)
        assertTrue(sample("""{"sampled":1,"eligible":1,"apps":[{"name":"App","down":1024,"up":123}]}""").second.startsWith("1.0 KiB/s"))
    }
}
