package ua.olex.pc

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.roundToInt

/** Mouse and keyboard input for the PC (SPEC.md 1.6), framed as agent/src/input.rs and protocol/fixtures/input-frames.hex say. */
sealed interface Input {
    data object Ping : Input
    data class Move(val dx: Int, val dy: Int) : Input
    data class Button(val button: Mouse, val down: Boolean) : Input
    data class Click(val button: Mouse) : Input
    /** In 1/120 of a wheel notch, positive up and right. */
    data class Scroll(val dx: Int, val dy: Int) : Input
    data class Key(val mods: Int, val vk: Int) : Input
    data class Text(val text: String) : Input
    /** Holds or lets go of a key: Ctrl held for a pinch to zoom. */
    data class Hold(val vk: Int, val down: Boolean) : Input

    companion object {
        const val CTRL = 1; const val ALT = 2; const val SHIFT = 4; const val WIN = 8
        const val MAX_TEXT = 4096
    }
}

enum class Mouse(val wire: Int) { LEFT(1), RIGHT(2), MIDDLE(3) }

object Frames {
    private fun ByteArrayOutputStream.i16(v: Int) { val c = v.coerceIn(-32768, 32767); write(c shr 8 and 0xff); write(c and 0xff) }

    fun encode(input: Input, out: ByteArrayOutputStream) {
        when (input) {
            Input.Ping -> out.write(0)
            is Input.Move -> { out.write(1); out.i16(input.dx); out.i16(input.dy) }
            is Input.Button -> { out.write(2); out.write(input.button.wire); out.write(if (input.down) 1 else 0) }
            is Input.Click -> { out.write(3); out.write(input.button.wire) }
            is Input.Scroll -> { out.write(4); out.i16(input.dx); out.i16(input.dy) }
            is Input.Key -> { out.write(5); out.write(input.mods); out.write(input.vk) }
            is Input.Hold -> { out.write(7); out.write(input.vk); out.write(if (input.down) 1 else 0) }
            is Input.Text -> {
                // Long text goes as several frames, each cut between whole characters.
                var rest = input.text
                while (rest.isNotEmpty()) {
                    var n = rest.length
                    while (rest.substring(0, n).toByteArray().size > Input.MAX_TEXT) n = n * 3 / 4
                    if (n < rest.length && Character.isHighSurrogate(rest[n - 1])) n--
                    val bytes = rest.substring(0, n).toByteArray()
                    out.write(6); out.write(bytes.size shr 8); out.write(bytes.size and 0xff); out.write(bytes)
                    rest = rest.substring(n)
                }
            }
        }
    }

    fun encode(inputs: List<Input>): ByteArray = ByteArrayOutputStream().also { o -> inputs.forEach { encode(it, o) } }.toByteArray()
}

/**
 * Turns fingers on the touchpad into input: one finger moves the pointer, a tap clicks, two fingers scroll, a
 * two-finger tap is a right click, two fingers pinching zoom (Ctrl and the wheel), and a press held still for a
 * moment, then moved, drags with the left button down. Three fingers do what they do on a Windows touchpad: a swipe
 * up shows Task view, down shows the desktop, left and right switch apps; a three-finger tap is a middle click.
 * Pure logic on touch coordinates (pixels) and times (ms), so the tests drive it without a screen.
 */
