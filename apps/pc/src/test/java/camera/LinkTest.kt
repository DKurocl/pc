package ua.olex.pc.camera

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import kotlin.concurrent.thread

private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

class LinkTest {
    private val key = ByteArray(32) { it.toByte() }
    private val pc = ByteArray(16) { (0xa0 + it).toByte() }
    private val phone = ByteArray(16) { (0xb0 + it).toByte() }

    @Test fun theCodeIsReadAsOmniWritesIt() {
        val code = "omnicam:1:AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8:DESKTOP: one"
        val read = Pairing.decode(code)!!
        assertArrayEquals(key, read.key)
        assertEquals("DESKTOP: one", read.pc)
        assertEquals(code, read.encode())
        for (bad in listOf("", "https://example.com", "omnicam:2:AAEC:PC", "omnicam:1:AAEC:PC", "omnicam:1:???:PC", code.substringBeforeLast(":D"), code.substringBefore("DESK")))
            assertNull(bad, Pairing.decode(bad))
    }

    /** The same numbers stand in phone.rs. */
    @Test fun bothSidesSpeakTheSame() {
        val asked = "OMC1".toByteArray() + pc + sign(key, "find".toByteArray(), pc)
        assertEquals(ASKED, asked.hex())
        assertEquals(ANSWERED, answer(key, asked, ByteArray(8) { 7 }, "Mi A3")!!.hex())
        val out = ByteArrayOutputStream()
        val line = Line.meet(key, ByteArrayInputStream("OMC1".toByteArray() + pc), out, phone)
        line.send('F', byteArrayOf(1, 3), ByteBuffer.wrap("picture".toByteArray()))
        line.send('E', "why".toByteArray())
        assertEquals(phone.hex() + SENT, out.toByteArray().hex())
    }

    @Test fun strangersGetNoAnswer() {
        val asked = "OMC1".toByteArray() + pc + sign(key, "find".toByteArray(), pc)
        assertNull(answer(ByteArray(32), asked, ByteArray(8), "x"))
        assertNull(answer(key, asked.copyOf(asked.size - 1), ByteArray(8), "x"))
        assertNull(answer(key, ByteArray(0), ByteArray(8), "x"))
        for (i in asked.indices) assertNull(answer(key, asked.copyOf().also { it[i] = (it[i] + 1).toByte() }, ByteArray(8), "x"))
    }

    private fun lines(first: ByteArray, second: ByteArray, work: (Line, Line, Socket) -> Unit) = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { door ->
        val out = Socket(door.inetAddress, door.localPort)
        val inside = door.accept()
        lateinit var theirs: Line
        val calling = thread { theirs = Line.call(first, out.getInputStream(), out.getOutputStream()) }
        val own = Line.meet(second, inside.getInputStream(), inside.getOutputStream())
        calling.join()
        out.use { inside.use { work(theirs, own, out) } }
    }

    @Test fun wordsArriveInOrderBothWays() = lines(key, key) { omni, phone, _ ->
        val picture = ByteBuffer.wrap(ByteArray(40_000) { it.toByte() })
        repeat(3) { i ->
            omni.send('O', "order $i".toByteArray())
            assertEquals('O' to "order $i", phone.receive().let { it.first to String(it.second) })
            phone.send('F', byteArrayOf(1, 2), picture.duplicate())
            val (kind, bytes) = omni.receive()
            assertEquals('F' to 40_002, kind to bytes.size)
            assertEquals(39_999.toByte(), bytes.last())
        }
    }

    @Test fun anotherKeyOrAChangedWordEndsTheLine() {
        lines(key, ByteArray(32)) { stranger, phone, _ ->
            stranger.send('O', "{}".toByteArray())
            assertThrows(IOException::class.java) { phone.receive() }
        }
        lines(key, key) { _, phone, wire ->
            wire.getOutputStream().write(ByteBuffer.allocate(4 + 20).putInt(20).array())
            assertThrows(IOException::class.java) { phone.receive() }
        }
        // Nor does it wait for a word of two gigabytes.
        lines(key, key) { _, phone, wire ->
            wire.getOutputStream().write(ByteBuffer.allocate(4).putInt(Int.MAX_VALUE).array())
            assertThrows(IOException::class.java) { phone.receive() }
        }
    }

    private companion object {
        const val ASKED = "4f4d4331a0a1a2a3a4a5a6a7a8a9aaabacadaeaffcfbfaa5c24dba2725d474a087200878b46a516bd36ef37fe2a1dfe11914e4e7"
        const val ANSWERED = "4f4d433107070707070707074d69204133bbce069b28bf0a0230abfa989067faa745161d21ff1c3e807f29dc0009b78439"
        const val SENT = "0000001a5b40e552f18bf0ebdb87dd7cf6516291fb7f3041fa4bb013a85500000014c175825e00ac4e9ddbc156493f80e76dda0d675e"
    }
}
