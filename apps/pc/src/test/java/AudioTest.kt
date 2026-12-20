package ua.olex.pc

import java.io.DataInputStream
import java.io.File
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class AudioTest {
    private val packet = File("../../protocol/fixtures/audio.hex").readText().trim().chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun stream(data: ByteArray) = AudioFrames(DataInputStream(data.inputStream()))

    @Test fun stereoAndRateChange() {
        val frames = stream(packet + byteArrayOf(0x80.toByte(), 0xbb.toByte(), 0, 0, 0, 15, 0, 0) + ByteArray(3840))
        frames.next { rate, pcm ->
            assertEquals(8000, rate)
            assertEquals(640, pcm.size)
            assertArrayEquals(byteArrayOf(0, -128, -1, 127), pcm.copyOf(4))
        }
        frames.next { rate, pcm ->
            assertEquals(48000, rate)
            assertEquals(3840, pcm.size)
        }
        assertTrue(agentAtLeast("1.15.0", AUDIO_AGENT))
        assertFalse(agentAtLeast("1.14.0", AUDIO_AGENT))
    }

    @Test fun rejectsUnknownRateWrongLengthAndTruncation() {
        for (bad in listOf(packet.copyOf(647), packet.copyOf(4), packet.clone().apply { this[3] = 127 },
            packet.clone().apply { this[7] = -1 }, packet.clone().apply { this[4] = 0 })) {
            assertThrows(IOException::class.java) { stream(bad).next { _, _ -> fail() } }
        }
    }
}
