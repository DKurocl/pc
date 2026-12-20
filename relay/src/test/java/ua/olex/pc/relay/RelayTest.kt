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
import java.net.InetAddress
import tls.TestIdentity
import tls.TestIdentity.keys
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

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
    private val asked = mutableListOf<Pair<String, Int>>()
    private val api = Api(pairing, { "Xiaomi Mi A3" }, "7", { mac, b -> woken += mac to b }) { h, p -> asked += h to p; h == "192.168.31.166" }

    private fun req(method: String, path: String, body: String = "", token: String? = null) =
        Http.Request(method, path, if (token != null) mapOf("authorization" to "Bearer $token") else emptyMap(), body)

    /** The phone's client certificate (SHA-256) as the TLS session showed it. */
    private val phone = "b4e1fd33871e21817533236e66b653c1d0b6037b33baeb61dfdcecde98d1afa9"

    /** A request from the home network that showed [phone]'s certificate. */
    private fun home(r: Http.Request, client: String? = phone) = api.handle(r, true, client)

    private fun pairNow(): String {
        val secret = pairing.open()
        val (status, body) = home(req("POST", "/v1/pair", """{"secret":"$secret","name":"Pixel 10 Pro XL"}"""))
        assertEquals(200, status)
        return JSONObject(body!!).getString("token")
    }

    @Test fun codeMatchesTheFixturePcReads() {
        val fixture = File("../protocol/fixtures/relay-code.txt").readText().trim()
        val code = RelayCode.format("Xiaomi Mi A3", "192.168.31.69", PORT, "203.0.113.7:51234", "100.101.102.103",
            "5c2e57db99715e0fc65befdcf8febd1a00222a104a24d635f27f97d949abc107", "00112233445566778899aabbccddeeff")
        assertEquals(fixture, code)
        // Without a public endpoint or Tailscale the fields are left out.
        assertEquals("pcrelay:2?n=R&l=192.168.31.69&p=47601&f=ab&s=cd", RelayCode.format("R", "192.168.31.69", PORT, null, null, "ab", "cd"))
    }

    @Test fun publicEndpoints() {
        assertEquals("203.0.113.7" to 51234, Endpoint.parse(" 203.0.113.7:51234 "))
        assertEquals("home.example.net:443", Endpoint.format("Home.Example.net:443"))
        assertNull(Endpoint.parse("203.0.113.7"))
        assertNull(Endpoint.parse("203.0.113.7:0"))
        assertNull(Endpoint.parse("203.0.113.7:70000"))
        assertNull(Endpoint.parse("http://x:1"))
        assertNull(Endpoint.parse("1.2.3:80"))
    }

    @Test fun pairingGivesATokenOnceAndKeepsOnlyItsHash() {
        val token = pairNow()
        assertTrue(token.matches(Regex("[0-9a-f]{64}")))
        assertFalse(keep.map.values.contains(token))
        assertEquals("Pixel 10 Pro XL", pairing.phone())
        assertEquals(phone, pairing.client())
        assertFalse(pairing.isOpen())
        val (again, _) = home(req("POST", "/v1/pair", """{"secret":"x","name":"y"}"""))
        assertEquals(403, again)
    }

    @Test fun pairingNeedsTheHomeNetworkAndACertificate() {
        val secret = pairing.open()
        val body = """{"secret":"$secret","name":"Pixel"}"""
        assertEquals(403, api.handle(req("POST", "/v1/pair", body), false, phone).first)
        assertEquals(403, home(req("POST", "/v1/pair", body), null).first)
        assertTrue(pairing.isOpen())
    }

    @Test fun fiveWrongSecretsClosePairing() {
        val secret = pairing.open()
        repeat(5) { assertNull(pairing.pair("0".repeat(32), "z", phone)) }
        assertFalse(pairing.isOpen())
        assertNull(pairing.pair(secret, "z", phone))
    }

    @Test fun controlOnlyToThePairedPcConfiguredAtHome() {
        val fixture = File("../protocol/fixtures/relay-target.json").readText().trim()
        val target = Target.parse(fixture)!!
        assertEquals(fixture, target.encode())
        for (bad in listOf("8.8.8.8", "127.0.0.1", "192.168.31.255", "10.0.0.888", "192.168.1.22.local"))
            assertNull(Target.parse(fixture.replace(target.host, bad)))
        assertNull(Target.parse(fixture.replace("47600", "443")))
        val token = pairNow()
        val setup = req("PUT", "/v1/control/target", fixture, token)
        val auth = req("GET", "/v1/control", token = token)
        val start = auth.copy(headers = auth.headers + mapOf("upgrade" to "pc-control", "pc-fingerprint" to target.fingerprint))
        assertEquals(403, api.handle(setup, false, phone).first)
        assertEquals(401, home(setup, null).first)
        assertEquals(409, api.handle(start, false, phone).first)
        assertEquals(204, home(setup).first)
        assertEquals(400, api.handle(auth, false, phone).first)
        assertEquals(401, api.handle(start, false, "f".repeat(64)).first)
        assertEquals(401, api.handle(start.copy(headers = start.headers - "authorization"), false, phone).first)
        assertEquals(409, api.handle(start.copy(headers = start.headers - "pc-fingerprint"), false, phone).first)
        assertEquals(101, api.handle(start, false, phone).first)
        java.net.ServerSocket(0, 2, InetAddress.getLoopbackAddress()).use { listener ->
            fun socket() = java.net.Socket(listener.inetAddress, listener.localPort).apply { soTimeout = 3000 }
            socket().use { mobile ->
                val incoming = listener.accept()
                val worker = kotlin.concurrent.thread {
                    runCatching { api.control(start, phone, incoming) { check(it == target); socket() } }
                }
                listener.soTimeout = 3000
                listener.accept().use { pc ->
                    pc.soTimeout = 3000
                    val head = mobile.getInputStream().bufferedReader()
                    assertTrue(head.readLine().startsWith("HTTP/1.1 101"))
                    while (head.readLine().isNotEmpty()) Unit
                    mobile.getOutputStream().write(77)
                    assertEquals(77, pc.getInputStream().read())
                    pc.getOutputStream().write(255)
                    assertEquals(255, mobile.getInputStream().read())
                    pairing.forget()
                    assertEquals(-1, pc.getInputStream().read())
                    worker.join(3000)
                    assertFalse(worker.isAlive)
                }
            }
        }
        assertNull(pairing.target())
        assertEquals(401, api.handle(start, false, phone).first)
    }

    @Test fun wakeNeedsThePairedPhone() {
        val body = """{"mac":"60cf8476588f","broadcast":"192.168.31.255"}"""
        assertEquals(401, home(req("POST", "/v1/wake", body)).first)
        assertEquals(401, home(req("POST", "/v1/wake", body, "f".repeat(64))).first)
        val token = pairNow()
        // From outside, through the router's port forward: Wake is the one thing that answers.
        assertEquals(204, api.handle(req("POST", "/v1/wake", body, token), false, phone).first)
        assertEquals(listOf("60cf8476588f" to "192.168.31.255"), woken)
        // The token alone is not enough: the certificate must be the paired phone's too.
        assertEquals(401, api.handle(req("POST", "/v1/wake", body, token), false, "0".repeat(64)).first)
        assertEquals(400, home(req("POST", "/v1/wake", """{"mac":"zz"}""", token)).first)
        assertEquals(400, home(req("POST", "/v1/wake", "not json", token)).first)
        pairing.forget()
        assertEquals(401, home(req("POST", "/v1/wake", body, token)).first)
    }

    @Test fun upTellsWhetherThePcAnswersAtHome() {
        val fixture = JSONObject(File("../protocol/fixtures/relay-up.json").readText())
        val token = pairNow()
        // From outside, as PC away from home asks after a Wake.
        val (status, body) = api.handle(req("POST", "/v1/up", fixture.getJSONObject("request").toString(), token), false, phone)
        assertEquals(200, status)
        assertEquals(fixture.getJSONObject("answer").toString(), body)
        assertEquals(listOf("192.168.31.166" to 47600), asked)
        assertEquals("""{"up":false}""", home(req("POST", "/v1/up", """{"host":"192.168.31.7","port":47600}""", token)).second)
        // Never anywhere but the home network, and never for anyone but the paired phone.
        assertEquals(400, home(req("POST", "/v1/up", """{"host":"8.8.8.8","port":53}""", token)).first)
        assertEquals(400, home(req("POST", "/v1/up", """{"host":"192.168.31.166","port":0}""", token)).first)
        assertEquals(401, home(req("POST", "/v1/up", """{"host":"192.168.31.166","port":47600}""")).first)
        assertEquals(401, api.handle(req("POST", "/v1/up", """{"host":"192.168.31.166","port":47600}""", token), false, "0".repeat(64)).first)
        assertEquals(2, asked.size)
    }

    @Test fun answersIsARealConnect() {
        java.net.ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { s ->
            assertTrue(Api.answers("127.0.0.1", s.localPort))
        }
        val closed = java.net.ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        assertFalse(Api.answers("127.0.0.1", closed))
    }

    @Test fun infoAndUnknownPaths() {
        val token = pairNow()
        val (status, body) = home(req("GET", "/v1/relay", token = token))
        assertEquals(200, status)
        assertEquals("Xiaomi Mi A3", JSONObject(body!!).getString("name"))
        assertEquals(404, home(req("GET", "/v1/state", token = token)).first)
        // Only Wake is reachable from outside.
        assertEquals(403, api.handle(req("GET", "/v1/relay", token = token), false, phone).first)
        assertEquals(403, api.handle(req("GET", "/v1/state", token = token), false, phone).first)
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

    @Test fun homeAddresses() {
        for (a in listOf("192.168.31.38", "10.1.2.3", "172.20.0.1", "127.0.0.1", "169.254.1.1", "fe80::1", "fd7a::1", "::1"))
            assertTrue(a, Networks.isLocal(InetAddress.getByName(a)))
        for (a in listOf("46.63.15.5", "100.101.102.103", "8.8.8.8", "2a00:1450::1", "172.32.0.1"))
            assertFalse(a, Networks.isLocal(InetAddress.getByName(a)))
        assertTrue(Networks.isPrivate("192.168.31.38"))
        assertFalse(Networks.isPrivate("100.101.102.103"))
    }

    @Test fun anOutsideAddressIsDroppedForAnHourAfterFiveFailures() {
        var now = 1_000_000L
        val guard = Guard { now }
        val scanner = InetAddress.getByName("198.51.100.9")
        repeat(Guard.LIMIT - 1) { guard.failed(scanner) }
        assertTrue(guard.allowed(scanner))
        guard.failed(scanner)
        assertFalse(guard.allowed(scanner))
        now += Guard.BAN_MS - 1
        assertFalse(guard.allowed(scanner))
        now += 2
        assertTrue(guard.allowed(scanner))
        // A success clears the count; home addresses are never dropped.
        repeat(Guard.LIMIT - 1) { guard.failed(scanner) }
        guard.succeeded(scanner)
        guard.failed(scanner)
        assertTrue(guard.allowed(scanner))
        val home = InetAddress.getByName("192.168.31.82")
        repeat(Guard.LIMIT * 3) { guard.failed(home) }
        assertTrue(guard.allowed(home))
    }

    private fun certSha(name: String) = Pairing.hex(java.security.MessageDigest.getInstance("SHA-256")
        .digest(keys(name).getCertificate(name).encoded))

    /** A real TLS 1.3 handshake over loopback against the relay's [Listener], as the given client (or none). */
    private fun handshake(client: String?, pairing: Pairing, guard: Guard = Guard()): Int? {
        val serverContext = SSLContext.getInstance("TLSv1.3").apply {
            init(TestIdentity.managers("server"), arrayOf(ClientTrust(pairing)), null)
        }
        val server = serverContext.serverSocketFactory.createServerSocket(0, 5, InetAddress.getLoopbackAddress()) as SSLServerSocket
        val api = Api(pairing, { "Relay" }, "7", wake = { mac, b -> woken += mac to b })
        Thread { Listener(server, api, guard).run() }.start()
        try {
            val trustAll = object : X509TrustManager {
                override fun checkClientTrusted(c: Array<out java.security.cert.X509Certificate>?, a: String?) {}
                override fun checkServerTrusted(c: Array<out java.security.cert.X509Certificate>?, a: String?) {}
                override fun getAcceptedIssuers() = emptyArray<java.security.cert.X509Certificate>()
            }
            val kms = client?.let { TestIdentity.managers(it) }
            val ctx = SSLContext.getInstance("TLSv1.3").apply { init(kms, arrayOf<TrustManager>(trustAll), null) }
            return runCatching {
                (ctx.socketFactory.createSocket(InetAddress.getLoopbackAddress(), server.localPort) as SSLSocket).use { s ->
                    s.soTimeout = 3000
                    s.startHandshake()
                    s.outputStream.write("GET /v1/relay HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray())
                    s.outputStream.flush()
                    s.inputStream.bufferedReader().readLine()?.split(' ')?.getOrNull(1)?.toInt()
                }
            }.getOrNull()
        } finally {
            server.close()
        }
    }

    @Test fun onlyThePairedPhonesCertificateGetsThroughTheHandshake() {
        val keep = MapKeep()
        val p = Pairing(keep)
        // Pairing closed and nothing pinned: no certificate gets in, and no HTTP is ever read.
        assertNull(handshake("client", p))
        assertNull(handshake(null, p))
        // The paired phone's certificate pinned: it reaches HTTP (401 here, it sent no token); another one does not.
        keep.put("client", certSha("client"))
        assertEquals(401, handshake("client", p))
        assertNull(handshake("client-other", p))
        assertNull(handshake(null, p))
    }

    @Test fun pairingLetsAHomeCertificateInOnlyWhileTheCodeIsShown() {
        val p = Pairing(MapKeep())
        p.open()
        // Loopback counts as home: a new phone reaches HTTP to pair.
        assertEquals(401, handshake("client-other", p))
        p.close()
        assertNull(handshake("client-other", p))
    }

    @Test fun trustDecidesByCertificateAndSource() {
        val keep = MapKeep()
        val p = Pairing(keep)
        val trust = ClientTrust(p)
        val cert = keys("client").getCertificate("client") as java.security.cert.X509Certificate
        val outside = InetAddress.getByName("198.51.100.9")
        val inside = InetAddress.getByName("192.168.31.82")
        assertFalse(trust.allows(arrayOf(cert), inside))
        p.open()
        assertTrue(trust.allows(arrayOf(cert), inside))
        assertFalse(trust.allows(arrayOf(cert), outside))
        assertFalse(trust.allows(null, inside))
        p.close()
        keep.put("client", certSha("client"))
        assertTrue(trust.allows(arrayOf(cert), outside))
    }


    @Test fun tailscaleRange() {
        assertTrue(Networks.isTailscale("100.101.102.103"))
        assertTrue(Networks.isTailscale("100.64.0.1"))
        assertFalse(Networks.isTailscale("100.128.0.1"))
        assertFalse(Networks.isTailscale("192.168.31.213"))
    }
}