class Touchpad(var speed: Float, private val slop: Float, private val send: (Input) -> Unit, private val onDragStart: () -> Unit = {},
    /** False for an agent older than [HOLD_AGENT]: two fingers then only scroll. */
    var pinch: Boolean = true) {
    private data class Finger(val startX: Float, val startY: Float, var x: Float, var y: Float)
    private enum class Two { UNDECIDED, SCROLL, PINCH }
    private val fingers = LinkedHashMap<Long, Finger>()
    private var start = 0L
    private var most = 0
    private var moved = false
    private var dragging = false
    private var two = Two.UNDECIDED
    private var spread = 0f
    private var zoom = 0f
    private var restX = 0f; private var restY = 0f
    private var scrollX = 0f; private var scrollY = 0f
    private var swipeX = 0f; private var swipeY = 0f

    private fun distance(): Float {
        val (a, b) = fingers.values.take(2)
        return kotlin.math.hypot(a.x - b.x, a.y - b.y)
    }

    fun down(id: Long, x: Float, y: Float, t: Long) {
        if (fingers.isEmpty()) {
            start = t; most = 0; moved = false; dragging = false; two = Two.UNDECIDED
            restX = 0f; restY = 0f; scrollX = 0f; scrollY = 0f; swipeX = 0f; swipeY = 0f; zoom = 0f
        }
        fingers[id] = Finger(x, y, x, y)
        most = maxOf(most, fingers.size)
        // A second finger ends one-finger moving: whatever follows is a scroll or a pinch.
        if (fingers.size > 1) { restX = 0f; restY = 0f }
        if (fingers.size == 2) spread = distance()
    }

    fun move(id: Long, x: Float, y: Float, t: Long) {
        val f = fingers[id] ?: return
        val dx = x - f.x; val dy = y - f.y
        f.x = x; f.y = y
        if (!moved) {
            if (abs(x - f.startX) < slop && abs(y - f.startY) < slop) return
            moved = true
            if (fingers.size == 1 && most == 1 && t - start >= HOLD_MS) {
                dragging = true
                onDragStart()
                send(Input.Button(Mouse.LEFT, true))
            }
        }
        if (most >= 3) {
            // Each finger's share, so three fingers moving together count once.
            swipeX += dx / fingers.size; swipeY += dy / fingers.size
            return
        }
        if (fingers.size == 1 && most == 1) {
            restX += dx * speed; restY += dy * speed
            val mx = restX.toInt(); val my = restY.toInt()
            if (mx != 0 || my != 0) { restX -= mx; restY -= my; send(Input.Move(mx, my)) }
        } else if (fingers.size == 2) {
            val d = distance()
            if (pinch && two == Two.UNDECIDED && abs(d - spread) >= slop * PINCH_SLOPS) {
                two = Two.PINCH; zoom = 0f; spread = d
                send(Input.Hold(VK_CONTROL, true))
            }
            if (two == Two.PINCH) {
                zoom += d - spread; spread = d
                while (abs(zoom) >= ZOOM_STEP) {
                    val out = zoom > 0
                    send(Input.Scroll(0, if (out) 120 else -120))
                    zoom -= if (out) ZOOM_STEP else -ZOOM_STEP
                }
                return
            }
            // Each finger's share of the motion, so two fingers moving together scroll once.
            scrollX -= dx * SCROLL / fingers.size; scrollY += dy * SCROLL / fingers.size
            val sx = scrollX.roundToInt(); val sy = scrollY.roundToInt()
            if (abs(sy) >= SCROLL_STEP || abs(sx) >= SCROLL_STEP) {
                two = Two.SCROLL
                send(Input.Scroll(if (abs(sx) >= SCROLL_STEP) sx else 0, if (abs(sy) >= SCROLL_STEP) sy else 0))
                if (abs(sx) >= SCROLL_STEP) scrollX -= sx
                if (abs(sy) >= SCROLL_STEP) scrollY -= sy
            }
        }
    }

    fun up(id: Long, t: Long) {
        if (fingers.remove(id) == null) return
        // The pinch ends as soon as a finger lifts, so Ctrl is never left down.
        if (two == Two.PINCH && fingers.size < 2) { two = Two.SCROLL; send(Input.Hold(VK_CONTROL, false)) }
        if (fingers.isNotEmpty()) return
        when {
            dragging -> send(Input.Button(Mouse.LEFT, false))
            most >= 3 && maxOf(abs(swipeX), abs(swipeY)) >= slop * SWIPE_SLOPS -> send(swipe())
            !moved && t - start < TAP_MS -> send(Input.Click(when { most >= 3 -> Mouse.MIDDLE; most == 2 -> Mouse.RIGHT; else -> Mouse.LEFT }))
        }
        dragging = false
    }

    private fun swipe(): Input = if (abs(swipeY) >= abs(swipeX)) {
        if (swipeY < 0) Input.Key(Input.WIN, 0x09) else Input.Key(Input.WIN, 0x44)
    } else {
        if (swipeX > 0) Input.Key(Input.ALT, 0x09) else Input.Key(Input.ALT or Input.SHIFT, 0x09)
    }

    companion object {
        const val HOLD_MS = 350L
        const val TAP_MS = 250L
        /** Wheel units per pixel of finger travel. */
        const val SCROLL = 3f
        const val SCROLL_STEP = 12
        /** Fingers this many slops closer or apart pinch; a zoom step every [ZOOM_STEP] pixels. */
        const val PINCH_SLOPS = 3f
        const val ZOOM_STEP = 40f
        const val SWIPE_SLOPS = 6f
        const val VK_CONTROL = 0xa2
    }
}

/** What to type for a change in the keyboard page's text box: backspaces for what went, then what came. */
fun typed(old: String, new: String): List<Input> {
    var common = 0
    while (common < old.length && common < new.length && old[common] == new[common]) common++
    val out = ArrayList<Input>()
    repeat(old.codePointCount(common, old.length)) { out += Input.Key(0, VK_BACK) }
    if (common < new.length) out += Input.Text(new.substring(common))
    return out
}

