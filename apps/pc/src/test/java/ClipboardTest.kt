package ua.olex.pc

import android.content.Intent
import java.io.File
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
class ClipboardTest {
    private fun fixture(name: String) = File("../../protocol/fixtures/$name.json").readText().trim()

    @Test fun textMatchesTheAgentExamples() {
        val sample = ClipText.reply(fixture("clipboard"))
        assertEquals("Notes\nПривіт, PC!", sample)
        assertEquals(fixture("clipboard-write"), ClipText.write(sample))
        assertEquals(fixture("clipboard-selection"), ClipText.read(true))
        assertEquals("""{"action":"read"}""", ClipText.read(false))
        assertFalse(ClipText.valid(""))
        assertFalse(ClipText.valid("a\u0000b"))
        assertFalse(ClipText.valid("a".repeat(8193)))
        assertTrue(ClipText.valid("a".repeat(8192)))
        assertTrue(runCatching { ClipText.reply("""{"text":""}""") }.isFailure)
    }

    @Test fun plainTextIsOnlyADraft() {
        val intent = Intent(Intent.ACTION_SEND).setType("text/plain")
        assertNull(ClipText.shared(intent))
        intent.putExtra(Intent.EXTRA_TEXT, "https://example.org")
        assertEquals("https://example.org", ClipText.shared(intent))
        assertNull(ClipText.shared(Intent(intent).setType("text/html")))
        assertNull(ClipText.shared(Intent(intent).setAction(Intent.ACTION_VIEW)))
        assertNull(ClipText.shared(Intent(intent).putExtra(Intent.EXTRA_TEXT, "x".repeat(8193))))
    }

    @Test fun historyIsNewestFirstAndBounded() {
        val history = (0..12).fold(emptyList<String>()) { texts, n -> ClipText.add(texts, n.toString()) }
        assertEquals((12 downTo 3).map(Int::toString), history)
        assertEquals(listOf("10", "12", "11", "9", "8", "7", "6", "5", "4", "3"), ClipText.add(history, "10"))
        assertEquals(history, ClipText.add(history, ""))
    }

    @Test fun longSpeechDoesNotSplitAnEmoji() {
        val text = "a\uD83D\uDC4Bb"
        assertEquals(listOf("a", "\uD83D\uDC4B", "b"), ClipText.parts(text, 2))
        assertEquals(text, ClipText.parts(text, 2).joinToString(""))
    }

    @Test fun agentNeedsAnUnlockedDesktopAndTheNewProtocol() {
        val old = Json.state(fixture("state"))
        assertNotNull(ClipText.issue(old))
        assertNotNull(ClipText.issue(null))
        val current = old.copy(version = CLIPBOARD_AGENT)
        assertNull(ClipText.issue(current))
        assertNotNull(ClipText.issue(current.copy(signedIn = false)))
        assertNotNull(ClipText.issue(current.copy(logon = current.logon.copy(screen = LogonScreen.LOCKED))))
    }
}
