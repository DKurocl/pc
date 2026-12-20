package ua.olex.pc

import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.net.Socket
import java.math.BigInteger
import java.security.Principal
import java.security.spec.ECGenParameterSpec
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.X509KeyManager
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

/**
 * Trusts exactly one certificate: the agent's, by the SHA-256 of its DER bytes from the pairing code. The agent's
 * certificate is self-signed on the PC, so no system CA can vouch for it; the pin is the whole check, and anything else
 * is refused.
 */
@android.annotation.SuppressLint("CustomX509TrustManager")
class PinnedTrust(private val fingerprint: String) : X509TrustManager {
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("No certificate")
        if (sha256(leaf.encoded) != fingerprint) throw CertificateException("This is not the paired PC")
    }
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = throw CertificateException("Not a server")
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    companion object {
        fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        fun factory(fingerprint: String, client: ClientKey? = null): SSLSocketFactory =
            SSLContext.getInstance("TLSv1.3").apply {
                init(client?.let { arrayOf<KeyManager>(it.manager()) }, arrayOf(PinnedTrust(fingerprint)), null)
            }.socketFactory
    }
}

/**
 * This phone's client certificate for the relay's mutual TLS: the relay pins its SHA-256 at pairing and refuses any
 * other in the handshake, so a stolen token alone wakes nothing.
 */
class ClientKey(private val key: PrivateKey, val certificate: X509Certificate) {
    val fingerprint: String get() = PinnedTrust.sha256(certificate.encoded)

    fun manager(): X509KeyManager = object : X509KeyManager {
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = ALIAS
        override fun getCertificateChain(alias: String?) = arrayOf(certificate)
        override fun getPrivateKey(alias: String?) = key
        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf(ALIAS)
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?) = null
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?) = null
    }

    companion object {
        private const val ALIAS = "relay-client"

        /** The key, made once in the Android Keystore (EC P-256, never leaves the phone's secure hardware). */
        fun keystore(): ClientKey {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (!ks.containsAlias(ALIAS)) {
                KeyPairGenerator.getInstance(android.security.keystore.KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
                    initialize(android.security.keystore.KeyGenParameterSpec.Builder(ALIAS, android.security.keystore.KeyProperties.PURPOSE_SIGN)
                        .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                        .setDigests(android.security.keystore.KeyProperties.DIGEST_NONE, android.security.keystore.KeyProperties.DIGEST_SHA256)
                        .setCertificateSubject(javax.security.auth.x500.X500Principal("CN=PC"))
                        .setCertificateSerialNumber(BigInteger.ONE)
                        .setCertificateNotBefore(java.util.Date(1_700_000_000_000))
                        .setCertificateNotAfter(java.util.Date(4_102_444_800_000))
                        .build())
                }.generateKeyPair()
            }
            return ClientKey(ks.getKey(ALIAS, null) as PrivateKey, ks.getCertificate(ALIAS) as X509Certificate)
        }
    }
}

/**
 * One PC Agent at one address. Every call blocks: run it off the main thread. The certificate is pinned, so the
 * host name does not matter (the agent is reached by address and its certificate names none).
 */
