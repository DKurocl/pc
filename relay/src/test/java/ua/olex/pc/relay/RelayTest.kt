package ua.olex.pc.relay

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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class RelayTest {
    private class MapKeep : Keep {
        val map = HashMap<String, String>()
        override fun get(key: String) = map[key]
        override fun put(key: String, value: String?) { if (value == null) map.remove(key) else map[key] = value }
    }

    private val woken = mutableListOf<Pair<String, String?>>()
    private val keep = MapKeep()
    private val pairing = Pairing(keep)
    private val api = Api(pairing, { "Xiaomi Mi A3" }, "7") { mac, b -> woken += mac to b }

    private fun req(method: String, path: String, body: String = "", token: String? = null) =
        Http.Request(method, path, if (token != null) mapOf("authorization" to "Bearer $token") else emptyMap(), body)

    private fun pairNow(): String {
        val secret = pairing.open()
        val (status, body) = api.handle(req("POST", "/v1/pair", """{"secret":"$secret","name":"Pixel 10 Pro XL"}"""))
        assertEquals(200, status)
        return JSONObject(body!!).getString("token")
    }

    @Test fun codeMatchesTheFixturePcReads() {
        val fixture = File("../protocol/fixtures/relay-code.txt").readText().trim()
        val code = RelayCode.format("Xiaomi Mi A3", "100.101.102.103", PORT,
            "5c2e57db99715e0fc65befdcf8febd1a00222a104a24d635f27f97d949abc107", "00112233445566778899aabbccddeeff")
        assertEquals(fixture, code)
    }

    @Test fun pairingGivesATokenOnceAndKeepsOnlyItsHash() {
        val token = pairNow()
        assertTrue(token.matches(Regex("[0-9a-f]{64}")))
        assertFalse(keep.map.values.contains(token))
        assertEquals("Pixel 10 Pro XL", pairing.phone())
        assertFalse(pairing.isOpen())
        val (again, _) = api.handle(req("POST", "/v1/pair", """{"secret":"x","name":"y"}"""))
        assertEquals(403, again)
    }

    @Test fun fiveWrongSecretsClosePairing() {
        val secret = pairing.open()
        repeat(5) { assertNull(pairing.pair("0".repeat(32), "z")) }
        assertFalse(pairing.isOpen())
        assertNull(pairing.pair(secret, "z"))
    }

    @Test fun wakeNeedsThePairedPhone() {
        val body = """{"mac":"60cf8476588f","broadcast":"192.168.31.255"}"""
        assertEquals(401, api.handle(req("POST", "/v1/wake", body)).first)
        assertEquals(401, api.handle(req("POST", "/v1/wake", body, "f".repeat(64))).first)
        val token = pairNow()
        assertEquals(204, api.handle(req("POST", "/v1/wake", body, token)).first)
        assertEquals(listOf("60cf8476588f" to "192.168.31.255"), woken)
        assertEquals(400, api.handle(req("POST", "/v1/wake", """{"mac":"zz"}""", token)).first)
        assertEquals(400, api.handle(req("POST", "/v1/wake", "not json", token)).first)
        pairing.forget()
        assertEquals(401, api.handle(req("POST", "/v1/wake", body, token)).first)
    }

    @Test fun infoAndUnknownPaths() {
        val token = pairNow()
        val (status, body) = api.handle(req("GET", "/v1/relay", token = token))
        assertEquals(200, status)
        assertEquals("Xiaomi Mi A3", JSONObject(body!!).getString("name"))
        assertEquals(404, api.handle(req("GET", "/v1/state", token = token)).first)
    }

    @Test fun httpReadsWhatHttpsUrlConnectionSends() {
        val body = """{"mac":"60cf8476588f"}"""
        val raw = "POST /v1/wake HTTP/1.1\r\nAuthorization: Bearer abc\r\nContent-Type: application/json\r\n" +
            "Content-Length: ${body.length}\r\nHost: 100.101.102.103:47601\r\n\r\n$body"
        val r = Http.read(ByteArrayInputStream(raw.toByteArray()))
        assertNotNull(r)
        assertEquals("POST", r!!.method)
        assertEquals("/v1/wake", r.path)
        assertEquals("Bearer abc", r.headers["authorization"])
        assertEquals(body, r.body)
        assertNull(Http.read(ByteArrayInputStream("GET / HTTP/1.1\r\nContent-Length: 99999\r\n\r\n".toByteArray())))
        assertNull(Http.read(ByteArrayInputStream("nonsense\r\n\r\n".toByteArray())))
        assertNull(Http.read(ByteArrayInputStream("GET / HTTP/1.1\r\n".toByteArray())))
    }

    @Test fun httpWritesAClosedAnswer() {
        val out = ByteArrayOutputStream()
        Http.write(out, 204, null)
        assertEquals("HTTP/1.1 204 No Content\r\nContent-Length: 0\r\nConnection: close\r\n\r\n", out.toString())
    }

    @Test fun magicPacket() {
        val p = Magic.packet("60cf8476588f")
        assertEquals(102, p.size)
        assertTrue(p.take(6).all { it == 0xFF.toByte() })
        assertEquals(0x60.toByte(), p[6]); assertEquals(0x8f.toByte(), p[101])
        assertFalse(Magic.isMac("60:cf:84:76:58:8f"))
    }

    @Test fun tailscaleRange() {
        assertTrue(Networks.isTailscale("100.101.102.103"))
        assertTrue(Networks.isTailscale("100.64.0.1"))
        assertFalse(Networks.isTailscale("100.128.0.1"))
        assertFalse(Networks.isTailscale("192.168.31.213"))
    }
}
