package ua.olex.pc

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

internal const val RELAY_PREFIX = "relay://"
internal fun Pair<String, Int>.route() = "$RELAY_PREFIX$first:$second"

internal fun Paired.target(address: String) = Json.obj("host" to address, "port" to port, "fingerprint" to fingerprint)

/** A route is only a selector. Resolve it against the current pairing on each connection. */
internal fun Store.tunnel(p: Paired, address: String): (() -> SSLSocket)? {
    if (!address.startsWith(RELAY_PREFIX)) return null
    return {
        val r = relay() ?: throw IOException("Relay forgotten")
        val endpoint = r.away().firstOrNull { it.route() == address && r.ready && paired()?.fingerprint == p.fingerprint }
            ?: throw IOException("Relay address changed")
        val token = relayToken() ?: throw IOException("Pair the relay again")
        controlSocket(endpoint, r.fingerprint, token, ClientKey.keystore(), p.fingerprint)
    }
}

internal fun Store.pc(p: Paired, address: String) =
    Agent(address, p.port, p.fingerprint, checkNotNull(token()), tunnel = tunnel(p, address))

internal fun Store.addresses(p: Paired, home: Boolean): List<Pair<String, Via>> {
    val out = mutableListOf<Pair<String, Via>>()
    if (home) {
        p.last?.takeIf { it != p.tailscale }?.let { out += it to Via.HOME }
        p.home?.let { out += it to Via.HOME }
    }
    p.tailscale?.let { out += it to Via.TAILSCALE }
    relay()?.takeIf { it.ready }?.away()?.forEach { out += it.route() to Via.RELAY }
    if (!home) p.last?.takeIf { it != p.tailscale }?.let { out += it to Via.HOME }
    return out.distinctBy { it.first }
}

/** Authenticate the relay first. The Windows token is only sent inside the second, PC-pinned TLS session. */
internal fun controlSocket(
    endpoint: Pair<String, Int>, relayPin: String, relayToken: String, key: ClientKey, pcPin: String,
): SSLSocket {
    val outer = PinnedTrust.factory(relayPin, key).createSocket() as SSLSocket
    try {
        val (host, port) = endpoint
        outer.tcpNoDelay = true
        outer.soTimeout = 8000
        outer.enabledProtocols = arrayOf("TLSv1.3")
        outer.connect(InetSocketAddress(host, port), 5000)
        outer.startHandshake()
        val request = "GET /v1/control HTTP/1.1\r\nHost: $host:$port\r\nAuthorization: Bearer $relayToken\r\n" +
            "Pc-Fingerprint: $pcPin\r\nConnection: Upgrade\r\nUpgrade: pc-control\r\nContent-Length: 0\r\n\r\n"
        outer.outputStream.apply { write(request.toByteArray()); flush() }
        val (status, headers) = InputLink.head(outer.inputStream)
        // An outer 401 must never revoke the Windows pairing.
        if (status != 101 || headers["upgrade"] != "pc-control") throw IOException("PC Relay refused control ($status)")
        outer.soTimeout = 75000
        val factory = PinnedTrust.factory(pcPin)
        val local = transport(outer)
        try {
            return factory.createSocket(local, "pc.invalid", PORT, true) as SSLSocket
        } catch (e: Exception) {
            local.close()
            throw e
        }
    } catch (e: Exception) {
        runCatching { outer.close() }
        throw e
    }
}

/**
 * Android TLS providers can use the file descriptor directly. Give inner TLS its own connected socket pair.
 * Close the listener before forwarding any bytes. Reject a competing local connection.
 */
internal fun transport(outer: Socket): Socket {
    val local = Socket()
    try {
        val peer = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            server.soTimeout = 2000
            local.connect(InetSocketAddress(server.inetAddress, server.localPort), 2000)
            local.tcpNoDelay = true
            server.accept()
        }
        if (peer.remoteSocketAddress != local.localSocketAddress) {
            peer.close()
            throw IOException("Wrong local peer")
        }
        peer.tcpNoDelay = true
        fun forward(from: Socket, to: Socket) = thread(name = "PC Relay", isDaemon = true) {
            try { from.getInputStream().copyTo(to.getOutputStream(), 16384) }
            catch (_: IOException) { }
            finally {
                runCatching { peer.close() }
                runCatching { outer.close() }
            }
        }
        forward(peer, outer)
        forward(outer, peer)
        return local
    } catch (e: Exception) {
        local.close()
        throw e
    }
}

/** The agent uses HTTP/1.1 with Content-Length, or an open response for events and audio. No redirects. */
internal class ControlConnection(path: String, private val tunnel: () -> SSLSocket) :
    HttpURLConnection(URL("https", "pc.invalid", PORT, path)) {
    private val request = ByteArrayOutputStream()
    @Volatile private var closed = false
    @Volatile private var socket: SSLSocket? = null
    private var body: InputStream? = null

    override fun usingProxy() = false
    override fun getOutputStream() = request
    override fun disconnect() {
        closed = true
        runCatching { socket?.close() }
    }

    override fun connect() {
        if (closed) throw IOException("Connection closed")
        if (connected) return
        val s = tunnel()
        socket = s
        try {
            if (closed) throw IOException("Connection closed")
            s.soTimeout = readTimeout
            s.startHandshake()
            val head = buildString {
                append("$requestMethod ${url.file} HTTP/1.1\r\nHost: pc.invalid\r\nConnection: close\r\n")
                for (name in listOf("Authorization", "Accept", "Content-Type")) {
                    getRequestProperty(name)?.let { append("$name: $it\r\n") }
                }
                append("Content-Length: ${request.size()}\r\n\r\n")
            }
            s.outputStream.apply { write(head.toByteArray()); request.writeTo(this); flush() }
            val input = s.inputStream.buffered()
            val (status, headers) = InputLink.head(input)
            val length = headers["content-length"]
            body = if (length == null && status == 200 && url.path in listOf("/v1/audio", "/v1/events")) input
            else {
                val size = length?.toIntOrNull() ?: throw IOException("Missing answer length")
                if (size !in 0..Agent.MAX_BODY) throw IOException("Invalid answer length")
                ByteArray(size).also { DataInputStream(input).readFully(it) }.inputStream()
            }
            responseCode = status
            connected = true
        } catch (e: Exception) {
            disconnect()
            throw e
        }
    }

    override fun getResponseCode(): Int { connect(); return responseCode }
    override fun getInputStream(): InputStream { connect(); return checkNotNull(body) }
    override fun getErrorStream() = if (responseCode >= 400) body else null
}

/**
 * Asks the relay to wake the PC from away: through the router's public endpoint, then Tailscale. Returns null when
 * one took it, or what to tell the owner.
 */
internal fun Store.wakeAway(relay: RelayPaired, p: Paired): String? {
    val ways = relay.away()
    if (ways.isEmpty()) return "Set the relay's address from outside in Settings"
    val key = runCatching { ClientKey.keystore() }.getOrElse { return "This phone's relay key is missing. Pair the relay again." }
    for ((host, port) in ways) {
        try {
            Agent(host, port, relay.fingerprint, relayToken(), key)
                .call("POST", "/v1/wake", Json.obj("mac" to p.mac, "broadcast" to p.broadcast), connectMs = 8000)
            return null
        } catch (e: AgentError) {
            return e.message
        } catch (_: Exception) {
        }
    }
    return "${relay.name} is not answering from outside. Check the router's port forward."
}
