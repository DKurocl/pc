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
import java.net.Socket
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.security.SecureRandom

const val PORT = 47601

/**
 * The QR code the relay shows and PC scans (protocol/fixtures/relay-code.txt): its name, its home address (pairing
 * happens there), the port, the public endpoint the owner forwarded on the router and the Tailscale address (each
 * only when there is one), the certificate's SHA-256 and the pairing secret.
 */
object RelayCode {
    fun format(name: String, lan: String, port: Int, public: String?, tailscale: String?, fingerprint: String, secret: String): String =
        "pcrelay:2?n=${pct(name)}&l=$lan&p=$port" + (public?.let { "&e=${pct(it)}" } ?: "") +
            (tailscale?.let { "&t=$it" } ?: "") + "&f=$fingerprint&s=$secret"

    /** Percent-encodes everything but the unreserved characters, with upper-case hex, as the agent's QR does. */
    fun pct(s: String): String = buildString {
        for (b in s.toByteArray()) {
            val c = b.toInt() and 0xFF
            if (c.toChar().isLetterOrDigit() && c < 0x80 || c.toChar() in "-._~") append(c.toChar())
            else append('%').append("%02X".format(c))
        }
    }
}

/** A public endpoint, `host:port`: the router's address (IPv4 or a name) and the port it forwards to the relay. */
object Endpoint {
    fun parse(s: String): Pair<String, Int>? {
        val c = s.trim().lastIndexOf(':')
        if (c <= 0) return null
        val host = s.trim().substring(0, c).lowercase()
        val port = s.trim().substring(c + 1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val name = host.length <= 253 && host.split('.').all { l ->
            l.isNotEmpty() && l.length <= 63 && l.all { it in 'a'..'z' || it in '0'..'9' || it == '-' } && !l.startsWith('-') && !l.endsWith('-')
        }
        return if (Api.isIpv4(host) || name && host.any { it in 'a'..'z' }) host to port else null
    }

    fun format(s: String): String? = parse(s)?.let { "${it.first}:${it.second}" }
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

    /** The relay's address on the home network, where PC pairs with it. */
    fun lan(): String? = ipv4s().firstOrNull { isPrivate(it.first) }?.first

    /** Broadcast addresses of the home networks (not Tailscale), plus the limited broadcast. */
    fun broadcasts(): List<String> =
        ipv4s().filter { !isTailscale(it.first) }.mapNotNull { it.second } + "255.255.255.255"

    fun isTailscale(a: String): Boolean {
        val p = a.split('.').mapNotNull { it.toIntOrNull() }
        return p.size == 4 && p[0] == 100 && p[1] in 64..127
    }

    /** A home network address (RFC 1918). */
    fun isPrivate(a: String): Boolean {
        val p = a.split('.').mapNotNull { it.toIntOrNull() }
        return p.size == 4 && (p[0] == 10 || p[0] == 172 && p[1] in 16..31 || p[0] == 192 && p[1] == 168)
    }

    /**
     * Whether a connection comes from the home network or this phone itself: RFC 1918, link-local and loopback, and
     * their IPv6 kinds. A connection through the router's port forward keeps its public source, so it is not local.
     */
    fun isLocal(a: InetAddress): Boolean {
        if (a.isLoopbackAddress || a.isLinkLocalAddress || a.isSiteLocalAddress) return true
        val b = a.address
        return b.size == 16 && (b[0].toInt() and 0xfe) == 0xfc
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
 * secret back once, over a TLS session in which it showed its own client certificate, and gets a token. The relay
 * keeps the SHA-256 of the token and pins the SHA-256 of that certificate. Five wrong secrets close pairing.
 */
class Pairing(private val keep: Keep, private val random: SecureRandom = SecureRandom()) {
    private var secret: String? = null
    private var misses = 0

    @Synchronized fun open(): String = hex(ByteArray(16).also(random::nextBytes)).also { secret = it; misses = 0 }
    @Synchronized fun close() { secret = null }
    @Synchronized fun isOpen() = secret != null

    /** The token for a phone that sent the right secret, or null; [client] is its certificate's SHA-256. */
    @Synchronized fun pair(given: String, name: String, client: String): String? {
        val s = secret ?: return null
        if (!MessageDigest.isEqual(s.toByteArray(), given.toByteArray())) {
            if (++misses >= 5) secret = null
            return null
        }
        secret = null
        val token = hex(ByteArray(32).also(random::nextBytes))
        clearTarget()
        keep.put("token", sha256(token))
        keep.put("phone", name.take(64))
        keep.put("client", client)
        return token
    }

    /** The paired phone's client certificate (SHA-256), the only one the relay's TLS accepts outside pairing. */
    fun client(): String? = keep.get("client")

    fun allowed(token: String?): Boolean {
        val stored = keep.get("token") ?: return false
        return token != null && MessageDigest.isEqual(stored.toByteArray(), sha256(token).toByteArray())
    }

    fun phone(): String? = keep.get("phone")
    @Synchronized fun forget() {
        clearTarget()
        keep.put("token", null); keep.put("phone", null); keep.put("client", null)
    }

    private val active = mutableSetOf<Socket>()
    private fun clearTarget() {
        keep.put("target", null)
        active.forEach { runCatching { it.close() } }
        active.clear()
    }

    @Synchronized fun setTarget(value: Target) {
        if (target() != value) {
            clearTarget()
            keep.put("target", value.encode())
        }
    }
    @Synchronized fun target(): Target? = keep.get("target")?.let(Target::parse)
    @Synchronized fun attach(target: Target, peer: Socket): Boolean =
        target == target() && active.add(peer)
    @Synchronized fun detach(peer: Socket) { active.remove(peer) }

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
 * POST /v1/pair {secret, name} -> {token}; POST /v1/wake {mac, broadcast?} -> 204; GET /v1/relay -> {name, version};
 * POST /v1/up {host, port} -> {up} (protocol/fixtures/relay-up.json): whether the PC answers at home, so PC away from
 * home can tell that a Wake worked. The control stream only forwards to the PC selected at home.
 * [handle] is told where the connection came from and which client certificate it showed.
 */
class Api(
    private val pairing: Pairing,
    private val name: () -> String,
    private val version: String,
    private val wake: (mac: String, broadcast: String?) -> Unit,
    private val answers: (host: String, port: Int) -> Boolean = ::answers,
) {
    fun handle(r: Http.Request, local: Boolean, client: String?): Pair<Int, String?> = runCatching { route(r, local, client) }
        .getOrElse { error(400, "bad_request", "The relay could not read that request") }

    private fun route(r: Http.Request, local: Boolean, client: String?): Pair<Int, String?> {
        val token = r.headers["authorization"]?.removePrefix("Bearer ")
        if (!local && (r.method to r.path) !in OUTSIDE) return error(403, "home_only", "This request needs home Wi-Fi")
        val paired = pairing.allowed(token) && client != null && client == pairing.client()
        return when (r.method to r.path) {
            "POST" to "/v1/pair" -> {
                if (!pairing.isOpen()) return error(403, "pairing_closed", "Open PC Relay on the relay phone to pair")
                if (client == null) return error(403, "no_certificate", "Pair from PC, which shows its own certificate")
                val j = JSONObject(r.body)
                val t = pairing.pair(j.getString("secret"), j.optString("name", "Phone"), client)
                    ?: return error(403, "bad_secret", "That code is old; scan the one on the relay now")
                200 to JSONObject().put("token", t).put("phoneId", "relay").toString()
            }
            "PUT" to "/v1/control/target" -> synchronized(pairing) {
                if (!paired || !authorized(r, client)) return error(401, "not_paired", "Pair the relay again")
                val target = Target.parse(r.body) ?: return error(400, "bad_target", "Choose the paired PC at home")
                pairing.setTarget(target)
                204 to null
            }
            "GET" to "/v1/control" -> {
                if (!paired) return error(401, "not_paired", "Pair the relay again")
                if (r.headers["upgrade"] != "pc-control" || r.body.isNotEmpty())
                    return error(400, "bad_request", "Expected a control stream")
                if (target(r, client) == null) return error(409, "setup", "Open PC once at home with the PC awake")
                101 to null
            }
            "POST" to "/v1/wake" -> {
                if (!paired) return error(401, "not_paired", "This phone is not paired with the relay")
                val j = JSONObject(r.body)
                val mac = j.getString("mac")
                if (!Magic.isMac(mac)) return error(400, "bad_mac", "That is not a MAC address")
                val b = j.optString("broadcast", "").takeIf { isIpv4(it) }
                wake(mac, b)
                204 to null
            }
            "POST" to "/v1/up" -> {
                if (!paired) return error(401, "not_paired", "This phone is not paired with the relay")
                val j = JSONObject(r.body)
                val host = j.getString("host")
                val port = j.getInt("port")
                // Only an address on the home network: the relay is no door to anywhere else.
                if (!isIpv4(host) || !Networks.isPrivate(host) || port !in 1..65535) return error(400, "bad_address", "That is not a home address")
                200 to JSONObject().put("up", answers(host, port)).toString()
            }
            "GET" to "/v1/relay" -> {
                if (!paired) return error(401, "not_paired", "This phone is not paired with the relay")
                200 to JSONObject().put("name", name()).put("version", version).toString()
            }
            else -> error(404, "not_found", "No such thing on the relay")
        }
    }

    private fun authorized(r: Http.Request, client: String?) =
        client != null && client == pairing.client() && pairing.allowed(r.headers["authorization"]?.removePrefix("Bearer "))

    private fun target(r: Http.Request, client: String?) = synchronized(pairing) {
        pairing.target()?.takeIf { authorized(r, client) && it.fingerprint == r.headers["pc-fingerprint"] }
    }

    /** After the upgrade only the phone and Windows can read the inner TLS stream. */
    fun control(r: Http.Request, client: String?, phone: Socket, connect: (Target) -> Socket = Target::connect) {
        val target = target(r, client) ?: return
        val pc = try { connect(target) } catch (_: java.io.IOException) {
            Http.write(phone.getOutputStream(), 503, null)
            return
        }
        pc.use {
            synchronized(pairing) {
                if (!authorized(r, client) || !pairing.attach(target, pc)) return
            }
            try {
                phone.tcpNoDelay = true
                pc.tcpNoDelay = true
                pc.soTimeout = 75000
                // The PC sends keepalives even while the phone only reads events or audio.
                phone.soTimeout = 0
                phone.getOutputStream().apply {
                    write("HTTP/1.1 101 Switching Protocols\r\nConnection: Upgrade\r\nUpgrade: pc-control\r\n\r\n".toByteArray())
                    flush()
                }
                val up = kotlin.concurrent.thread(name = "PC control", isDaemon = true) {
                    try { phone.getInputStream().copyTo(pc.getOutputStream(), 16384) }
                    catch (_: java.io.IOException) { }
                    finally { runCatching { pc.close() } }
                }
                try { pc.getInputStream().copyTo(phone.getOutputStream(), 16384) }
                finally {
                    runCatching { phone.close() }
                    up.join(1000)
                }
            } finally { pairing.detach(pc) }
        }
    }

    private fun error(status: Int, code: String, message: String) =
        status to JSONObject().put("error", code).put("message", message).toString()

    companion object {
        private val OUTSIDE = setOf("GET" to "/v1/control", "POST" to "/v1/wake", "POST" to "/v1/up")

        /** Whether something takes a TCP connection at host:port within 1.5 s. */
        fun answers(host: String, port: Int): Boolean = runCatching {
            java.net.Socket().use { it.connect(java.net.InetSocketAddress(host, port), 1500) }
            true
        }.getOrDefault(false)

        fun isIpv4(s: String) = s.split('.').let { p -> p.size == 4 && p.all { it.isNotEmpty() && it.length <= 3 && it.toIntOrNull() in 0..255 } }
    }
}

/**
 * Decides in the TLS handshake which client certificates get through: the paired phone's, and while the relay's
 * screen shows the pairing code, any from the home network (pairing then pins it). Everything else fails the
 * handshake, so nothing from outside without the paired phone's key ever reaches HTTP. A pin on a self-signed
 * certificate is the whole check, as no CA could vouch for the phone's Keystore key.
 */
@android.annotation.SuppressLint("CustomX509TrustManager")
class ClientTrust(private val pairing: Pairing) : javax.net.ssl.X509ExtendedTrustManager() {
    fun allows(chain: Array<out java.security.cert.X509Certificate>?, from: InetAddress?): Boolean {
        val leaf = chain?.firstOrNull() ?: return false
        val sha = Pairing.hex(MessageDigest.getInstance("SHA-256").digest(leaf.encoded))
        val pinned = pairing.client()
        if (pinned != null && MessageDigest.isEqual(pinned.toByteArray(), sha.toByteArray())) return true
        return pairing.isOpen() && from != null && Networks.isLocal(from)
    }

    private fun check(chain: Array<out java.security.cert.X509Certificate>?, from: InetAddress?) {
        if (!allows(chain, from)) throw java.security.cert.CertificateException("Not the paired phone")
    }

    override fun checkClientTrusted(chain: Array<out java.security.cert.X509Certificate>?, authType: String?, socket: java.net.Socket?) =
        check(chain, socket?.inetAddress)
    override fun checkClientTrusted(chain: Array<out java.security.cert.X509Certificate>?, authType: String?, engine: javax.net.ssl.SSLEngine?) =
        check(chain, null)
    override fun checkClientTrusted(chain: Array<out java.security.cert.X509Certificate>?, authType: String?) = check(chain, null)
    override fun checkServerTrusted(chain: Array<out java.security.cert.X509Certificate>?, authType: String?, socket: java.net.Socket?) =
        throw java.security.cert.CertificateException("The relay is a server")
    override fun checkServerTrusted(chain: Array<out java.security.cert.X509Certificate>?, authType: String?, engine: javax.net.ssl.SSLEngine?) =
        throw java.security.cert.CertificateException("The relay is a server")
    override fun checkServerTrusted(chain: Array<out java.security.cert.X509Certificate>?, authType: String?) =
        throw java.security.cert.CertificateException("The relay is a server")
    override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> = emptyArray()
}

/**
 * Keeps scanners off: an address outside the home network that fails [LIMIT] handshakes or requests is dropped for
 * an hour. Kept in memory only; home addresses are never dropped, so a mistyped pairing cannot lock the owner out.
 */
class Guard(private val clock: () -> Long = System::currentTimeMillis) {
    private val misses = HashMap<String, Int>()
    private val banned = HashMap<String, Long>()

    @Synchronized fun allowed(a: InetAddress): Boolean {
        val until = banned[a.hostAddress] ?: return true
        if (clock() < until) return false
        banned.remove(a.hostAddress)
        return true
    }

    @Synchronized fun failed(a: InetAddress) {
        if (Networks.isLocal(a)) return
        val key = a.hostAddress ?: return
        // Bounded: a flood of new addresses empties the counts rather than the phone's memory.
        if (misses.size > MAX_TRACKED) misses.clear()
        if (banned.size > MAX_TRACKED) banned.entries.removeIf { it.value <= clock() }
        val n = (misses[key] ?: 0) + 1
        if (n >= LIMIT) { misses.remove(key); banned[key] = clock() + BAN_MS } else misses[key] = n
    }

    @Synchronized fun succeeded(a: InetAddress) { misses.remove(a.hostAddress) }

    companion object {
        const val LIMIT = 5
        const val BAN_MS = 3_600_000L
        const val MAX_TRACKED = 4096
    }
}

/**
 * Serves one [SSLServerSocket]: TLS 1.3 with a client certificate required, at most [MAX_OPEN] connections at once,
 * 5 s to finish the handshake and the request, and a [Guard] that drops an outside address after repeated failures.
 */
class Listener(private val server: javax.net.ssl.SSLServerSocket, private val api: Api, private val guard: Guard) {
    private val open = java.util.concurrent.Semaphore(MAX_OPEN)
    private val clients = java.util.concurrent.ConcurrentHashMap.newKeySet<Socket>()
    private val workers = java.util.concurrent.Executors.newCachedThreadPool()

    fun run() {
        server.enabledProtocols = arrayOf("TLSv1.3")
        server.needClientAuth = true
        while (!server.isClosed) {
            val c = runCatching { server.accept() as javax.net.ssl.SSLSocket }.getOrNull() ?: continue
            val from = c.inetAddress
            if (!guard.allowed(from) || !open.tryAcquire()) { runCatching { c.close() }; continue }
            clients.add(c)
            workers.execute {
                try { serve(c, from) } finally { clients.remove(c); open.release() }
            }
        }
        clients.forEach { runCatching { it.close() } }
        workers.shutdownNow()
    }

    private fun serve(c: javax.net.ssl.SSLSocket, from: InetAddress) = runCatching {
        c.use {
            it.soTimeout = TIMEOUT_MS
            try {
                it.startHandshake()
            } catch (e: java.io.IOException) {
                guard.failed(from)
                return@use
            }
            val leaf = runCatching { it.session.peerCertificates.firstOrNull() }.getOrNull()
            val client = leaf?.let { l -> Pairing.hex(MessageDigest.getInstance("SHA-256").digest(l.encoded)) }
            val r = Http.read(it.getInputStream()) ?: run { guard.failed(from); return@use }
            val (status, body) = api.handle(r, Networks.isLocal(from), client)
            if (status >= 400 && status != 409) guard.failed(from) else guard.succeeded(from)
            if (status == 101) api.control(r, client, it)
            else Http.write(it.getOutputStream(), status, body)
        }
    }

    companion object {
        const val MAX_OPEN = 8
        const val TIMEOUT_MS = 5_000
    }
}
