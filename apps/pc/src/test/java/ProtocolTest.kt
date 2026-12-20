package ua.olex.pc

import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The phone against protocol/fixtures, the same files the agent's Rust tests read, so the two sides cannot drift apart. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProtocolTest {
    private fun fixture(name: String) = File("../../protocol/fixtures/$name").readText()

    @Test fun keyboardMatchesFixture() {
        val k = Json.keyboard(fixture("keyboard.json"))
        assertEquals(KeyboardState(false, true, "0000000004090409", listOf(KeyboardLayout("0000000004090409", "English (United States)"),
            KeyboardLayout("fffffffff0c00422", "Ukrainian (Ukraine)"))), k)
        assertEquals(JSONObject(fixture("keyboard-layout.json")).toString(), JSONObject(Json.obj("id" to "fffffffff0c00422")).toString())
    }

    @Test fun historyMatchesFixture() {
        val h = Json.history(fixture("power-history.json"))
        assertEquals(listOf(EventKind.WAKE, EventKind.SLEEP, EventKind.BOOT), h.events.map { it.kind })
        assertEquals(By.PHONE, h.events[1].by)
        assertEquals("Realtek PCIe 2.5GbE Family Controller", h.events[0].source)
        assertEquals(listOf(AwakeHolder("display", "chrome.exe", "Video Wake Lock")), h.holders)
        assertEquals(listOf(WakeDevice("Realtek PCIe 2.5GbE Family Controller", armed = true, network = true),
            WakeDevice("HID Keyboard Device", armed = false, network = false)), h.wakeDevices)
        assertEquals("""{"name":"HID Keyboard Device","armed":true}""", Json.obj("name" to "HID Keyboard Device", "armed" to true))
    }

    @Test fun powerMatchesFixtures() {
        val p = Json.state(fixture("state.json")).power
        assertEquals(1766003600L, p.awakeUntil)
        assertEquals(listOf("Balanced", "High performance"), p.plans.map { it.name })
        assertEquals("381b4222-f694-41f0-9685-ff5bb260df2e", p.plan)
        assertEquals(JSONObject(fixture("power-awake.json")).toString(), JSONObject(Json.obj("minutes" to 60)).toString())
        assertEquals(JSONObject(fixture("power-plan.json")).toString(), JSONObject(Json.obj("id" to "8c5e7fda-e8bf-4a96-9a85-a6e23a8c635c")).toString())
        assertEquals(PowerState(null, emptyList(), null), Json.state(fixture("state-asleep-helper.json")).power)
        assertEquals(listOf(PowerRule(At(23, 30, (1..5).toSet()), TimerAction.SLEEP), PowerRule(At(2, 0, setOf(7)), TimerAction.SHUTDOWN)), p.schedule)
        assertEquals(Quiet(TimerAction.SLEEP, downloads = true, work = false, idleMinutes = 30), p.quiet)
        assertEquals(JSONObject(fixture("power-schedule.json")).toString(), JSONObject(Json.schedule(p.schedule)).toString())
        assertEquals(JSONObject(fixture("power-quiet.json")).toString(), JSONObject(Json.quiet(p.quiet!!)).toString())
        assertEquals("Sleeps when downloads finish and nobody has used it for 30 min", p.quiet!!.line())
        assertEquals("Sleep at 23:30 and 1 more", scheduleLine(p.schedule))
        assertEquals(listOf("signout", "switchuser", "firmware"), listOf(PowerAction.SIGN_OUT, PowerAction.SWITCH_USER, PowerAction.FIRMWARE).map { it.wire })
    }

    @Test fun stateMatchesFixture() {
        val s = Json.state(fixture("state.json"))
        assertEquals("DESKTOP 7800X3D", s.name)
        assertEquals("1.0.0", s.version)
        assertTrue(s.signedIn)
        assertFalse(s.wake.ready)
        assertEquals(listOf("Wake on Magic Packet is off"), s.wake.missing)
        assertEquals("60cf8476588f", s.wake.mac)
        assertEquals("192.168.31.255", s.wake.broadcast)
        assertEquals(Addresses("192.168.31.166", null, 47600), s.addresses)
        assertEquals(Timer(TimerAction.SHUTDOWN, 1766180400), s.timer)
        val sound = s.sound!!
        assertEquals(3, sound.outputs.size)
        assertEquals("Speakers (Razer Barracuda X 2.4)", sound.outputs.single { it.isDefault }.name)
        assertEquals(42, sound.volume)
        assertFalse(sound.muted)
        val media = s.media!!
        assertEquals("Spotify.exe", media.current)
        assertEquals(Session("Spotify.exe", "Spotify", "Windowlicker", "Aphex Twin", true, true, true, true, "3f2a9c1d", 95_000L, 366_000L, 1766179800000L, true), media.sessions[0])
        assertNull(media.sessions[1].art)
        assertFalse(media.sessions[1].canNext)
        assertEquals(Display("Odyssey G5", true, false, 2560, 1440, 165, listOf(59, 60, 75, 100, 120, 165), true), s.display)
        val apps = s.sound!!.apps
        assertEquals(listOf("system", "Spotify", "Google Chrome"), listOf(apps[0].id, apps[1].name, apps[2].name))
        assertEquals(AppVolume("c:\\users\\owner\\appdata\\roaming\\spotify\\spotify.exe", "Spotify", 80, false), apps[1])
        assertTrue(apps[2].muted)
        assertEquals(listOf(LaunchKind.STEAM, LaunchKind.APP, LaunchKind.LINK), s.launch.map { it.kind })
        assertEquals(LaunchItem("a1b2c3d4e5f6", LaunchKind.STEAM, "Dota 2", "570"), s.launch[0])
        assertTrue(s.launch[1].target.endsWith("\\Discord Inc\\Discord.lnk"))
    }

    @Test fun monitorMatchesFixture() {
        val m = Json.state(fixture("state.json")).monitor!!
        assertEquals(9, m.cpuLoad)
        assertEquals(33993494528L, m.memoryTotal)
        assertEquals(Gpu("NVIDIA GeForce RTX 3070 Ti", 100, 71, 2478714880L, 8589934592L), m.gpu)
        assertEquals(listOf("C:", "D:", "E:"), m.disks.map { it.name })
        assertEquals(Disk("C:", "XOS", 335932235776L, 498912456704L), m.disks[0])
        assertEquals(5564L, m.netDown)
        assertEquals(13672L, m.uptime)
        assertEquals(listOf(Battery("WH-1000XM4", 70)), m.batteries)
        val alone = Json.state(fixture("state.json").replace("\"monitor\":", "\"old\":"))
        assertNull(alone.monitor)
        val i = Json.info(fixture("info.json"))
        assertEquals(PcInfo("AMD Ryzen 7 7800X3D 8-Core Processor", "NVIDIA GeForce RTX 3070 Ti", "ASUSTeK COMPUTER INC. ROG STRIX B850-F GAMING WIFI",
            34359738368L, "Windows 11 25H2, build 26200.9974", "1.4.0"), i)
        assertEquals("32.0 GB", bytes(34359738368L))
        assertEquals("465 GB", bytes(498912456704L))
        assertEquals("45 kbit/s", bits(5564))
        assertEquals("13.4 of 31.7 GB", share(14362431488L, 33993494528L))
        assertEquals("3 h 47 min", uptime(13672))
    }

    @Test fun launchChoicesMatchFixture() {
        val c = Json.launchChoices(fixture("launch-choices.json"))
        assertEquals(listOf("Discord", "Notepad", "OBS Studio"), c.apps.map { it.name })
        assertEquals(LaunchChoice("Batman\u2122: Arkham Knight", "208650"), c.games[0])
    }

    @Test fun nobodySignedIn() {
        val s = Json.state(fixture("state-asleep-helper.json"))
        assertFalse(s.signedIn)
        assertNull(s.sound)
        assertNull(s.media)
        assertNull(s.display)
        assertTrue(s.launch.isEmpty())
        assertNull(s.monitor)
    }

    @Test fun errorsReadTheAgentsWords() {
        val e = Json.error(503, fixture("error.json"))
        assertEquals("not_signed_in", e.code)
        assertEquals("Sign in on the PC", e.message)
        assertEquals("http_502", Json.error(502, "<html>").code)
    }

    @Test fun requestsMatchFixtures() {
        fun same(fixtureName: String, ours: String) {
            val a = JSONObject(fixture(fixtureName)); val b = JSONObject(ours)
            assertEquals(a.keys().asSequence().toSet(), b.keys().asSequence().toSet())
            for (k in a.keys()) assertEquals(a.get(k).toString(), b.get(k).toString())
        }
        same("timer-request.json", Json.obj("action" to TimerAction.SLEEP.wire, "dueUnix" to 1766180400L))
        same("media-request.json", Json.obj("action" to MediaAction.PLAY_PAUSE.wire, "session" to "Spotify.exe"))
        same("refresh-request.json", Json.obj("hz" to 120))
        same("switch-request.json", Json.obj("on" to false))
        same("app-volume-request.json", Json.obj("id" to "c:\\program files\\google\\chrome\\application\\chrome.exe", "volume" to 35, "muted" to null))
        same("launch-new.json", Json.obj("kind" to LaunchKind.STEAM.wire, "name" to "Batman\u2122: Arkham Knight", "target" to "208650"))
        same("launch-id.json", Json.obj("id" to "a1b2c3d4e5f6"))
        same("relay-seen.json", Json.obj("name" to "Mi A3", "seenUnix" to 1766200000L))
    }

    @Test fun pairingAnswer() {
        val token = "ab".repeat(32)
        assertEquals(token, Json.pairToken("""{"token":"$token","phoneId":"0123456789abcdef"}"""))
        assertTrue(runCatching { Json.pairToken("""{"token":"short"}""") }.isFailure)
    }

    @Test fun pairCodeMatchesFixture() {
        val c = PairCode.parse(fixture("qr.txt"))!!
        assertEquals("DESKTOP 7800X3D", c.name)
        assertEquals("192.168.31.166", c.home)
        assertEquals(47600, c.port)
        assertEquals("100.101.102.103", c.tailscale)
        assertEquals("60cf8476588f", c.mac)
        assertEquals("192.168.31.255", c.broadcast)
        assertEquals("ab".repeat(32), c.fingerprint)
        assertEquals("0123456789abcdef0123456789abcdef", c.secret)
    }

    @Test fun relayCodeMatchesFixture() {
        val c = RelayCode.parse(fixture("relay-code.txt"))!!
        assertEquals("Xiaomi Mi A3", c.name)
        assertEquals("192.168.31.69", c.lan)
        assertEquals("203.0.113.7:51234", c.public)
        assertEquals("100.101.102.103", c.tailscale)
        assertEquals(47601, c.port)
        assertEquals("5c2e57db99715e0fc65befdcf8febd1a00222a104a24d635f27f97d949abc107", c.fingerprint)
        assertEquals("00112233445566778899aabbccddeeff", c.secret)
        assertEquals(null, PairCode.parse(fixture("relay-code.txt")))
        assertEquals(null, RelayCode.parse(fixture("qr.txt")))
        assertEquals(null, RelayCode.parse(fixture("relay-code.txt").replace("t=100.101.102.103", "t=nowhere")))
        assertEquals(null, RelayCode.parse(fixture("relay-code.txt").replace("e=203.0.113.7%3A51234", "e=203.0.113.7")))
        assertEquals(null, RelayCode.parse(fixture("relay-code.txt").replace("l=192.168.31.69&", "")))
        // The public endpoint and Tailscale are optional.
        val bare = RelayCode.parse(fixture("relay-code.txt").replace("&e=203.0.113.7%3A51234", "").replace("&t=100.101.102.103", ""))!!
        assertEquals(null, bare.public)
        assertEquals(null, bare.tailscale)
        // A relay from before mutual TLS is told apart, so PC can ask for an update.
        val old = "pcrelay:1?n=R&t=100.101.102.103&p=47601&f=${"ab".repeat(32)}&s=${"cd".repeat(16)}"
        assertEquals(null, RelayCode.parse(old))
        assertTrue(RelayCode.isOld(old))
    }

    @Test fun settingsRoundTripAndRejectInvalid() {
        val file = SettingsFile(listOf(Scene("abc", "Evening", listOf(Step.Volume(30)))),
            mapOf("*" to listOf(Hotkey("Play", 0, 32))), 1.5f, true, false)
        assertEquals(file, SettingsFile.parse(file.encode().toByteArray()))
        val extra = file.copy(health = true, profiles = mapOf("730" to GameProfile(144, true, null, false, true).json().toString()), steamAlerts = true)
        assertEquals(extra, SettingsFile.parse(extra.encode().toByteArray()))
        assertTrue(runCatching { SettingsFile.parse(extra.encode().replace("730", "-1").toByteArray()) }.isFailure)
        assertTrue(runCatching { SettingsFile.parse(file.encode().replace("volume", "unknown").toByteArray()) }.isFailure)
        assertTrue(runCatching { SettingsFile.parse(ByteArray(1024 * 1024 + 1)) }.isFailure)
    }

    @Test fun wakeMacIsUnicast() {
        assertEquals("60cf8476588f", deviceMac("60:CF:84:76:58:8F"))
        assertNull(deviceMac("ff:ff:ff:ff:ff:ff"))
        assertNull(deviceMac("00-00-00-00-00-00"))
        assertNull(deviceMac("0000000000zz"))
    }

    @Test fun desktopTools() {
        assertEquals(fixture("focus.json").trim(), focusRule("quiet", true))
        assertEquals(fixture("omni-bridge/set.json").trim(), omniPreset("lighting", "Cinema"))
        assertEquals("Not paired", deskChecks(Json.state(fixture("state.json")), null).toMap()["PC Relay"])
    }

    @Test fun confirmedStorageChanges() {
        val first = JSONObject(fixture("cleanup.json")).getJSONArray("folders").getJSONObject(0)
        assertEquals(fixture("cleanup-action.json").trim(), cleanRequest("trash", first.getString("id")))
        val plan = JSONObject(fixture("backup.json")).getJSONObject("plan")
        assertEquals(fixture("backup-action.json").trim(), backupPlan(plan.getString("source"), plan.getString("drive"), plan.getInt("minute")))
    }

    @Test fun openWithoutSaving() {
        assertEquals(fixture("launch-open.json").trim(), openBody(LaunchKind.LINK, "https://example.org/watch?v=1"))
        assertEquals(fixture("launch-place.json").trim(), openBody(LaunchKind.PLACE, "Downloads"))
        assertTrue(validWebLink("https://example.org/watch?v=1"))
        for (bad in listOf("example.com", "file:///C:/", "http://", "https://test@example.org", "https://a b.com"))
            assertFalse(validWebLink(bad))
    }

    @Test fun logonMatchesFixtures() {
        val s = Json.state(fixture("state.json"))
        assertEquals(Logon("dkurocl", null, false), s.logon)
        assertEquals(Logon(null, null, false), Json.state(fixture("state-asleep-helper.json")).logon)
        val locked = Json.state(fixture("state.json").replace("\"screen\": null", "\"screen\": \"locked\""))
        assertEquals(LogonScreen.LOCKED, locked.logon.screen)
        assertEquals(JSONObject(fixture("logon-password.json")).toString(),
            JSONObject(Json.obj("password" to "correct horse battery staple")).toString())
        assertEquals(JSONObject(fixture("logon-go.json")).toString(), JSONObject(Json.obj("lock" to true)).toString())
    }

    @Test fun relayUpMatchesFixture() {
        val f = JSONObject(fixture("relay-up.json"))
        val req = f.getJSONObject("request")
        assertEquals(req.toString(), JSONObject(Json.obj("host" to req.getString("host"), "port" to req.getInt("port"))).toString())
        assertTrue(Json.relayUp(f.getJSONObject("answer").toString()))
        assertFalse(Json.relayUp("""{"up":false}"""))
    }

    @Test fun relayIsReachedFromAwayByItsPublicEndpointThenTailscale() {
        val r = RelayPaired("R", "192.168.31.69", 47601, "home.example.net:51234", "100.64.0.9", "ab".repeat(32))
        assertEquals(listOf("home.example.net" to 51234, "100.64.0.9" to 47601), r.away())
        assertEquals(emptyList<Pair<String, Int>>(), r.copy(public = null, tailscale = null).away())
        assertEquals("203.0.113.7:51234", Endpoint.format(" 203.0.113.7:51234 "))
        assertEquals(null, Endpoint.parse("203.0.113.7"))
        assertEquals(null, Endpoint.parse("203.0.113.7:99999"))
        assertEquals(null, Endpoint.parse("https://x:1"))
    }

    /** The relay's handshake takes this phone's client certificate; a real TLS 1.3 handshake over loopback. */
    @Test fun clientKeyIsShownInTheHandshake() {
        val ks = java.security.KeyStore.getInstance("PKCS12").apply {
            java.io.File("../../relay/src/test/resources/tls/client.p12").inputStream().use { load(it, "testpass".toCharArray()) }
        }
        val key = ClientKey(ks.getKey("client", "testpass".toCharArray()) as java.security.PrivateKey,
            ks.getCertificate("client") as java.security.cert.X509Certificate)
        assertEquals("b4e1fd33871e21817533236e66b653c1d0b6037b33baeb61dfdcecde98d1afa9", key.fingerprint)
        val serverKeys = java.security.KeyStore.getInstance("PKCS12").apply {
            java.io.File("../../relay/src/test/resources/tls/server.p12").inputStream().use { load(it, "testpass".toCharArray()) }
        }
        val serverPin = PinnedTrust.sha256(serverKeys.getCertificate("server").encoded)
        var seen: String? = null
        val trust = object : javax.net.ssl.X509TrustManager {
            override fun checkClientTrusted(c: Array<out java.security.cert.X509Certificate>?, a: String?) { seen = PinnedTrust.sha256(c!![0].encoded) }
            override fun checkServerTrusted(c: Array<out java.security.cert.X509Certificate>?, a: String?) {}
            override fun getAcceptedIssuers() = emptyArray<java.security.cert.X509Certificate>()
        }
        val ctx = javax.net.ssl.SSLContext.getInstance("TLSv1.3").apply {
            init(javax.net.ssl.KeyManagerFactory.getInstance("SunX509").apply { init(serverKeys, "testpass".toCharArray()) }.keyManagers, arrayOf(trust), null)
        }
        val server = ctx.serverSocketFactory.createServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()) as javax.net.ssl.SSLServerSocket
        server.needClientAuth = true
        val t = Thread {
            runCatching {
                (server.accept() as javax.net.ssl.SSLSocket).use { s ->
                    s.startHandshake()
                    s.outputStream.write("HTTP/1.1 204 No Content\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                }
            }
        }.apply { start() }
        try {
            (PinnedTrust.factory(serverPin, key).createSocket(java.net.InetAddress.getLoopbackAddress(), server.localPort) as javax.net.ssl.SSLSocket).use { s ->
                s.startHandshake()
                assertTrue(s.inputStream.bufferedReader().readLine().startsWith("HTTP/1.1 204"))
            }
            t.join(3000)
            assertEquals(key.fingerprint, seen)
        } finally { server.close() }
    }

    @Test fun pairCodeRefusesOthers() {
        val good = fixture("qr.txt").trim()
        for (bad in listOf("", "https://example.com", good.replace("pcagent:1", "pcagent:2"), good.replace("&s=0123", "&s=zz23"),
            good.replace("&f=ab", "&f=a"), good.replace("h=192.168.31.166", "h=evil.example").replace("&t=100.101.102.103", ""),
            good.replace("p=47600", "p=99999"), good.replace("n=DESKTOP%207800X3D", "n=%E2%28"))) {
            assertNull(bad, PairCode.parse(bad))
        }
        // No Tailscale on the PC: the code has no t, and is still good.
        assertEquals(null, PairCode.parse(good.replace("&t=100.101.102.103", ""))!!.tailscale)
    }

    @Test fun magicPacket() {
        val p = WakeOnLan.packet("60cf8476588f")
        assertEquals(102, p.size)
        assertTrue(p.take(6).all { it == 0xFF.toByte() })
        val mac = byteArrayOf(0x60, 0xcf.toByte(), 0x84.toByte(), 0x76, 0x58, 0x8f.toByte()).toList()
        for (i in 0 until 16) assertEquals(mac, p.drop(6 + i * 6).take(6))
        assertTrue(runCatching { WakeOnLan.packet("60-cf-84") }.isFailure)
    }

    @Test fun homeSubnet() {
        fun a(s: String) = InetAddress.getByName(s) as Inet4Address
        assertTrue(Remote.sameSubnet(a("192.168.31.20"), a("192.168.31.166"), 24))
        assertFalse(Remote.sameSubnet(a("192.168.1.20"), a("192.168.31.166"), 24))
        assertFalse(Remote.sameSubnet(a("100.64.0.5"), a("192.168.31.166"), 10))
        assertTrue(Remote.sameSubnet(a("10.1.2.3"), a("10.200.0.1"), 8))
        assertFalse(Remote.sameSubnet(a("10.1.2.3"), a("10.1.2.3"), 0))
    }

    @Test fun pinIsTheCertificatesHash() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", PinnedTrust.sha256("abc".toByteArray()))
    }

    @Test fun timeLeftWords() {
        assertEquals("Now", left(0))
        assertEquals("In 1 min", left(30))
        assertEquals("In 25 min", left(25 * 60))
        assertEquals("In 1 h", left(3600))
        assertEquals("In 2 h 10 min", left(2 * 3600 + 600))
    }

    @Test fun theLockScreenShowsTheSessionInFront() {
        val s = Json.state(fixture("state.json"))
        assertEquals(LockCard("Windowlicker", "Aphex Twin", "Spotify", true, true, true, true, "3f2a9c1d"),
            LockCard.of(Link.Online(s, Via.HOME, "192.168.31.166")))
        val chrome = s.copy(media = s.media!!.copy(current = "chrome"))
        assertEquals("A video", LockCard.of(Link.Online(chrome, Via.HOME, "h"))?.title)
        assertEquals(null, LockCard.of(Link.Online(s.copy(media = Media(emptyList(), null)), Via.HOME, "h")))
        assertEquals(null, LockCard.of(Link.Asleep))
    }

    @Test fun soundPlusMatchesFixtures() {
        val s = Json.state(fixture("state.json"))
        val mic = s.sound!!.mic!!
        assertEquals(2, mic.inputs.size)
        assertEquals("Microphone (Razer Barracuda X 2.4)", mic.inputs.first { it.isDefault }.name)
        assertEquals(70, mic.volume)
        assertEquals(NightLimit(1380, 420, 20), s.nightLimit)
        assertEquals(NightSchedule(1380, 420), s.nightSchedule)
        val color = DisplayColor.parse(fixture("display-color.json"))
        assertEquals("Full screen only", syncMode(color.gsync))
        assertEquals("Controlled by each app", syncMode(color.vsync))
        assertNull(color.choose("unknown.icc"))
        assertEquals(org.json.JSONObject(fixture("display-color-change.json")).toString(),
            org.json.JSONObject(color.choose("sRGB Color Space Profile.icm")!!).toString())
        assertEquals(org.json.JSONObject(fixture("night-schedule.json")).toString(), org.json.JSONObject(s.nightSchedule!!.json()).toString())
        assertEquals(1766181600L, s.mediaSleep)
        assertEquals(org.json.JSONObject(fixture("night-limit.json")).toString(), org.json.JSONObject(NightLimit(1380, 420, 20).json()).toString())
        val spotify = s.media!!.sessions.first()
        assertEquals(true, spotify.canSeek)
        assertEquals(95_000L, spotify.positionAt(1766179800000))
        assertEquals(105_000L, spotify.positionAt(1766179810000))
        assertEquals(366_000L, spotify.positionAt(1766189800000))
        assertEquals(95_000L, spotify.copy(playing = false).positionAt(1766179810000))
        assertEquals(null, s.media!!.sessions[1].positionAt(1766179810000))
        assertEquals("6:06", mediaTime(366_000)); assertEquals("23:00", dayTime(1380))
    }

    @Test fun remindersMatchFixtures() {
        val s = Json.state(fixture("state.json"))
        assertEquals(listOf(Reminder("5f0c2a91", "Take the food out", 1766181600, true), Reminder("a03b77e2", "Call mum", 1766185200, false)), s.reminders)
        val sent = org.json.JSONObject(fixture("reminder.json"))
        assertEquals("Take the food out", sent.getString("text")); assertEquals(true, sent.getBoolean("countdown"))
        assertEquals(org.json.JSONObject(fixture("message.json")).toString(), org.json.JSONObject(Json.obj("text" to "Dinner is ready")).toString())
        assertEquals("play", MediaAction.PLAY.wire)
        assertEquals(false, agentAtLeast("1.13.0", PLAY_AGENT)); assertEquals(true, agentAtLeast("1.14.0", PLAY_AGENT))
    }
}
