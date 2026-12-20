package ua.olex.pc

import java.io.File
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Frames against protocol/fixtures (the agent's tests decode the same bytes), and the touchpad's gestures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class InputTest {
    private fun fixture(name: String) = File("../../protocol/fixtures/$name").readText()

    private fun fromJson(): List<Input> {
        val a = JSONArray(fixture("input-frames.json"))
        return (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            fun button() = Mouse.valueOf(o.getString("button").uppercase())
            when (o.getString("t")) {
                "ping" -> Input.Ping
                "move" -> Input.Move(o.getInt("dx"), o.getInt("dy"))
                "button" -> Input.Button(button(), o.getBoolean("down"))
                "click" -> Input.Click(button())
                "scroll" -> Input.Scroll(o.getInt("dx"), o.getInt("dy"))
                "key" -> Input.Key(o.getInt("mods"), o.getInt("vk"))
                "text" -> Input.Text(o.getString("text"))
                "hold" -> Input.Hold(o.getInt("vk"), o.getBoolean("down"))
                else -> error(o)
            }
        }
    }

    @Test fun framesMatchFixture() {
        val hex = fixture("input-frames.hex").filter { !it.isWhitespace() }
        assertEquals(hex, Frames.encode(fromJson()).joinToString("") { "%02x".format(it) })
    }

    @Test fun longTextIsCutBetweenCharacters() {
        val text = "\u0436".repeat(3000)
        val bytes = Frames.encode(listOf(Input.Text(text)))
        assertEquals(6, bytes[0].toInt())
        val first = (bytes[1].toInt() and 0xff shl 8) or (bytes[2].toInt() and 0xff)
        assertTrue(first <= Input.MAX_TEXT && first % 2 == 0)
        assertEquals(6, bytes[3 + first].toInt())
        assertEquals(3000 * 2 + 6, bytes.size)
    }

    @Test fun movesAreClampedToTheFrame() {
        val b = Frames.encode(listOf(Input.Move(40000, -40000)))
        assertEquals(listOf(1, 0x7f, 0xff, 0x80, 0x00), b.map { it.toInt() and 0xff })
    }

    @Test fun queuedMotionIsJoined() {
        assertEquals(listOf(Input.Move(3, 1), Input.Click(Mouse.LEFT), Input.Scroll(0, 240)),
            InputLink.join(listOf(Input.Move(1, 0), Input.Move(2, 1), Input.Ping, Input.Click(Mouse.LEFT), Input.Scroll(0, 120), Input.Scroll(0, 120))))
        assertEquals(listOf(Input.Ping), InputLink.join(listOf(Input.Ping)))
    }

    @Test fun typingSendsWhatChanged() {
        assertEquals(listOf(Input.Text("lo")), typed("hel", "hello"))
        assertEquals(listOf(Input.Key(0, VK_BACK), Input.Key(0, VK_BACK)), typed("hello", "hel"))
        assertEquals(listOf(Input.Key(0, VK_BACK), Input.Text("p!")), typed("helo", "help!"))
        // Autocorrect fixes a word: the letters after the first difference go, the right ones come.
        assertEquals(listOf(Input.Key(0, VK_BACK), Input.Key(0, VK_BACK), Input.Text("he ")), typed("teh", "the "))
        // An emoji is one backspace on the PC.
        assertEquals(listOf(Input.Key(0, VK_BACK)), typed("ok\uD83D\uDC4D", "ok"))
    }

    private fun pad(speed: Float = 1f): Pair<Touchpad, MutableList<Input>> {
        val sent = ArrayList<Input>()
        return Touchpad(speed, 8f, { sent += it }) to sent
    }

    @Test fun tapClicks() {
        val (p, sent) = pad()
        p.down(1, 100f, 100f, 0); p.move(1, 103f, 102f, 50); p.up(1, 120)
        assertEquals(listOf(Input.Click(Mouse.LEFT)), sent)
    }

    @Test fun slowTapIsNoClick() {
        val (p, sent) = pad()
        p.down(1, 100f, 100f, 0); p.up(1, 600)
        assertEquals(emptyList<Input>(), sent)
    }

    @Test fun oneFingerMovesWithSpeed() {
        val (p, sent) = pad(2f)
        p.down(1, 0f, 0f, 0); p.move(1, 10f, 0f, 16); p.move(1, 10.25f, 5f, 32); p.move(1, 10.5f, 5f, 48); p.up(1, 64)
        assertEquals(listOf(Input.Move(20, 0), Input.Move(0, 10), Input.Move(1, 0)), sent)
    }

    @Test fun twoFingersScrollAndTapRightClicks() {
        val (p, sent) = pad()
        p.down(1, 0f, 0f, 0); p.down(2, 50f, 0f, 10); p.up(1, 100); p.up(2, 110)
        assertEquals(listOf(Input.Click(Mouse.RIGHT)), sent)
        sent.clear()
        p.down(1, 0f, 100f, 0); p.down(2, 50f, 100f, 5)
        // Both fingers move 20 px down: content follows the fingers, so the wheel turns up.
        p.move(1, 0f, 120f, 30); p.move(2, 50f, 120f, 30)
        p.up(1, 200); p.up(2, 200)
        assertEquals(listOf(Input.Scroll(0, 30), Input.Scroll(0, 30)), sent)
    }

    @Test fun holdThenMoveDrags() {
        var started = 0
        val sent = ArrayList<Input>()
        val p = Touchpad(1f, 8f, { sent += it }, onDragStart = { started++ })
        p.down(1, 0f, 0f, 0); p.move(1, 20f, 0f, 500); p.move(1, 30f, 0f, 520); p.up(1, 600)
        assertEquals(listOf(Input.Button(Mouse.LEFT, true), Input.Move(20, 0), Input.Move(10, 0), Input.Button(Mouse.LEFT, false)), sent)
        assertEquals(1, started)
    }

    @Test fun pinchHoldsCtrlAndZooms() {
        val (p, sent) = pad()
        p.down(1, 100f, 100f, 0); p.down(2, 200f, 100f, 5)
        // Apart by 30 px decides the pinch, then 80 px more is two zoom steps in.
        p.move(2, 230f, 100f, 20); p.move(2, 310f, 100f, 40)
        p.up(2, 60)
        assertEquals(Input.Hold(Touchpad.VK_CONTROL, true), sent.first())
        assertEquals(listOf(Input.Scroll(0, 120), Input.Scroll(0, 120)), sent.filterIsInstance<Input.Scroll>())
        assertEquals(Input.Hold(Touchpad.VK_CONTROL, false), sent.last())
        sent.clear(); p.up(1, 80)
        assertEquals(emptyList<Input>(), sent)
    }

    @Test fun theGyroDropsTremorAndCarriesParts() {
        val g = Gyro(1f)
        assertEquals(null, g.step(0.02f, -0.02f, 0.02f))
        // Turning right (negative yaw) at 0.5 rad/s for 0.1 s moves the pointer 60 px right.
        assertEquals(Input.Move(60, 0), g.step(-0.5f, 0f, 0.1f))
        // 0.4 px three times carries over into one pixel on the third.
        assertEquals(null, g.step(0f, -0.1f, 0.4f / 120f))
        assertEquals(null, g.step(0f, -0.1f, 0.4f / 120f))
        assertEquals(Input.Move(0, 1), g.step(0f, -0.1f, 0.4f / 120f))
        assertEquals("1:05", showClock(65)); assertEquals("1:00:01", showClock(3601))
    }

    @Test fun anOlderAgentGetsNoPinch() {
        val (p, sent) = pad()
        p.pinch = false
        p.down(1, 100f, 100f, 0); p.down(2, 200f, 100f, 5); p.move(2, 300f, 100f, 20); p.up(2, 60); p.up(1, 80)
        assertEquals(emptyList<Input>(), sent.filterIsInstance<Input.Hold>())
        assertEquals(true, agentAtLeast("1.11.0", HOLD_AGENT))
        assertEquals(true, agentAtLeast("1.12", HOLD_AGENT))
        assertEquals(false, agentAtLeast("1.6.0", HOLD_AGENT))
        assertEquals(false, agentAtLeast("1.10.9", HOLD_AGENT))
        assertEquals(false, agentAtLeast(null, HOLD_AGENT))
        assertEquals(false, agentAtLeast("dev", HOLD_AGENT))
    }

    @Test fun threeFingersSwipeAndTap() {
        fun swipe(dx: Float, dy: Float): List<Input> {
            val (p, sent) = pad()
            for (i in 1L..3L) p.down(i, i * 40f, 300f, 0)
            for (step in 1..4) for (i in 1L..3L) p.move(i, i * 40f + dx * step / 4, 300f + dy * step / 4, step * 16L)
            for (i in 1L..3L) p.up(i, 100)
            return sent
        }
        assertEquals(listOf(Input.Key(Input.WIN, 0x09)), swipe(0f, -120f))
        assertEquals(listOf(Input.Key(Input.WIN, 0x44)), swipe(0f, 120f))
        assertEquals(listOf(Input.Key(Input.ALT, 0x09)), swipe(120f, 0f))
        assertEquals(listOf(Input.Key(Input.ALT or Input.SHIFT, 0x09)), swipe(-120f, 0f))
        val (p, sent) = pad()
        for (i in 1L..3L) p.down(i, i * 40f, 300f, i)
        for (i in 1L..3L) p.up(i, 100)
        assertEquals(listOf(Input.Click(Mouse.MIDDLE)), sent)
    }

    @Test fun heldModifiersTurnALetterIntoAShortcut() {
        assertEquals(Input.Key(Input.CTRL, 'A'.code), chord(Input.CTRL, "a"))
        assertEquals(null, chord(Input.CTRL, "ф"))
        assertEquals(null, chord(0, "a"))
        assertEquals(0x7b, PcKey.function.last().second)
    }

    @Test fun answersMatchFixture() {
        val f = org.json.JSONObject(java.io.File("../../protocol/fixtures/input-acks.json").readText())
        assertEquals(f.getString("header"), InputLink.ACKS_HEADER)
        assertEquals(f.getInt("taken"), InputLink.TAKEN)
        assertEquals(f.getInt("refused"), InputLink.REFUSED)
    }

    @Test fun theHeadSaysWhetherTheAgentAnswers() {
        val head = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: pc-input\r\nConnection: Upgrade\r\nPc-Input-Acks: 1\r\n\r\n\u0000"
        val input = head.toByteArray().inputStream()
        val (status, headers) = InputLink.head(input)
        assertEquals(101, status)
        assertEquals("1", headers[InputLink.ACKS_HEADER.lowercase()])
        // The stream's own bytes are left for the reader.
        assertEquals(0, input.read())
        val old = InputLink.head("HTTP/1.1 101 Switching Protocols\r\nUpgrade: pc-input\r\n\r\n".toByteArray().inputStream())
        assertEquals(null, old.second[InputLink.ACKS_HEADER.lowercase()])
    }

    @Test fun anUnansweredWriteMeansTheStreamIsGone() {
        val w = AckWatch(5000)
        assertEquals(3000L, w.wait(1000, 3000))
        assertEquals(false, w.dead(100_000))
        w.wrote(1000)
        w.wrote(3000) // the oldest unanswered write counts
        assertEquals(true, w.waiting())
        assertEquals(5001L, w.wait(1000, 3000))
        assertEquals(1L, w.wait(9000, 3000))
        assertEquals(false, w.dead(6000))
        assertEquals(true, w.dead(6001))
        w.answered()
        assertEquals(false, w.dead(6001))
        assertEquals(false, w.waiting())
    }

    @Test fun aDroppedStreamIsTriedAgainThenGivenUp() {
        assertEquals(listOf(250L, 500L, 1000L, 2000L, 4000L), (1..InputRetry.TRIES).map { InputRetry.delayMs(it) })
        assertEquals(null, InputRetry.delayMs(InputRetry.TRIES + 1))
    }
}
