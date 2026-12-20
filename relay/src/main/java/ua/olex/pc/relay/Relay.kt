package ua.olex.pc.relay

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.security.MessageDigest
import java.security.SecureRandom

const val PORT = 47601

/** The QR code the relay shows and PC scans (protocol/fixtures/relay-code.txt). */
object RelayCode {
    fun format(name: String, tailscale: String, port: Int, fingerprint: String, secret: String): String =
        "pcrelay:1?n=${pct(name)}&t=$tailscale&p=$port&f=$fingerprint&s=$secret"

    /** Percent-encodes everything but the unreserved characters, with upper-case hex, as the agent's QR does. */
    fun pct(s: String): String = buildString {
        for (b in s.toByteArray()) {
            val c = b.toInt() and 0xFF
            if (c.toChar().isLetterOrDigit() && c < 0x80 || c.toChar() in "-._~") append(c.toChar())
            else append('%').append("%02X".format(c))
        }
    }
}

/** Wake-on-LAN: 6 x 0xFF, then the MAC 16 times, over UDP port 9. */
object Magic {
    fun packet(mac: String): ByteArray {
        require(isMac(mac)) { "bad MAC" }
        val m = ByteArray(6) { mac.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        return ByteArray(6) { 0xFF.toByte() } + ByteArray(16 * 6) { m[it % 6] }
    }

    fun isMac(mac: String) = mac.length == 12 && mac.all { it in '0'..'9' || it in 'a'..'f' }

    /** Three times to each address: a lost UDP packet is the usual reason a wake fails. */
    fun send(mac: String, addresses: List<String>) {
        val p = packet(mac)
        DatagramSocket().use { s ->
            s.broadcast = true
            repeat(3) {
                for (a in addresses.distinct()) runCatching { s.send(DatagramPacket(p, p.size, InetAddress.getByName(a), 9)) }
                Thread.sleep(40)
            }
        }
    }
}

/** What the relay needs to know about its own networks. */
object Networks {
    /** The relay's Tailscale address (100.64.0.0/10), or null when Tailscale is off. */
    fun tailscale(): String? = ipv4s().firstOrNull { isTailscale(it.first) }?.first

    /** Broadcast addresses of the home networks (not Tailscale), plus the limited broadcast. */
    fun broadcasts(): List<String> =
        ipv4s().filter { !isTailscale(it.first) }.mapNotNull { it.second } + "255.255.255.255"

    fun isTailscale(a: String): Boolean {
        val p = a.split('.').mapNotNull { it.toIntOrNull() }
        return p.size == 4 && p[0] == 100 && p[1] in 64..127
    }

    private fun ipv4s(): List<Pair<String, String?>> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }.flatMap { i ->
            i.interfaceAddresses.filter { it.address is Inet4Address }
                .map { it.address.hostAddress!! to it.broadcast?.hostAddress }
        }
    }.getOrDefault(emptyList())
}

/** Where the relay keeps its one paired phone. */
interface Keep {
    fun get(key: String): String?
    fun put(key: String, value: String?)
}

/**
 * Pairing and tokens. The relay's screen opens pairing with a fresh secret in the QR code; the phone sends the
 * secret back once and gets a token, of which the relay keeps only the SHA-256. Five wrong secrets close pairing.
 */
class Pairing(private val keep: Keep, private val random: SecureRandom = SecureRandom()) {
    private var secret: String? = null
    private var misses = 0

    @Synchronized fun open(): String = hex(ByteArray(16).also(random::nextBytes)).also { secret = it; misses = 0 }
    @Synchronized fun close() { secret = null }
    @Synchronized fun isOpen() = secret != null

    /** The token for a phone that sent the right secret, or null. */
    @Synchronized fun pair(given: String, name: String): String? {
        val s = secret ?: return null
        if (!MessageDigest.isEqual(s.toByteArray(), given.toByteArray())) {
            if (++misses >= 5) secret = null
            return null
        }
        secret = null
        val token = hex(ByteArray(32).also(random::nextBytes))
        keep.put("token", sha256(token))
        keep.put("phone", name.take(64))
        return token
    }

    fun allowed(token: String?): Boolean {
        val stored = keep.get("token") ?: return false
        return token != null && MessageDigest.isEqual(stored.toByteArray(), sha256(token).toByteArray())
    }

    fun phone(): String? = keep.get("phone")
    fun forget() { keep.put("token", null); keep.put("phone", null) }

    companion object {
        fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
        fun sha256(s: String) = hex(MessageDigest.getInstance("SHA-256").digest(s.toByteArray()))
    }
}

