package ua.olex.pc

import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tls.TestIdentity

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RelayControlTest {
    @Test fun fixtureAndRouteMatchRelay() {
        val p = Paired("PC", "192.168.31.166", null, PORT, "", null, "ab".repeat(32), null, null)
        assertEquals(File("../../protocol/fixtures/relay-target.json").readText().trim(), p.target(p.home!!))
        assertEquals("relay://my.home:51234", ("my.home" to 51234).route())
        assertThrows(IOException::class.java) {
            InputLink.head(("HTTP/1.1 101 OK\r\n" + "x: a\r\n".repeat(3000) + "\r\n").byteInputStream())
        }
    }

    private val local = InetAddress.getLoopbackAddress()
    private fun pin(name: String) = PinnedTrust.sha256(TestIdentity.cert(name).encoded)
    private fun key() = ClientKey(TestIdentity.key("client"), TestIdentity.cert("client"))
    private fun server() = (TestIdentity.context("server").serverSocketFactory.createServerSocket(0, 2, local)
        as SSLServerSocket).apply { soTimeout = 6000 }

    @Test fun controlUsesDistinctPinsAndKeepsPcTokenInside() {
        server().use { relay ->
            // The second server uses a separate certificate. The first server sees only the upgrade.
            val pc = TestIdentity.context("client-other")
            val check = CompletableFuture.runAsync {
                (relay.accept() as SSLSocket).use { outer ->
                    outer.soTimeout = 5000
                    val upgrade = outer.inputStream.bufferedReader().let { reader ->
                        generateSequence { reader.readLine() }.takeWhile { it.isNotEmpty() }.toList()
                    }
                    assertEquals("GET /v1/control HTTP/1.1", upgrade.first())
                    assertTrue("Authorization: Bearer relay-only" in upgrade)
                    assertTrue("Pc-Fingerprint: ${pin("client-other")}" in upgrade)
                    assertFalse(upgrade.any { "agent-only" in it })
                    outer.outputStream.write(("HTTP/1.1 101 Switching Protocols\r\nConnection: Upgrade\r\n" +
                        "Upgrade: pc-control\r\n\r\n").toByteArray())
                    outer.outputStream.flush()
                    val localSocket = transport(outer)
                    (pc.socketFactory.createSocket(localSocket, "pc.invalid", PORT, true) as SSLSocket).use { inner ->
                        inner.useClientMode = false
                        inner.soTimeout = 5000
                        val reader = inner.inputStream.bufferedReader()
                        val head = generateSequence { reader.readLine() }.takeWhile { it.isNotEmpty() }.toList()
                        assertEquals("PUT /v1/sound/mute HTTP/1.1", head.first())
                        assertTrue("Authorization: Bearer agent-only" in head)
                        assertFalse(head.any { "relay-only" in it })
                        val size = head.single { it.startsWith("Content-Length: ") }.substringAfter(": ").toInt()
                        assertEquals("""{"muted":true}""", buildString { repeat(size) { append(reader.read().toChar()) } })
                        inner.outputStream.write("HTTP/1.1 204 No Content\r\nContent-Length: 0\r\n\r\n".toByteArray())
                        inner.outputStream.flush()
                        reader.read()
                    }
                }
            }
            val fp = pin("client-other")
            val pcAgent = Agent("relay", PORT, fp, "agent-only", tunnel = {
                controlSocket(local.hostAddress!! to relay.localPort, pin("server"), "relay-only", key(), fp)
            })
            try { pcAgent.mute(true) } finally { check.get(10, TimeUnit.SECONDS) }
        }
    }

    @Test fun relayRejectionDoesNotUnpairWindows() {
        server().use { relay ->
            val answer = CompletableFuture.runAsync {
                relay.accept().use { peer ->
                    peer.soTimeout = 5000
                    val reader = peer.getInputStream().bufferedReader()
                    while (reader.readLine().isNotEmpty()) Unit
                    peer.getOutputStream().write("HTTP/1.1 401 Unauthorized\r\nContent-Length: 0\r\n\r\n".toByteArray())
                }
            }
            val error = assertThrows(IOException::class.java) {
                controlSocket(local.hostAddress!! to relay.localPort, pin("server"), "relay-only", key(), pin("client-other"))
            }
            assertTrue(error.message.orEmpty().contains("401"))
            answer.get(6, TimeUnit.SECONDS)
        }
    }
}