class Agent(val host: String, val port: Int, private val fingerprint: String, private val token: String?, client: ClientKey? = null,
    private val tunnel: (() -> javax.net.ssl.SSLSocket)? = null,
) {
    private val sockets = PinnedTrust.factory(fingerprint, client)
    // The pin is the check: the session's certificate must be the paired one, whatever name the address has.
    private val names = javax.net.ssl.HostnameVerifier { _, session ->
        runCatching { PinnedTrust.sha256(session.peerCertificates[0].encoded) == fingerprint }.getOrDefault(false)
    }

    private fun open(method: String, path: String, connectMs: Int, readMs: Int): HttpURLConnection {
        val connection = if (tunnel != null) ControlConnection(path, tunnel)
        else (URL("https", host, port, path).openConnection() as HttpsURLConnection).apply {
            sslSocketFactory = sockets
            hostnameVerifier = names
        }
        return connection.apply {
            requestMethod = method
            connectTimeout = connectMs
            readTimeout = readMs
            useCaches = false
            instanceFollowRedirects = false
            if (token != null) setRequestProperty("Authorization", "Bearer $token")
        }
    }

    /** Sends one request and returns the body of a 2xx answer, or throws [AgentError] or [IOException]. */
    fun call(method: String, path: String, body: String? = null, connectMs: Int = 3000, readMs: Int = 8000): ByteArray {
        val c = open(method, path, connectMs, readMs)
        try {
            if (body != null) {
                val bytes = body.toByteArray()
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.setFixedLengthStreamingMode(bytes.size)
                c.outputStream.use { it.write(bytes) }
            }
            val status = c.responseCode
            if (status in 200..299) return c.inputStream.use { it.readBytes(MAX_BODY) }
            val text = (c.errorStream?.use { String(it.readBytes(MAX_BODY)) }).orEmpty()
            throw Json.error(status, text)
        } finally {
            c.disconnect()
        }
    }

    fun wallpaper(jpeg: ByteArray) {
        require(jpeg.size in 1..WALLPAPER_MAX)
        val c = open("PUT", "/v1/display/wallpaper", 3000, 15000)
        try {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "image/jpeg")
            c.setFixedLengthStreamingMode(jpeg.size)
            c.outputStream.use { it.write(jpeg) }
            val status = c.responseCode
            if (status != 204) throw Json.error(status, (c.errorStream?.use { String(it.readBytes(MAX_BODY)) }).orEmpty())
        } finally {
            c.disconnect()
        }
    }

    fun state(connectMs: Int = 3000): PcState = Json.state(String(call("GET", "/v1/state", connectMs = connectMs)))

    fun pair(secret: String, name: String): String =
        Json.pairToken(String(call("POST", "/v1/pair", Json.obj("secret" to secret, "name" to name))))

    fun audio(mute: Boolean) = open("GET", if (mute) "/v1/audio?mute=1" else "/v1/audio", 3000, 6000)
    fun unpair() { call("DELETE", "/v1/pair") }
    fun power(a: PowerAction) { call("POST", "/v1/power", Json.obj("action" to a.wire)) }
    fun awake(minutes: Int) { call("PUT", "/v1/power/awake", Json.obj("minutes" to minutes)) }
    fun plan(id: String) { call("PUT", "/v1/power/plan", Json.obj("id" to id)) }
    fun foreground(): Foreground = Json.foreground(String(call("GET", "/v1/foreground")))
    fun inputOnce(inputs: List<Input>) { call("POST", "/v1/input/once", Json.inputOnce(inputs)) }
    fun keyboard(): KeyboardState = Json.keyboard(String(call("GET", "/v1/keyboard")))
    fun layout(id: String) { call("PUT", "/v1/keyboard/layout", Json.obj("id" to id)) }
    fun history(): PowerHistory = Json.history(String(call("GET", "/v1/power/history", readMs = 15_000)))
    fun wakeDevice(name: String, armed: Boolean) { call("PUT", "/v1/power/wake-device", Json.obj("name" to name, "armed" to armed)) }
    fun schedule(rules: List<PowerRule>) { call("PUT", "/v1/power/schedule", Json.schedule(rules)) }
    fun quiet(q: Quiet?) { if (q == null) call("DELETE", "/v1/power/quiet") else call("PUT", "/v1/power/quiet", Json.quiet(q)) }
    fun setTimer(a: TimerAction, dueUnix: Long) { call("PUT", "/v1/timer", Json.obj("action" to a.wire, "dueUnix" to dueUnix)) }
    fun cancelTimer() { call("DELETE", "/v1/timer") }
    fun extendTimer(minutes: Int) { call("POST", "/v1/timer/extend", Json.obj("minutes" to minutes)) }
    fun output(id: String) { call("PUT", "/v1/sound/output", Json.obj("id" to id)) }
    fun volume(v: Int) { call("PUT", "/v1/sound/volume", Json.obj("volume" to v.coerceIn(0, 100))) }
    fun seek(session: String, ms: Long) { call("POST", "/v1/media", Json.obj("action" to "seek", "session" to session, "positionMs" to ms.coerceAtLeast(0))) }
    fun mediaSleep(minutes: Int?) { if (minutes == null) call("DELETE", "/v1/media/sleep") else call("PUT", "/v1/media/sleep", Json.obj("minutes" to minutes)) }
    fun nightSchedule(time: NightSchedule?) {
        call(if (time == null) "DELETE" else "PUT", "/v1/display/night-schedule", time?.json())
    }
    fun nightLimit(l: NightLimit?) { if (l == null) call("DELETE", "/v1/sound/night-limit") else call("PUT", "/v1/sound/night-limit", l.json()) }
    fun mic(volume: Int?, muted: Boolean?) { call("PUT", "/v1/sound/mic", Json.obj("volume" to volume?.coerceIn(0, 100), "muted" to muted)) }
    fun micInput(id: String) { call("PUT", "/v1/sound/mic/input", Json.obj("id" to id)) }
    fun message(text: String) { call("POST", "/v1/message", Json.obj("text" to text)) }
    /** Waits while the PC makes the speech, which takes a moment for a long text. */
    fun say(text: String) { call("POST", "/v1/say", Json.obj("text" to text), readMs = 15_000) }
    fun addReminder(text: String, atUnix: Long, countdown: Boolean) {
        call("POST", "/v1/reminders", Json.obj("text" to text, "atUnix" to atUnix, "countdown" to countdown))
    }
    fun removeReminder(id: String) { call("DELETE", "/v1/reminders?id=" + java.net.URLEncoder.encode(id, "UTF-8")) }
    fun mute(m: Boolean) { call("PUT", "/v1/sound/mute", Json.obj("muted" to m)) }
    fun media(a: MediaAction, session: String?) { call("POST", "/v1/media", Json.obj("action" to a.wire, "session" to session)) }
    fun screen(on: Boolean) { call("PUT", "/v1/display/screen", Json.obj("on" to on)) }
    fun hdr(on: Boolean) { call("PUT", "/v1/display/hdr", Json.obj("on" to on)) }
    fun refresh(hz: Int) { call("PUT", "/v1/display/refresh", Json.obj("hz" to hz)) }
    fun nightLight(on: Boolean) { call("PUT", "/v1/display/nightlight", Json.obj("on" to on)) }
    fun appVolume(id: String, volume: Int?, muted: Boolean?) {
        call("PUT", "/v1/sound/app", Json.obj("id" to id, "volume" to volume?.coerceIn(0, 100), "muted" to muted))
    }
    fun launchChoices(): LaunchChoices = Json.launchChoices(String(call("GET", "/v1/launch/choices", readMs = 15_000)))
    fun addLaunch(kind: LaunchKind, name: String, target: String) {
        call("POST", "/v1/launch", Json.obj("kind" to kind.wire, "name" to name, "target" to target))
    }
    fun removeLaunch(id: String) { call("POST", "/v1/launch/remove", Json.obj("id" to id)) }
    fun runLaunch(id: String) { call("POST", "/v1/launch/run", Json.obj("id" to id)) }
    fun info(): PcInfo = Json.info(String(call("GET", "/v1/info", readMs = 15_000)))
    fun relaySeen(name: String, seenUnix: Long) { call("PUT", "/v1/relay", Json.obj("name" to name, "seenUnix" to seenUnix)) }
    fun relayForgotten() { call("DELETE", "/v1/relay") }
    fun storeLogon(password: String) { call("PUT", "/v1/logon", Json.obj("password" to password), readMs = 15_000) }
    fun forgetLogon() { call("DELETE", "/v1/logon") }
    fun logonAuto(on: Boolean) { call("PUT", "/v1/logon/auto", Json.obj("on" to on)) }
    /** Waits for Windows' answer, which the agent waits up to 20 s for. */
    fun signIn(lock: Boolean) { call("POST", "/v1/logon/go", Json.obj("lock" to lock), readMs = 25_000) }
    fun art(session: String): ByteArray = call("GET", "/v1/media/art?session=" + java.net.URLEncoder.encode(session, "UTF-8").replace("+", "%20"))

    /**
     * Reads `/v1/events` until it ends or [stopped] says so, handing each state to [onState]. The agent sends a
     * comment line every 25 s, so a silent minute means the PC is gone.
     */
    fun events(stopped: () -> Boolean, onOpen: (HttpURLConnection) -> Unit, onState: (PcState) -> Unit) {
        val c = open("GET", "/v1/events", 3000, 60_000)
        c.setRequestProperty("Accept", "text/event-stream")
        try {
            val status = c.responseCode
            if (status != 200) throw Json.error(status, (c.errorStream?.use { String(it.readBytes(MAX_BODY)) }).orEmpty())
            onOpen(c)
            BufferedReader(InputStreamReader(c.inputStream, Charsets.UTF_8)).use { r ->
                while (!stopped()) {
                    val line = r.readLine() ?: break
                    if (line.startsWith("data: ")) onState(Json.state(line.substring(6)))
                }
            }
        } finally {
            c.disconnect()
        }
    }

    companion object {
        const val MAX_BODY = 4 * 1024 * 1024
    }
}

private fun java.io.InputStream.readBytes(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    while (true) {
        val n = read(buf)
        if (n < 0) break
        out.write(buf, 0, n)
        if (out.size() > limit) throw IOException("The answer is too large")
    }
    return out.toByteArray()
}

/** Wake-on-LAN (SPEC.md 1.1): 6 x 0xFF, then the MAC 16 times, over UDP port 9. */
object WakeOnLan {
    fun packet(mac: String): ByteArray {
        require(mac.length == 12 && mac.all { it in '0'..'9' || it in 'a'..'f' }) { "bad MAC" }
        val m = ByteArray(6) { mac.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        return ByteArray(6) { 0xFF.toByte() } + ByteArray(16 * 6) { m[it % 6] }
    }

    /** Sends the packet three times to each address; a lost UDP packet is the usual reason a wake fails. */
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