/** The smallest HTTP/1.1 the phone's HttpsURLConnection needs: one request per connection. */
object Http {
    data class Request(val method: String, val path: String, val headers: Map<String, String>, val body: String)

    private const val MAX_HEAD = 8 * 1024
    private const val MAX_BODY = 4 * 1024

    fun read(input: InputStream): Request? {
        val head = ByteArrayOutputStream()
        var last = 0
        while (true) {
            val b = input.read()
            if (b < 0) return null
            head.write(b)
            last = (last shl 8) or b
            if (last == 0x0D0A0D0A) break
            if (head.size() > MAX_HEAD) return null
        }
        val lines = head.toString(Charsets.ISO_8859_1.name()).split("\r\n").filter { it.isNotEmpty() }
        val first = lines.firstOrNull()?.split(' ') ?: return null
        if (first.size != 3 || !first[2].startsWith("HTTP/1.")) return null
        val headers = lines.drop(1).mapNotNull { l ->
            val c = l.indexOf(':')
            if (c <= 0) null else l.substring(0, c).trim().lowercase() to l.substring(c + 1).trim()
        }.toMap()
        val length = headers["content-length"]?.toIntOrNull() ?: 0
        if (length !in 0..MAX_BODY) return null
        val body = ByteArray(length)
        var got = 0
        while (got < length) {
            val n = input.read(body, got, length - got)
            if (n < 0) return null
            got += n
        }
        return Request(first[0], first[1], headers, String(body, Charsets.UTF_8))
    }

    fun write(out: OutputStream, status: Int, json: String?) {
        val reason = mapOf(200 to "OK", 204 to "No Content", 400 to "Bad Request", 401 to "Unauthorized",
            403 to "Forbidden", 404 to "Not Found", 500 to "Internal Server Error")[status] ?: "Error"
        val body = json?.toByteArray() ?: ByteArray(0)
        val head = buildString {
            append("HTTP/1.1 $status $reason\r\n")
            if (json != null) append("Content-Type: application/json\r\n")
            append("Content-Length: ${body.size}\r\nConnection: close\r\n\r\n")
        }
        out.write(head.toByteArray(Charsets.ISO_8859_1))
        out.write(body)
        out.flush()
    }
}

/**
 * The relay's API, in the agent's shape so PC's client serves both:
 * POST /v1/pair {secret, name} -> {token}; POST /v1/wake {mac, broadcast?} -> 204; GET /v1/relay -> {name, version}.
 */
class Api(
    private val pairing: Pairing,
    private val name: () -> String,
    private val version: String,
    private val wake: (mac: String, broadcast: String?) -> Unit,
) {
    fun handle(r: Http.Request): Pair<Int, String?> = runCatching { route(r) }
        .getOrElse { error(400, "bad_request", "The relay could not read that request") }

    private fun route(r: Http.Request): Pair<Int, String?> {
        val token = r.headers["authorization"]?.removePrefix("Bearer ")
        return when (r.method to r.path) {
            "POST" to "/v1/pair" -> {
                if (!pairing.isOpen()) return error(403, "pairing_closed", "Open PC Relay on the relay phone to pair")
                val j = JSONObject(r.body)
                val t = pairing.pair(j.getString("secret"), j.optString("name", "Phone"))
                    ?: return error(403, "bad_secret", "That code is old; scan the one on the relay now")
                200 to JSONObject().put("token", t).put("phoneId", "relay").toString()
            }
            "POST" to "/v1/wake" -> {
                if (!pairing.allowed(token)) return error(401, "not_paired", "This phone is not paired with the relay")
                val j = JSONObject(r.body)
                val mac = j.getString("mac")
                if (!Magic.isMac(mac)) return error(400, "bad_mac", "That is not a MAC address")
                val b = j.optString("broadcast", "").takeIf { isIpv4(it) }
                wake(mac, b)
                204 to null
            }
            "GET" to "/v1/relay" -> {
                if (!pairing.allowed(token)) return error(401, "not_paired", "This phone is not paired with the relay")
                200 to JSONObject().put("name", name()).put("version", version).toString()
            }
            else -> error(404, "not_found", "No such thing on the relay")
        }
    }

    private fun error(status: Int, code: String, message: String) =
        status to JSONObject().put("error", code).put("message", message).toString()

    companion object {
        fun isIpv4(s: String) = s.split('.').let { p -> p.size == 4 && p.all { it.isNotEmpty() && it.length <= 3 && it.toIntOrNull() in 0..255 } }
    }
}