const val VK_BACK = 0x08

/** The keys the phone's keyboard lacks (SPEC.md 1.6, 1.18), with their Windows key codes. */
enum class PcKey(val label: String, val mods: Int, val vk: Int) {
    ESC("Esc", 0, 0x1b), TAB("Tab", 0, 0x09), ENTER("Enter", 0, 0x0d), BACKSPACE("Backspace", 0, 0x08), DELETE("Delete", 0, 0x2e),
    INSERT("Insert", 0, 0x2d), HOME("Home", 0, 0x24), END("End", 0, 0x23), PAGE_UP("Page Up", 0, 0x21), PAGE_DOWN("Page Down", 0, 0x22),
    PRINT("Print Screen", 0, 0x2c), MENU("Menu", 0, 0x5d),
    LEFT("Left", 0, 0x25), UP("Up", 0, 0x26), DOWN("Down", 0, 0x28), RIGHT("Right", 0, 0x27),
    WIN("Win", 0, 0x5b), ALT_TAB("Alt+Tab", Input.ALT, 0x09), COPY("Ctrl+C", Input.CTRL, 0x43), PASTE("Ctrl+V", Input.CTRL, 0x56),
    UNDO("Ctrl+Z", Input.CTRL, 0x5a), TASKS("Ctrl+Shift+Esc", Input.CTRL or Input.SHIFT, 0x1b);

    companion object {
        val editing = listOf(ESC, TAB, ENTER, BACKSPACE, DELETE, INSERT, HOME, END, PAGE_UP, PAGE_DOWN, PRINT, MENU)
        val arrows = listOf(LEFT, UP, DOWN, RIGHT)
        val shortcuts = listOf(WIN, ALT_TAB, COPY, PASTE, UNDO, TASKS)
        /** F1 to F12. */
        val function = (1..12).map { "F$it" to 0x6f + it }
    }
}

/** The modifiers the keyboard page holds for the next key, as [Input] bits with their labels. */
val modifierKeys = listOf("Ctrl" to Input.CTRL, "Alt" to Input.ALT, "Shift" to Input.SHIFT, "Win" to Input.WIN)

/**
 * A key typed in the text box while modifiers are held becomes that key with them (Ctrl and A selects all), when it
 * has a key of its own: a Latin letter or a digit. Otherwise null, and the text is typed as it is.
 */
fun chord(mods: Int, typed: String): Input.Key? {
    if (mods == 0 || typed.length != 1) return null
    val c = typed[0].uppercaseChar()
    return if (c in 'A'..'Z' || c in '0'..'9') Input.Key(mods, c.code) else null
}

/**
 * Notices a stream that stopped answering. The agent answers every batch it reads with one byte, so a write left
 * unanswered for [timeoutMs] means the connection is gone even though writes still go into the phone's buffer.
 */
class AckWatch(private val timeoutMs: Long) {
    /** When the oldest unanswered write went; null when everything written was answered. */
    private var since: Long? = null

    @Synchronized fun wrote(now: Long) { if (since == null) since = now }
    @Synchronized fun answered() { since = null }
    @Synchronized fun dead(now: Long) = since.let { it != null && now - it > timeoutMs }

    /** How long the writer may wait for input: until a ping is due, or until an answer is overdue. */
    @Synchronized fun wait(now: Long, pingMs: Long): Long = since?.let { (it + timeoutMs - now + 1).coerceAtLeast(1) } ?: pingMs

    /** Whether a write is waiting for its answer (then the writer does not ping, it waits for the answer). */
    @Synchronized fun waiting() = since != null
}

/**
 * The kept-open input stream to the agent: one TLS connection, `GET /v1/input` upgraded to `pc-input`, then frames.
 * Moves waiting in the queue are joined before they are written, so a slow network sends fewer, larger moves rather
 * than stale ones. An agent that answers each batch (`Pc-Input-Acks`, agent/src/input.rs) is pinged every 3 s and the
 * stream is given up when an answer is 5 s late; an older one gets a ping every 20 s so it keeps the stream open.
 */
class InputLink(private val host: String, private val port: Int, private val fingerprint: String, private val token: String,
    private val tunnel: (() -> SSLSocket)? = null,
) {
    private val queue = LinkedBlockingQueue<Input>()
    @Volatile private var socket: SSLSocket? = null
    @Volatile private var closed = false
    @Volatile private var gone = false
    /** Told whether Windows refused the last batch (an app running as administrator, or the secure desktop, in front). */
    @Volatile var onRefused: (Boolean) -> Unit = {}

    fun send(input: Input) { if (!closed) queue.offer(input) }

    /** Connects and writes until [close]; throws [AgentError] when the agent refuses, [IOException] when the link drops. */
    fun run(onOpen: () -> Unit = {}) {
        val s = tunnel?.invoke() ?: PinnedTrust.factory(fingerprint).createSocket() as SSLSocket
        socket = s
        try {
            if (!s.isConnected) s.connect(java.net.InetSocketAddress(host, port), 3000)
            s.tcpNoDelay = true
            s.soTimeout = 8000
            s.startHandshake()
            if (PinnedTrust.sha256(s.session.peerCertificates[0].encoded) != fingerprint) throw IOException("This is not the paired PC")
            val out = s.outputStream
            out.write(("GET /v1/input HTTP/1.1\r\nHost: ${if (tunnel == null) host else "pc.invalid"}\r\nAuthorization: Bearer $token\r\n" +
                "Upgrade: pc-input\r\nConnection: Upgrade\r\n$ACKS_HEADER: 1\r\nContent-Length: 0\r\n\r\n").toByteArray())
            out.flush()
            val (status, headers) = head(s.inputStream)
            if (status != 101) throw AgentError(status, if (status == 503) "not_signed_in" else "http_$status",
                if (status == 503) "Sign in on the PC" else if (status == 401) "Not paired any more" else "The PC refused input ($status)")
            val acks = headers[ACKS_HEADER.lowercase()] == "1"
            s.soTimeout = 0
            val watch = AckWatch(ACK_TIMEOUT_MS)
            if (acks) thread(isDaemon = true, name = "pc-input-answers") {
                try {
                    val input = s.inputStream
                    while (true) {
                        val b = input.read()
                        if (b < 0) break
                        watch.answered()
                        onRefused(b == REFUSED)
                    }
                } catch (_: IOException) {
                }
                gone = true
                queue.offer(Input.Ping)
            }
            // Whatever was queued before the stream opened is stale now (a reconnect): pointer travel is dropped.
            queue.removeIf { it is Input.Move || it is Input.Scroll }
            onOpen()
            val pingMs = if (acks) ACK_PING_MS else PING_MS
            while (!closed) {
                if (gone) throw IOException("The PC closed the input stream")
                val now = now()
                if (watch.dead(now)) throw IOException("The PC stopped answering")
                val first = queue.poll(watch.wait(now, pingMs), TimeUnit.MILLISECONDS)
                if (first == null && watch.waiting()) continue
                val batch = ArrayList<Input>().apply { add(first ?: Input.Ping) }
                queue.drainTo(batch)
                if (closed || gone) continue
                out.write(Frames.encode(join(batch)))
                out.flush()
                if (acks) watch.wrote(now())
            }
        } finally {
            runCatching { s.close() }
        }
    }

    fun close() { closed = true; queue.offer(Input.Ping); runCatching { socket?.close() } }

    companion object {
        const val PING_MS = 20_000L
        const val ACK_PING_MS = 3_000L
        const val ACK_TIMEOUT_MS = 5_000L
        const val ACKS_HEADER = "Pc-Input-Acks"
        const val TAKEN = 0
        const val REFUSED = 1

        private fun now() = System.nanoTime() / 1_000_000

        /** Reads the answer's head: its status and its headers, names in lower case. */
        fun head(input: InputStream): Pair<Int, Map<String, String>> {
            val line = StringBuilder()
            var status = -1
            val headers = HashMap<String, String>()
            var left = 16384
            while (true) {
                if (--left < 0) throw IOException("Too many response headers")
                val b = input.read()
                if (b < 0) throw IOException("The PC closed the input stream")
                if (b == '\n'.code) {
                    val l = line.toString().trimEnd('\r')
                    if (status < 0) status = l.split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("Not an HTTP answer")
                    else if (l.isEmpty()) return status to headers
                    else l.indexOf(':').takeIf { it > 0 }?.let { headers[l.substring(0, it).trim().lowercase()] = l.substring(it + 1).trim() }
                    line.clear()
                } else if (line.length < 1024) line.append(b.toChar())
            }
        }

        /** Joins runs of moves and of scrolls; everything else keeps its place. */
        fun join(batch: List<Input>): List<Input> {
            val out = ArrayList<Input>()
            for (i in batch) {
                val last = out.lastOrNull()
                when {
                    i is Input.Move && last is Input.Move -> out[out.lastIndex] = Input.Move(last.dx + i.dx, last.dy + i.dy)
                    i is Input.Scroll && last is Input.Scroll -> out[out.lastIndex] = Input.Scroll(last.dx + i.dx, last.dy + i.dy)
                    i is Input.Ping && batch.size > 1 -> {}
                    else -> out += i
                }
            }
            return out
        }
    }
}
