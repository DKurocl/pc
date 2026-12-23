package ua.olex.pc

import android.content.Context
import android.graphics.ImageDecoder
import android.net.ConnectivityManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import ua.olex.family.Messages
import ua.olex.pc.camera.CameraService
import ua.olex.pc.camera.offered

/** Refresh an open games page while Steam is busy or the owner is tracking screen time. */
internal fun pollGames(refresh: () -> Unit): () -> Unit {
    val handler = Handler(Looper.getMainLooper())
    val task = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 15_000L)
        }
    }
    handler.postDelayed(task, 15_000L)
    return { handler.removeCallbacks(task) }
}

internal fun pollRepairs(refresh: () -> Unit): () -> Unit {
    val handler = Handler(Looper.getMainLooper())
    val task = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 4000L)
        }
    }
    handler.postDelayed(task, 4000L)
    return { handler.removeCallbacks(task) }
}

enum class Via { HOME, TAILSCALE, RELAY }

/** Where the phone stands with the PC. */
sealed interface Link {
    data object Checking : Link
    data class Online(val state: PcState, val via: Via, val address: String) : Link
    data object Asleep : Link
    /** Away from home with no way to the PC, but the relay at home says the PC answers there. */
    data object AwayUp : Link
    /** The agent refused the token: the PC forgot this phone. */
    data object Refused : Link
}

/** Where the touchpad and keyboard stand with the PC's input stream. */
sealed interface InputStatus {
    data object Off : InputStatus
    data object Connecting : InputStatus
    /** The stream dropped and the phone is opening it again by itself. */
    data object Reconnecting : InputStatus
    data object Ready : InputStatus
    data class Failed(val message: String) : InputStatus
}

/** When a dropped input stream is opened again: at once after a stream that worked, then after longer waits, then not. */
object InputRetry {
    const val TRIES = 5

    /** The wait before try [attempt] (1 is the first retry), or null to give up and show why. */
    fun delayMs(attempt: Int): Long? = if (attempt > TRIES) null else minOf(4000L, 250L shl (attempt - 1))
}

/** Everything the screens show; built by [Remote] in the app and by hand in the gallery. */
data class Ui(
    val paired: Paired?,
    val link: Link,
    val atHome: Boolean,
    /** Seconds since Wake was sent, while the phone waits for the PC; null when not waking. */
    val waking: Int? = null,
    val pending: PairCode? = null,
    val pairing: Boolean = false,
    val pairError: String? = null,
    val art: Map<String, ImageBitmap> = emptyMap(),
    /** The spare phone at home that wakes the PC from away (SPEC.md 1.9), when one is paired. */
    val relay: RelayPaired? = null,
    val input: InputStatus = InputStatus.Off,
    /** Windows refused the last input: an app running as administrator, or the sign-in, lock or UAC screen, is in front. */
    val inputRefused: Boolean = false,
    /** The touchpad's pointer speed. */
    val speed: Float = 1.5f,
    /** What the Launch picker offers, read from the PC when the picker opens. */
    val choices: Fetch<LaunchChoices> = Fetch.Off,
    /** The PC info page, read when it opens. */
    val listenRequest: Int = 0,
    val recap: Fetch<RecapReport> = Fetch.Off,
    val network: Fetch<org.json.JSONObject> = Fetch.Off,
    val checks: Fetch<List<Pair<String, String?>>> = Fetch.Off,
    val audit: Fetch<org.json.JSONObject> = Fetch.Off,
    val desk: Fetch<org.json.JSONObject> = Fetch.Off,
    val storage: Fetch<org.json.JSONObject> = Fetch.Off,
    val info: Fetch<PcInfo> = Fetch.Off,
    /** The PC's lock keys and layouts, read every few seconds while the keyboard page is open. */
    val keyboard: KeyboardState? = null,
    val studio: Map<StudioApp, Fetch<List<StudioItem>>> = emptyMap(),
    val windowsLists: Map<WindowsList, Fetch<List<WindowsItem>>> = emptyMap(),
    val repairs: Fetch<RepairReport> = Fetch.Off,
    val devices: Fetch<DeviceInventory> = Fetch.Off,
    val monitors: Fetch<List<PcMonitor>> = Fetch.Off,
    val monitorBusy: Boolean = false,
    /** The power history page, read when it opens. */
    val history: Fetch<PowerHistory> = Fetch.Off,
    val color: Fetch<DisplayColor> = Fetch.Off,
    val modes: Fetch<DisplayModes> = Fetch.Off,
    val processes: Fetch<Processes> = Fetch.Off,
    /** Storing the Windows password: Ready once the PC took it. */
    val logonSave: Fetch<Unit> = Fetch.Off,
    /** A sign-in or unlock the phone asked for is under way. */
    val signingIn: Boolean = false,
    val scenes: List<Scene> = emptyList(),
    /** The app in front on the PC, read every few seconds while the shortcuts page is open. */
    val foreground: Foreground? = null,
    /** The owner's own shortcuts: program file name (or [Hotkeys.ANY]) to shortcuts. */
    val hotkeys: Map<String, List<Hotkey>> = emptyMap(),
    val lockMedia: Boolean = false,
    /** A macro being recorded, or null. */
    val recording: List<Step>? = null,
    /** The scene running now and its step. */
    val sceneRun: SceneRun? = null,
    val tag: TagWrite = TagWrite.Off,
    val mirror: MirrorView = MirrorView(),
    val clips: ClipView = ClipView(),
    val health: Fetch<HealthReport> = Fetch.Off,
    val healthAlerts: Boolean = false,
    val windows: Fetch<DesktopWindows> = Fetch.Off,
    val windowBusy: Boolean = false,
)

/** Something a page asks the PC for once, when it opens. */
sealed interface Fetch<out T> {
    data object Off : Fetch<Nothing>
    data object Loading : Fetch<Nothing>
    data class Ready<T>(val value: T) : Fetch<T>
    data class Failed(val message: String) : Fetch<Nothing>
}

/** What the screens can ask for. */
interface Actions {
    val mirror: MirrorSession? get() = null
    val clips: ClipboardTools? get() = null
    fun watchWindows(on: Boolean)
    fun windowChange(id: String, action: WindowAction, monitor: String? = null)
    fun scan()
    fun scanned(text: String)
    fun pair()
    fun cancelPair()
    fun wake()
    fun power(action: PowerAction)
    fun setTimer(action: TimerAction, dueUnix: Long)
    fun cancelTimer()
    fun extendTimer()
    fun output(id: String)
    fun volume(value: Int)
    fun mute(muted: Boolean)
    fun media(action: MediaAction, session: String?)
    fun screen(on: Boolean)
    fun hdr(on: Boolean)
    fun refresh(hz: Int)
    fun nightLight(on: Boolean)
    fun appVolume(id: String, value: Int)
    fun appMute(id: String, muted: Boolean)
    fun loadChoices()
    fun loadInfo()
    fun loadHealth()
    fun healthAlerts(on: Boolean)
    fun addLaunch(kind: LaunchKind, name: String, target: String)
    fun removeLaunch(id: String)
    fun openNow(kind: LaunchKind, target: String)
    fun runLaunch(item: LaunchItem)
    fun unpair()
    fun wakeDeviceMac(mac: String)
    fun forgetRelay()
    fun relayPublic(endpoint: String?)
    fun storeLogon(password: String)
    fun logonSaveSeen()
    fun forgetLogon()
    fun logonAuto(on: Boolean)
    fun signIn()
    fun openInput()
    fun closeInput()
    fun input(input: Input)
    fun speed(value: Float)
    fun saveScene(scene: Scene)
    fun deleteScene(id: String)
    fun runScene(scene: Scene)
    fun stopScene()
    fun pinScene(scene: Scene)
    fun writeTag(scene: Scene)
    fun stopTag()
    fun keepAwake(minutes: Int)
    fun setPlan(id: String)
    fun setSchedule(rules: List<PowerRule>)
    fun watchQuiet(quiet: Quiet?)
    fun studio(app: StudioApp, change: StudioItem?)
    fun windowsList(list: WindowsList, change: WindowsItem?)
    fun restoreSettings(file: SettingsFile)
    fun network(action: String, ip: String = "")
    fun recap()
    fun selfTest()
    fun panic()
    fun audit()
    fun desk(command: String? = null)
    fun storage(backup: Boolean, command: String? = null)
    fun repairs(change: RepairChoice?)
    fun devices(change: PcDevice?)
    fun loadMonitors()
    fun setMonitor(id: String, control: String, value: Int)
    fun loadHistory()
    fun color(profile: String?)
    fun processes(action: ProcessAction?)
    fun modes(change: ModeChange?)
    fun loadKeyboard()
    /** Reads the keyboard every few seconds until [closeKeyboard]. */
    fun openKeyboard()
    fun closeKeyboard()
    /** Reads the app in front every few seconds until [closeForeground]. */
    fun openForeground()
    fun closeForeground()
    fun saveHotkeys(scope: String, list: List<Hotkey>)
    /** Starts recording what the keyboard pages send; [stopRecording] with a name keeps it as a scene. */
    fun record()
    fun lockMedia(on: Boolean)
    fun seek(session: String, ms: Long)
    fun setMediaSleep(minutes: Int?)
    fun nightSchedule(time: NightSchedule?)
    fun setNightLimit(limit: NightLimit?)
    fun setMic(volume: Int?, muted: Boolean?)
    fun setMicInput(id: String)
    /** Keeps the PC's sound now (output, volume, mute, microphone) as a scene (docs/IDEAS.md 22). */
    fun saveSoundScene()
    /** Text on the PC's screen, or read aloud through its speakers (docs/IDEAS.md 99, 100). */
    fun message(text: String)
    fun say(text: String)
    fun addReminder(text: String, atUnix: Long, countdown: Boolean)
    fun removeReminder(id: String)
    fun stopRecording(name: String?)
    fun setLayout(id: String)
    fun setWakeDevice(name: String, armed: Boolean)

    object None : Actions {
        override fun scan() {}
        override fun scanned(text: String) {}
        override fun pair() {}
        override fun cancelPair() {}
        override fun wake() {}
        override fun wakeDeviceMac(mac: String) {}
        override fun forgetRelay() {}
        override fun relayPublic(endpoint: String?) {}
        override fun storeLogon(password: String) {}
        override fun logonSaveSeen() {}
        override fun forgetLogon() {}
        override fun logonAuto(on: Boolean) {}
        override fun signIn() {}
        override fun power(action: PowerAction) {}
        override fun setTimer(action: TimerAction, dueUnix: Long) {}
        override fun cancelTimer() {}
        override fun extendTimer() {}
        override fun output(id: String) {}
        override fun volume(value: Int) {}
        override fun mute(muted: Boolean) {}
        override fun media(action: MediaAction, session: String?) {}
        override fun screen(on: Boolean) {}
        override fun hdr(on: Boolean) {}
        override fun refresh(hz: Int) {}
        override fun nightLight(on: Boolean) {}
        override fun appVolume(id: String, value: Int) {}
        override fun appMute(id: String, muted: Boolean) {}
        override fun loadChoices() {}
        override fun loadInfo() {}
        override fun loadHealth() {}
        override fun healthAlerts(on: Boolean) {}
        override fun addLaunch(kind: LaunchKind, name: String, target: String) {}
        override fun removeLaunch(id: String) {}
        override fun openNow(kind: LaunchKind, target: String) {}
        override fun runLaunch(item: LaunchItem) {}
        override fun unpair() {}
        override fun openInput() {}
        override fun closeInput() {}
        override fun input(input: Input) {}
        override fun speed(value: Float) {}
        override fun saveScene(scene: Scene) {}
        override fun deleteScene(id: String) {}
        override fun runScene(scene: Scene) {}
        override fun stopScene() {}
        override fun pinScene(scene: Scene) {}
        override fun writeTag(scene: Scene) {}
        override fun stopTag() {}
        override fun keepAwake(minutes: Int) {}
        override fun setPlan(id: String) {}
        override fun setSchedule(rules: List<PowerRule>) {}
        override fun watchQuiet(quiet: Quiet?) {}
        override fun studio(app: StudioApp, change: StudioItem?) {}
        override fun windowsList(list: WindowsList, change: WindowsItem?) {}
        override fun restoreSettings(file: SettingsFile) {}
        override fun network(action: String, ip: String) {}
        override fun recap() {}
        override fun selfTest() {}
        override fun panic() {}
        override fun audit() {}
        override fun desk(command: String?) {}
        override fun storage(backup: Boolean, command: String?) {}
        override fun repairs(change: RepairChoice?) {}
        override fun devices(change: PcDevice?) {}
        override fun loadMonitors() {}
        override fun setMonitor(id: String, control: String, value: Int) {}
        override fun loadHistory() {}
        override fun color(profile: String?) {}
        override fun processes(action: ProcessAction?) {}
        override fun modes(change: ModeChange?) {}
        override fun loadKeyboard() {}
        override fun openKeyboard() {}
        override fun closeKeyboard() {}
        override fun openForeground() {}
        override fun watchWindows(on: Boolean) {}
        override fun windowChange(id: String, action: WindowAction, monitor: String?) {}
        override fun closeForeground() {}
        override fun saveHotkeys(scope: String, list: List<Hotkey>) {}
        override fun record() {}
        override fun lockMedia(on: Boolean) {}
        override fun seek(session: String, ms: Long) {}
        override fun setMediaSleep(minutes: Int?) {}
        override fun nightSchedule(time: NightSchedule?) {}
        override fun setNightLimit(limit: NightLimit?) {}
        override fun setMic(volume: Int?, muted: Boolean?) {}
        override fun setMicInput(id: String) {}
        override fun saveSoundScene() {}
        override fun message(text: String) {}
        override fun say(text: String) {}
        override fun addReminder(text: String, atUnix: Long, countdown: Boolean) {}
        override fun removeReminder(id: String) {}
        override fun stopRecording(name: String?) {}
        override fun setLayout(id: String) {}
        override fun setWakeDevice(name: String, armed: Boolean) {}
    }
}

/**
 * The connection to the paired PC while the app is in front: finds it (the last address, the home address,
 * DNS-SD, then Tailscale), follows its event stream, wakes it, and runs the controls. Nothing here runs once the
 * app leaves the screen ([stop]); there is no background work.
 */
class Remote(
    private val context: Context, val messages: Messages, private val onScan: () -> Unit,
    /** Each scene's last word when it ends (done, stopped, or why it failed); the background runner shows it. */
    private val sceneDone: (String) -> Unit = {},
) : Actions {
    private val store = Store(context)
    private val main = Handler(Looper.getMainLooper())
    private val work = Executors.newCachedThreadPool()
    private val stream = AtomicReference<HttpURLConnection?>()
    @Volatile private var generation = 0
    @Volatile private var running = false

    var ui by mutableStateOf(Ui(store.paired(), Link.Checking, atHome = false))
        private set

    override val mirror = MirrorSession(context, messages, main, work) { ui = ui.copy(mirror = it) }
    override val clips = ClipboardTools(context, store, main, work, messages, { ui }) { ui = ui.copy(clips = it) }
    private val alerts = HealthAlerts()
    private fun update(f: (Ui) -> Ui) = main.post { ui = f(ui) }

    fun start() {
        if (running) return
        running = true
        mirror.resume()
        update {
            alerts.reset()
            it.copy(healthAlerts = store.healthAlerts())
        }
        if (watchingWindows) watchWindows(true)
        val g = ++generation
        update { it.copy(paired = store.paired(), atHome = atHome(store.paired()), relay = store.relay(), speed = store.speed(), scenes = store.scenes(), hotkeys = store.hotkeys(), lockMedia = store.lockMedia()) }
        if (store.paired() != null) work.execute { follow(g) }
        // After an update, or scenes restored: the launcher, the tiles and the widget show what the app has.
        work.execute { Outside.refresh(context, store.scenes()); HomeWatch.arm(context, store.scenes()) }
    }

    fun stop() {
        running = false
        mirror.pause()
        clips.leave()
        if (watchingWindows) pauseWindows()
        generation++
        pauseInput()
        stream.getAndSet(null)?.disconnect()
    }

    private fun live(g: Int) = running && g == generation

    private fun agent(p: Paired, host: String) = store.pc(p, host)

    /** One look for the PC: the first address that answers with a state, or null. */
    private fun reach(p: Paired): Link {
        val home = atHome(p)
        update { it.copy(atHome = home) }
        for ((host, via) in store.addresses(p, home)) {
            try {
                return Link.Online(agent(p, host).state(connectMs = if (via == Via.HOME) 1500 else 3000), via, host)
            } catch (e: AgentError) {
                if (e.status == 401) return Link.Refused
            } catch (_: Exception) {
            }
        }
        if (home) Finder(context).find(p.fingerprint.take(16), 2500)?.let { host ->
            try {
                return Link.Online(agent(p, host).state(connectMs = 1500), Via.HOME, host)
            } catch (e: AgentError) {
                if (e.status == 401) return Link.Refused
            } catch (_: Exception) {
            }
        }
        return Link.Asleep
    }

    private fun follow(g: Int) {
        while (live(g)) {
            val p = store.paired() ?: return
            val link = reach(p)
            if (!live(g)) return
            if (link is Link.Online) {
                store.seen(link.state, link.address)
                online(link)
                if (link.via == Via.HOME) work.execute { setupControl(link) }
                if (link.via == Via.RELAY) store.relaySeen(System.currentTimeMillis() / 1000)
                try {
                    val pc = agent(store.paired() ?: return, link.address)
                    reportRelay(pc)
                    pc.events({ !live(g) }, { if (live(g)) stream.set(it) else it.disconnect() }) { s ->
                        if (live(g)) online(link.copy(state = s))
                    }
                } catch (e: AgentError) {
                    if (e.status == 401) { update { it.copy(link = Link.Refused) }; return }
                } catch (_: Exception) {
                }
                stream.set(null)
                // The stream ended: look again at once (the PC may be going to sleep, or the address changed).
                continue
            }
            val shown = if (link == Link.Asleep && !atHome(p)) awayLink() else link
            if (!live(g)) return
            update { u ->
                if (live(g)) alerts.observe(context, store, shown)
                if (shown == Link.AwayUp && u.waking != null) messages.show("The PC is up")
                u.copy(link = shown, waking = if (shown == Link.AwayUp) null else u.waking)
            }
            if (link == Link.Refused) return
            // Asleep: look again now and then while the app is open, so a PC woken some other way shows up.
            sleep(g, 5000)
        }
    }

    /** Away from home and out of reach: asks the relay whether the PC answers at home. */
    private fun awayLink(): Link {
        val relay = store.relay() ?: return Link.Asleep
        val p = store.paired() ?: return Link.Asleep
        val host = (p.home ?: p.last)?.takeIf(PairCode::ipv4) ?: return Link.Asleep
        val key = runCatching { ClientKey.keystore() }.getOrNull() ?: return Link.Asleep
        for ((h, port) in relay.away()) {
            try {
                val text = Agent(h, port, relay.fingerprint, store.relayToken(), key)
                    .call("POST", "/v1/up", Json.obj("host" to host, "port" to p.port), connectMs = 5000)
                return if (Json.relayUp(String(text))) Link.AwayUp else Link.Asleep
            } catch (_: Exception) {
            }
        }
        return Link.Asleep
    }

    private fun sleep(g: Int, ms: Long) {
        var left = ms
        while (left > 0 && live(g)) { Thread.sleep(250); left -= 250 }
    }

    private fun online(link: Link.Online) {
        update { u ->
            if (running) alerts.observe(context, store, link)
            if (u.waking != null) messages.show("The PC is up")
            u.copy(link = link, waking = null, paired = store.paired())
        }
        fetchArt(link)
        resumeInput()
        signInAfterWake(link)
        TimerWarn.sync(context, link.state.timer, link.state.name)
        learnCamera(link)
    }

    /** The [generation] that asked Omni for the camera's pairing: once each time the app comes to the front. */
    @Volatile private var cameraAsked = -1

    /** Omni on the PC gives the phone what it needs to be its camera (SPEC.md 1.54), with nothing for the owner to do. */
    private fun learnCamera(link: Link.Online) {
        val s = link.state
        if (cameraAsked == generation || link.via != Via.HOME || !s.signedIn || s.logon.screen != null || !agentAtLeast(s.version, DESK_AGENT)) return
        cameraAsked = generation
        work.execute {
            val p = store.paired() ?: return@execute
            val desk = runCatching { org.json.JSONObject(String(agent(p, link.address).call("GET", "/v1/desk"))) }.getOrNull() ?: return@execute
            val pair = offered(desk) ?: return@execute
            if (pair == store.camera()) return@execute
            store.camera(pair)
            CameraService.follow(context)
        }
    }

    private val artWanted = java.util.Collections.synchronizedSet(HashSet<String>())

    private fun fetchArt(link: Link.Online) {
        val media = link.state.media ?: return
        for (s in media.sessions) {
            val key = s.art ?: continue
            if (ui.art.containsKey(key) || !artWanted.add(key)) continue
            work.execute {
                val bitmap = runCatching {
                    val bytes = agent(store.paired() ?: return@execute, link.address).art(s.id)
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(bytes)) { d, info, _ ->
                        val side = maxOf(info.size.width, info.size.height).coerceAtLeast(1)
                        val scale = (ART_PX.toFloat() / side).coerceAtMost(1f)
                        d.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
                    }.asImageBitmap()
                }.getOrNull()
                artWanted.remove(key)
                if (bitmap != null) update { u -> u.copy(art = (u.art + (key to bitmap)).entries.toList().takeLast(8).associate { it.key to it.value }) }
            }
        }
    }

    /** Runs a control against the PC as it answers now, with a message when it fails. */
    private fun control(what: String, call: (Agent) -> Unit) {
        val link = ui.link as? Link.Online
        val p = store.paired()
        if (link == null || p == null) { messages.show("The PC is not answering"); return }
        work.execute {
            try {
                call(agent(p, link.address))
            } catch (e: AgentError) {
                if (e.status == 401) update { it.copy(link = Link.Refused) } else messages.show(e.message)
            } catch (_: Exception) {
                messages.show("Could not $what: the PC is not answering")
            }
        }
    }

    fun offerListening() = update { it.copy(listenRequest = it.listenRequest + 1) }

    override fun scan() = onScan()

    override fun scanned(text: String) {
        RelayCode.parse(text)?.let { pairRelay(it); return }
        if (RelayCode.isOld(text)) { messages.show("Update PC Relay on the relay phone, then scan its new code"); return }
        val code = PairCode.parse(text)
        if (code == null) { messages.show("This is not a PC Agent or PC Relay code"); return }
        update { it.copy(pending = code, pairError = null, pairing = false) }
    }

    override fun pair() {
        val code = ui.pending ?: return
        update { it.copy(pairing = true, pairError = null) }
        work.execute {
            val name = Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) ?: Build.MODEL
            var error = "The PC is not answering. Is the phone on the same network?"
            for (host in listOfNotNull(code.home, code.tailscale)) {
                try {
                    val token = Agent(host, code.port, code.fingerprint, null).pair(code.secret, name)
                    store.save(code, token, host)
                    update { it.copy(pending = null, pairing = false, paired = store.paired(), link = Link.Checking) }
                    messages.show("Paired with ${code.name}")
                    stop(); main.post { start() }
                    return@execute
                } catch (e: AgentError) {
                    error = e.message
                    break
                } catch (e: javax.net.ssl.SSLException) {
                    error = "This is not the PC that showed the code"
                    break
                } catch (_: Exception) {
                }
            }
            update { it.copy(pairing = false, pairError = error) }
        }
    }

    private fun pairRelay(code: RelayCode) {
        messages.show("Pairing with ${code.name}")
        work.execute {
            val name = Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) ?: Build.MODEL
            try {
                // At home only: the relay pairs on its home address, and pins this phone's client certificate.
                val token = Agent(code.lan, code.port, code.fingerprint, null, ClientKey.keystore()).call("POST", "/v1/pair",
                    Json.obj("secret" to code.secret, "name" to name), connectMs = 8000).let { Json.pairToken(String(it)) }
                store.saveRelay(code, token)
                store.relaySeen(System.currentTimeMillis() / 1000)
                update { it.copy(relay = store.relay()) }
                (ui.link as? Link.Online)?.let { setupControl(it) }
                reportRelayNow()
                messages.show("Paired with ${code.name}")
            } catch (e: AgentError) {
                messages.show(e.message)
            } catch (_: javax.net.ssl.SSLException) {
                messages.show("This is not the relay that showed the code")
            } catch (_: Exception) {
                messages.show("The relay is not answering. Pair at home, on the same Wi-Fi as the relay.")
            }
        }
    }

    /** Bind only after a pinned Windows state and only through the relay's home address. */
    private fun setupControl(link: Link.Online) {
        val p = store.paired() ?: return
        val r = store.relay() ?: return
        if (link.via != Via.HOME || !atHome(p) || !PairCode.ipv4(link.address)) return
        val ready = try {
            Agent(r.lan, r.port, r.fingerprint, store.relayToken(), ClientKey.keystore()).call(
                "PUT", "/v1/control/target", p.target(link.address))
            store.relaySeen(System.currentTimeMillis() / 1000)
            true
        } catch (_: AgentError) {
            false
        } catch (_: Exception) {
            return
        }
        if (store.relay()?.fingerprint != r.fingerprint || store.paired()?.fingerprint != p.fingerprint) return
        store.controlReady(if (ready) p.fingerprint else null)
        update { it.copy(relay = store.relay()) }
        runCatching { reportRelay(agent(p, link.address)) }
    }

    private fun dropControl() {
        if ((ui.link as? Link.Online)?.via != Via.RELAY) return
        ListenService.stop(context)
        mirror.close()
        closeInput()
        stop()
        ui = ui.copy(link = Link.Checking)
        start()
    }

    override fun relayPublic(endpoint: String?) {
        store.relayPublic(endpoint?.let(Endpoint::format))
        dropControl()
        update { it.copy(relay = store.relay()) }
    }

    override fun wakeDeviceMac(mac: String) {
        val target = deviceMac(mac) ?: return
        val p = store.paired() ?: return
        val relay = store.relay() ?: return
        work.execute {
            val error = if (atHome(p)) {
                runCatching {
                    Agent(relay.lan, relay.port, relay.fingerprint, store.relayToken(), ClientKey.keystore())
                        .call("POST", "/v1/wake", Json.obj("mac" to target, "broadcast" to p.broadcast))
                }.exceptionOrNull()?.let { "PC Relay did not answer" }
            } else store.wakeAway(relay, p.copy(mac = target))
            if (error == null) store.relaySeen(System.currentTimeMillis() / 1000)
            messages.show(error ?: "Wake packet sent by PC Relay")
        }
    }

    override fun forgetRelay() {
        store.forgetRelay()
        dropControl()
        update { it.copy(relay = null) }
        work.execute { reportRelayNow() }
    }

    private fun reportRelayNow() {
        val link = ui.link as? Link.Online ?: return
        reportRelay(agent(store.paired() ?: return, link.address))
    }

    override fun cancelPair() { update { it.copy(pending = null, pairing = false, pairError = null) } }

    override fun wake() { startWake(autoSignIn = true)?.let(messages::show) }

    /** Sends Wake and follows it; returns why it cannot, or null. [autoSignIn] lets the PC's sign-in after Wake run. */
    private fun startWake(autoSignIn: Boolean): String? {
        val p = store.paired() ?: return "Not paired"
        val home = atHome(p)
        val relay = store.relay()
        if (!home && relay == null) return "Wake works only at home, or through a relay"
        if (p.mac.isEmpty()) return "The PC has no wired network for Wake"
        val g = generation
        signInAfterWake = if (autoSignIn) System.currentTimeMillis() + 5 * 60_000 else 0
        update { it.copy(waking = 0) }
        work.execute {
            if (home) {
                runCatching { WakeOnLan.send(p.mac, listOfNotNull(p.broadcast, p.home, p.last).filter(PairCode::ipv4)) }
            } else if (relay != null) {
                val failed = store.wakeAway(relay, p)
                if (failed == null) store.relaySeen(System.currentTimeMillis() / 1000)
                if (failed != null) {
                    update { it.copy(waking = null) }
                    messages.show(failed)
                    return@execute
                }
            }
            val start = System.currentTimeMillis()
            while (live(g)) {
                val s = ((System.currentTimeMillis() - start) / 1000).toInt()
                if (ui.waking == null) return@execute
                if (s >= WAKE_WAIT) {
                    update { it.copy(waking = null) }
                    messages.show("The PC did not wake. Wake needs a wired network and the BIOS setting.")
                    return@execute
                }
                update { if (it.waking != null) it.copy(waking = s) else it }
                Thread.sleep(1000)
            }
        }
        return null
    }

    override fun saveScene(scene: Scene) {
        val before = ui.scenes
        val list = ui.scenes.toMutableList()
        val i = list.indexOfFirst { it.id == scene.id }
        if (i >= 0) list[i] = scene else list += scene
        store.scenes(list)
        update { it.copy(scenes = list) }
        Outside.refresh(context, list)
        Alarms.arm(context, list, before)
        HomeWatch.arm(context, list)
    }

    override fun deleteScene(id: String) {
        val before = ui.scenes
        val list = ui.scenes.filter { it.id != id }
        store.scenes(list)
        update { it.copy(scenes = list) }
        Outside.refresh(context, list)
        Alarms.arm(context, list, before)
        HomeWatch.arm(context, list)
    }

    /** NFC needs the activity; it overrides these two and reports through [tag]. */
    override fun writeTag(scene: Scene) { tag(TagWrite.Failed("Open PC to write a tag")) }
    override fun stopTag() { tag(TagWrite.Off) }
    fun tag(state: TagWrite) { update { it.copy(tag = state) } }

    override fun pinScene(scene: Scene) {
        if (!Outside.pin(context, scene)) messages.show("This launcher cannot add shortcuts")
    }

    /** A scene asked for from a shortcut, a tile or the widget: runs once the phone knows where the PC stands. */
    fun runFromOutside(id: String) {
        val scene = store.scenes().firstOrNull { it.id == id }
        if (scene == null) { messages.show("This scene was deleted"); sceneDone("This scene was deleted"); return }
        Outside.used(context, id)
        runScene(scene)
    }

    @Volatile private var sceneStop = false
    private class SceneFailed(message: String) : Exception(message)

    /** Runs the steps one after another while the app is in front; a step that fails stops the scene and says why. */
    override fun runScene(scene: Scene) {
        if (ui.sceneRun != null || scene.steps.isEmpty() || store.paired() == null) {
            sceneDone(if (store.paired() == null) "PC is not paired" else "Another scene is running")
            return
        }
        sceneStop = false
        update { it.copy(sceneRun = SceneRun(scene.id, 0)) }
        val signInLater = scene.steps.contains(Step.SignIn)
        work.execute {
            var error: String? = null
            // Started with the app (a shortcut, a tile): wait for the first look at the PC before the first step.
            val settle = System.currentTimeMillis() + 15_000
            while (ui.link == Link.Checking && System.currentTimeMillis() < settle && !sceneStop) Thread.sleep(200)
            for ((i, step) in scene.steps.withIndex()) {
                if (sceneStop || !running) break
                update { it.copy(sceneRun = SceneRun(scene.id, i)) }
                error = try {
                    runStep(step, signInLater)
                    null
                } catch (e: SceneFailed) {
                    e.message
                } catch (e: AgentError) {
                    if (e.status == 401) update { it.copy(link = Link.Refused) }
                    e.message
                } catch (_: Exception) {
                    "The PC is not answering"
                }
                if (error != null) break
            }
            update { it.copy(sceneRun = null) }
            val word = when {
                sceneStop || !running -> "Stopped ${scene.name}"
                error != null -> "${scene.name} stopped: $error"
                else -> "Done: ${scene.name}"
            }
            messages.show(word)
            sceneDone(word)
        }
    }

    override fun stopScene() { sceneStop = true }

    /** Waits up to [seconds] for [ok] on the PC's state as the phone sees it now; false when it never came or the scene stopped. */
    private fun waitFor(seconds: Int, ok: (PcState) -> Boolean): Boolean {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) {
            if (sceneStop || !running) throw SceneFailed("Stopped")
            (ui.link as? Link.Online)?.state?.let { if (ok(it)) return true }
            Thread.sleep(400)
        }
        return false
    }

    private fun online(): Pair<Agent, PcState> {
        val link = ui.link as? Link.Online ?: throw SceneFailed("The PC is not answering")
        return agent(store.paired() ?: throw SceneFailed("Not paired"), link.address) to link.state
    }

    /** A step that needs the signed-in user: waits for the desktop, then retries while the PC's helper starts. */
    private fun asUser(call: (Agent) -> Unit) {
        if (!waitFor(USER_WAIT) { it.signedIn && it.logon.screen == null }) throw SceneFailed("Sign in on the PC")
        val end = System.currentTimeMillis() + USER_WAIT * 1000L
        while (true) {
            try {
                call(online().first)
                return
            } catch (e: AgentError) {
                if (e.status != 503 || System.currentTimeMillis() > end) throw e
            }
            if (sceneStop) throw SceneFailed("Stopped")
            Thread.sleep(1500)
        }
    }

    private fun runStep(step: Step, signInLater: Boolean) {
        when (step) {
            Step.Wake -> {
                if (ui.link is Link.Online) return
                startWake(autoSignIn = !signInLater)?.let { throw SceneFailed(it) }
                if (!waitFor(WAKE_WAIT + 10) { true }) throw SceneFailed("The PC did not wake")
            }
            Step.SignIn -> {
                if (!waitFor(USER_WAIT) { (it.signedIn && it.logon.screen == null) || it.logon.screen != null }) throw SceneFailed("The PC shows no sign-in screen")
                val (agent, state) = online()
                if (state.logon.screen == null) return
                if (state.logon.account == null) throw SceneFailed("Store the Windows password in Settings")
                agent.signIn(lock = false)
                if (!waitFor(USER_WAIT) { it.signedIn && it.logon.screen == null }) throw SceneFailed("Windows did not sign in")
            }
            is Step.Power -> if (step.action in USER_POWER) asUser { it.power(step.action) } else online().first.power(step.action)
            is Step.Volume -> asUser { it.volume(step.value) }
            is Step.Mute -> asUser { it.mute(step.on) }
            is Step.Media -> {
                // An app that starts with Windows takes a while to offer its media after sign-in.
                if (step.action == MediaAction.PLAY && !waitFor(30) { it.signedIn && it.media?.sessions?.isNotEmpty() == true })
                    throw SceneFailed("Nothing to play: start a music app with Windows or add a Launch step")
                asUser { it.media(step.action, null) }
            }
            is Step.Message -> asUser { it.message(step.text) }
            is Step.Say -> asUser { it.say(step.text) }
            is Step.Rise -> {
                val from = online().second.sound?.volume ?: 0
                var elapsed = 0
                while (true) {
                    val v = riseAt(from, step.to, step.seconds, elapsed)
                    asUser { it.volume(v) }
                    if (elapsed >= step.seconds) break
                    val end = System.currentTimeMillis() + 2000
                    while (System.currentTimeMillis() < end) { if (sceneStop || !running) throw SceneFailed("Stopped"); Thread.sleep(250) }
                    elapsed += 2
                }
            }
            is Step.Screen -> asUser { it.screen(step.on) }
            is Step.NightLight -> asUser { it.nightLight(step.on) }
            is Step.Hdr -> asUser { it.hdr(step.on) }
            is Step.Refresh -> asUser { it.refresh(step.hz) }
            is Step.Output -> asUser { it.output(step.id) }
            is Step.Launch -> asUser { it.runLaunch(step.id) }
            is Step.MicMute -> asUser { it.mic(null, step.on) }
            is Step.Keys -> asUser { it.inputOnce(listOf(Input.Key(step.mods, step.vk))) }
            is Step.Type -> asUser { it.inputOnce(listOf(Input.Text(step.text))) }
            is Step.Wait -> {
                val end = System.currentTimeMillis() + step.seconds * 1000L
                while (System.currentTimeMillis() < end) { if (sceneStop || !running) throw SceneFailed("Stopped"); Thread.sleep(250) }
            }
        }
    }

    override fun power(action: PowerAction) = control(Step.Power(action).label()) { it.power(action) }
    override fun keepAwake(minutes: Int) = control("keep the PC awake") { it.awake(minutes) }
    override fun setPlan(id: String) = control("change the power plan") { it.plan(id) }
    override fun setSchedule(rules: List<PowerRule>) = control("save the schedule") { it.schedule(rules) }
    override fun watchQuiet(quiet: Quiet?) = control(if (quiet == null) "stop watching" else "start watching") { it.quiet(quiet) }

    override fun storeLogon(password: String) {
        val link = ui.link as? Link.Online
        val p = store.paired()
        if (link == null || p == null) { update { it.copy(logonSave = Fetch.Failed("The PC is not answering")) }; return }
        update { it.copy(logonSave = Fetch.Loading) }
        work.execute {
            val f: Fetch<Unit> = try {
                agent(p, link.address).storeLogon(password)
                messages.show("Password stored on the PC")
                Fetch.Ready(Unit)
            } catch (e: AgentError) {
                Fetch.Failed(e.message)
            } catch (_: Exception) {
                Fetch.Failed("The PC is not answering")
            }
            update { it.copy(logonSave = f) }
        }
    }

    override fun logonSaveSeen() { update { it.copy(logonSave = Fetch.Off) } }
    override fun forgetLogon() = control("forget the password") { it.forgetLogon(); messages.show("Password removed from the PC") }
    override fun logonAuto(on: Boolean) = control("change the setting") { it.logonAuto(on) }

    override fun signIn() {
        val link = ui.link as? Link.Online ?: return
        val locked = link.state.logon.screen == LogonScreen.LOCKED
        if (ui.signingIn || store.paired() == null) return
        update { it.copy(signingIn = true) }
        control(if (locked) "unlock" else "sign in") {
            try {
                it.signIn(lock = false)
                messages.show(if (locked) "Unlocked" else "Signed in")
            } finally {
                update { u -> u.copy(signingIn = false) }
            }
        }
    }

    /** Until when a sign-in screen after the phone's own Wake is signed in by itself (when the PC allows it). */
    @Volatile private var signInAfterWake = 0L

    private fun signInAfterWake(link: Link.Online) {
        val s = link.state
        if (System.currentTimeMillis() > signInAfterWake || s.signedIn) return
        if (s.logon.account == null || !s.logon.afterRestart || s.logon.screen != LogonScreen.SIGN_IN) return
        signInAfterWake = 0
        val p = store.paired() ?: return
        work.execute {
            try {
                agent(p, link.address).signIn(lock = true)
                messages.show("Signed in and locked")
            } catch (e: AgentError) {
                messages.show(e.message)
            } catch (_: Exception) {
            }
        }
    }
    override fun setTimer(action: TimerAction, dueUnix: Long) = control("set the timer") { it.setTimer(action, dueUnix) }
    override fun cancelTimer() = control("cancel the timer") { it.cancelTimer() }
    override fun extendTimer() = control("add 15 minutes") { it.extendTimer(15) }
    override fun output(id: String) = control("change the output") { it.output(id) }
    override fun mute(muted: Boolean) = control("change mute") { it.mute(muted) }
    override fun media(action: MediaAction, session: String?) = control("control media") { it.media(action, session) }
    override fun screen(on: Boolean) = control(if (on) "turn the screen on" else "turn the screen off") { it.screen(on) }
    override fun hdr(on: Boolean) = control("change HDR") { it.hdr(on) }
    override fun refresh(hz: Int) = control("change the refresh rate") { it.refresh(hz) }
    override fun nightLight(on: Boolean) = control("change night light") { it.nightLight(on) }

    override fun appMute(id: String, muted: Boolean) = control("change mute") { it.appVolume(id, null, muted) }
    override fun addLaunch(kind: LaunchKind, name: String, target: String) = control("add the button") { it.addLaunch(kind, name, target) }
    override fun removeLaunch(id: String) = control("remove the button") { it.removeLaunch(id) }
    override fun openNow(kind: LaunchKind, target: String) = control("open on the PC") {
        it.call("POST", "/v1/launch/open", openBody(kind, target))
        messages.show("Opened on the PC")
    }
    override fun runLaunch(item: LaunchItem) = control("start ${item.name}") { it.runLaunch(item.id); messages.show("Started ${item.name}") }

    override fun loadChoices() = fetch({ u, f -> u.copy(choices = f) }) { it.launchChoices() }
    override fun loadInfo() = fetch({ u, f -> u.copy(info = f) }) { it.info() }

    override fun healthAlerts(on: Boolean) {
        store.healthAlerts(on)
        alerts.reset()
        ui = ui.copy(healthAlerts = on)
        if (on) alerts.observe(context, store, ui.link)
    }

    override fun loadHealth() {
        val state = (ui.link as? Link.Online)?.state
        val fingerprint = ui.paired?.fingerprint ?: return
        if (healthIssue(state) != null || ui.health == Fetch.Loading) return
        fetch({ u, f -> if (u.paired?.fingerprint == fingerprint) u.copy(health = f) else u }) {
            healthReport(String(it.call("GET", "/v1/health", readMs = 15000)))
        }
    }
    override fun studio(app: StudioApp, change: StudioItem?) {
        val link = ui.link as? Link.Online ?: return
        val p = store.paired() ?: return
        if (studioIssue(link.state) != null || ui.studio[app] == Fetch.Loading) return
        if (change != null && (change.action?.app != app || (ui.studio[app] as? Fetch.Ready)?.value?.contains(change) != true)) return
        ui = ui.copy(studio = ui.studio + (app to Fetch.Loading))
        work.execute {
            val result = try {
                val pc = agent(p, link.address)
                val path = "/v1/studio/${app.key}"
                if (change != null) {
                    pc.call("POST", path, change.confirmed(), readMs = 12000)
                    messages.show("Request sent. Check the app for any prompts.")
                }
                Fetch.Ready(studioItems(app, String(pc.call("GET", path, readMs = 12000))))
            } catch (e: AgentError) {
                if (e.status == 401) update { it.copy(link = Link.Refused) }
                Fetch.Failed(e.message)
            } catch (_: Exception) {
                Fetch.Failed("No answer from the PC. Refresh to check the current state.")
            }
            update { u -> if (u.paired?.fingerprint != p.fingerprint) u else u.copy(studio = u.studio + (app to result)) }
        }
    }

    override fun windowsList(list: WindowsList, change: WindowsItem?) {
        val link = ui.link as? Link.Online ?: return
        val p = store.paired() ?: return
        if (windowsIssue(link.state) != null || ui.windowsLists[list] == Fetch.Loading) return
        if (change != null && (ui.windowsLists[list] as? Fetch.Ready)?.value?.contains(change) != true) return
        ui = ui.copy(windowsLists = ui.windowsLists + (list to Fetch.Loading))
        work.execute {
            val result = try {
                val rows = agent(p, link.address).windowsList(list, change)
                if (change != null) messages.show("Windows accepted the request")
                Fetch.Ready(rows)
            } catch (e: AgentError) {
                if (e.status == 401) update { it.copy(link = Link.Refused) }
                Fetch.Failed(e.message)
            } catch (_: Exception) {
                Fetch.Failed("No answer from the PC. Refresh to check the current state.")
            }
            update { u ->
                if (u.paired?.fingerprint != p.fingerprint) u else u.copy(windowsLists = u.windowsLists + (list to result))
            }
        }
    }

    override fun restoreSettings(file: SettingsFile) {
        val before = ui.scenes
        val list = file.scenes.map { it.copy(id = Scenes.newId(), at = null, trigger = null) }
        store.scenes(list)
        store.hotkeys(file.keys)
        store.speed(file.speed)
        store.lockMedia(file.lockMedia)
        store.muteListening(file.mute)
        file.health?.let { healthAlerts(it) }
        store.paired()?.let { p ->
            val games = GameSettings(context, p.fingerprint)
            file.profiles?.let(games::replaceProfiles)
            file.steamAlerts?.let { enabled ->
                if (!games.watch(SteamLibrary(false, emptyList(), false, emptyMap()), enabled))
                    messages.show("Enable Steam alerts from Games")
            }
        }
        update { it.copy(scenes = list, hotkeys = file.keys, speed = file.speed, lockMedia = file.lockMedia) }
        Outside.refresh(context, list)
        Alarms.arm(context, list, before)
        HomeWatch.arm(context, list)
    }

    override fun network(action: String, ip: String) = fetch({ u, f -> u.copy(network = f) }) { pc ->
        val body = if (action == "ping") Json.obj("action" to action, "ip" to ip) else Json.obj("action" to action)
        org.json.JSONObject(String(pc.call("POST", "/v1/network", body, readMs = 26000)))
    }

    override fun recap() = fetch({ u, f -> u.copy(recap = f) }) { pc ->
        val pin = checkNotNull(store.paired()).fingerprint
        val data = org.json.JSONObject(String(pc.call("GET", "/v1/journal")))
        val result = recentEvents(store.lastRecap(pin), data, pc.history().events)
        if (store.paired()?.fingerprint == pin) store.lastRecap(pin, result.until)
        result
    }

    override fun selfTest() = fetch({ u, f -> u.copy(checks = f) }) { pc ->
        testCapabilities { path -> pc.call("GET", path, readMs = 4000) }
    }

    override fun panic() = control("lock the PC") { pc ->
        val muted = runCatching { pc.mute(true) }.isSuccess
        pc.power(PowerAction.LOCK)
        if (!muted) messages.show("Lock requested. Could not mute speakers.")
    }

    override fun audit() = fetch({ u, f -> u.copy(audit = f) }) { pc ->
        org.json.JSONObject(String(pc.call("GET", "/v1/audit")))
    }

    override fun desk(command: String?) = fetch({ u, f -> u.copy(desk = f) }) { pc ->
        org.json.JSONObject(String(pc.call(if (command == null) "GET" else "POST", "/v1/desk", command)))
    }

    override fun storage(backup: Boolean, command: String?) {
        val path = if (backup) "/v1/backup" else "/v1/cleanup"
        fetch({ u, f -> u.copy(storage = f) }) { pc ->
            if (command != null) pc.call("POST", path, command)
            org.json.JSONObject(String(pc.call("GET", path)))
        }
    }

    private var readingRepairs = false
    override fun repairs(change: RepairChoice?) {
        val link = ui.link as? Link.Online ?: return
        val p = store.paired() ?: return
        if (!running || readingRepairs || repairIssue(link.state) != null) return
        val current = (ui.repairs as? Fetch.Ready)?.value
        if (change != null && current?.allows(change) != true) return
        readingRepairs = true
        if (current?.active == null) ui = ui.copy(repairs = Fetch.Loading)
        work.execute {
            val result = try {
                val pc = agent(p, link.address)
                val call = pc.call(if (change == null) "GET" else "POST", "/v1/repairs", change?.confirmed(), readMs = 12000)
                Fetch.Ready(parseRepairReport(String(call)))
            } catch (e: AgentError) {
                if (e.status == 401) update { it.copy(link = Link.Refused) }
                Fetch.Failed(e.message)
            } catch (_: Exception) {
                Fetch.Failed("The PC may still be working. Refresh after it reconnects.")
            }
            main.post {
                readingRepairs = false
                if (ui.paired?.fingerprint == p.fingerprint) ui = ui.copy(repairs = result)
            }
        }
    }

    override fun devices(change: PcDevice?) {
        val link = ui.link as? Link.Online ?: return
        val p = store.paired() ?: return
        if (devicesIssue(link.state) != null || ui.devices == Fetch.Loading) return
        if (change != null && (ui.devices as? Fetch.Ready)?.value?.allows(change) != true) return
        ui = ui.copy(devices = Fetch.Loading)
        work.execute {
            val result = try {
                val pc = agent(p, link.address)
                if (change != null) {
                    pc.call("POST", "/v1/devices", change.confirmed(), readMs = 12000)
                    messages.show("Windows accepted the request. Refresh to check the result.")
                }
                Fetch.Ready(parseDevices(String(pc.call("GET", "/v1/devices", readMs = 12000))))
            } catch (e: AgentError) {
                if (e.status == 401) update { it.copy(link = Link.Refused) }
                Fetch.Failed(e.message)
            } catch (_: Exception) {
                Fetch.Failed("No answer from the PC. Refresh to check the current state.")
            }
            update { u -> if (u.paired?.fingerprint != p.fingerprint) u else u.copy(devices = result) }
        }
    }

    override fun loadMonitors() = readMonitors(null)
    override fun setMonitor(id: String, control: String, value: Int) = readMonitors(monitorChange(id, control, value))

    private fun readMonitors(change: String?) {
        val link = ui.link as? Link.Online ?: return
        val p = store.paired() ?: return
        if (monitorRequirement(link.state) != null || ui.monitorBusy) return
        ui = ui.copy(monitorBusy = true, monitors = if (ui.monitors is Fetch.Ready) ui.monitors else Fetch.Loading)
        work.execute {
            val result = try {
                val pc = agent(p, link.address)
                if (change != null) pc.call("PUT", "/v1/monitors", change, readMs = 10000)
                Fetch.Ready(pc.monitors())
            } catch (e: AgentError) {
                if (e.status == 401) update { it.copy(link = Link.Refused) }
                Fetch.Failed(e.message)
            } catch (_: Exception) {
                Fetch.Failed("The PC is not answering")
            }
            update { it.copy(monitors = if (it.paired?.fingerprint == p.fingerprint) result else Fetch.Off, monitorBusy = false) }
        }
    }

    override fun color(profile: String?) {
        val state = (ui.link as? Link.Online)?.state ?: return
        if (ui.color == Fetch.Loading || !state.signedIn || !agentAtLeast(state.version, COLOR_AGENT)) return
        val request = profile?.let { (ui.color as? Fetch.Ready)?.value?.choose(it) ?: return }
        fetch<DisplayColor>({ u, f -> u.copy(color = f) }) {
            DisplayColor.parse(String(it.call(if (request == null) "GET" else "PUT", "/v1/display/color", request)))
        }
    }

    private var processesBusy = false

    override fun processes(action: ProcessAction?) {
        val state = (ui.link as? Link.Online)?.state ?: return
        if (processesBusy || !state.signedIn || state.logon.screen != null || !agentAtLeast(state.version, PROCESSES_AGENT)) return
        processesBusy = true
        fetch<Processes>({ u, f ->
            processesBusy = f == Fetch.Loading
            if (f is Fetch.Ready) f.value.message?.let { messages.show(it) }
            u.copy(processes = f)
        }) { it.processes(action) }
    }

    private var modesBusy = false
    override fun modes(change: ModeChange?) {
        val state = (ui.link as? Link.Online)?.state ?: return
        if (modesBusy || !state.signedIn || !agentAtLeast(state.version, MODES_AGENT)) return
        modesBusy = true
        fetch<DisplayModes>({ u, f ->
            modesBusy = f == Fetch.Loading
            u.copy(modes = f)
        }) { it.modes(change) }
    }

    override fun loadHistory() = fetch({ u, f -> u.copy(history = f) }) { it.history() }
    // Quiet: a failed read keeps the last one, the page reads again in a moment.
    private val keyboardTick = object : Runnable {
        override fun run() { loadKeyboard(); main.postDelayed(this, 3000) }
    }
    override fun openKeyboard() { main.removeCallbacks(keyboardTick); keyboardTick.run() }
    override fun closeKeyboard() { main.removeCallbacks(keyboardTick) }

    private val foregroundTick = object : Runnable {
        override fun run() {
            val link = ui.link as? Link.Online
            val p = store.paired()
            if (link != null && p != null) work.execute {
                runCatching { agent(p, link.address).foreground() }.onSuccess { f -> update { it.copy(foreground = f) } }
            }
            main.postDelayed(this, 3000)
        }
    }
    private var watchingWindows = false
    @Volatile private var windowEpoch = 0
    private val windowTick = Runnable { readWindows(null) }

    private fun pauseWindows() {
        windowEpoch++
        main.removeCallbacks(windowTick)
        ui = ui.copy(windows = Fetch.Off, windowBusy = false)
    }

    override fun watchWindows(on: Boolean) {
        watchingWindows = on
        pauseWindows()
        if (on && running) readWindows(null)
    }

    override fun windowChange(id: String, action: WindowAction, monitor: String?) {
        val desktop = (ui.windows as? Fetch.Ready)?.value ?: return
        if (ui.windowBusy || desktop.windows.none { it.id == id }) return
        readWindows(action.body(id, monitor))
    }

    private fun readWindows(change: String?) {
        if (!watchingWindows || !running) return
        val link = ui.link as? Link.Online ?: return
        if (windowsRequirement(link.state) != null) return
        val pc = ui.paired ?: return
        val epoch = ++windowEpoch
        main.removeCallbacks(windowTick)
        if (change != null) ui = ui.copy(windowBusy = true)
        else if (ui.windows !is Fetch.Ready) ui = ui.copy(windows = Fetch.Loading)
        work.execute {
            if (epoch != windowEpoch || !running) return@execute
            val result = runCatching {
                val bytes = agent(pc, link.address).call(if (change == null) "GET" else "POST", "/v1/windows", change)
                desktopWindows(String(bytes))
            }
            main.post {
                if (epoch != windowEpoch || !running) return@post
                val error = result.exceptionOrNull()
                val problem = (error as? AgentError)?.message ?: "The PC is not answering"
                if (error is AgentError && error.status == 401) {
                    ui = ui.copy(link = Link.Refused, windows = Fetch.Off, windowBusy = false)
                    return@post
                }
                if (error != null && change != null) messages.show(problem)
                ui = ui.copy(windowBusy = false, windows = result.fold({ Fetch.Ready(it) }, { Fetch.Failed(problem) }))
                if (result.isSuccess || change != null) main.postDelayed(windowTick, if (change == null) 3000L else 650L)
            }
        }
    }

    override fun openForeground() { main.removeCallbacks(foregroundTick); foregroundTick.run() }
    override fun closeForeground() { main.removeCallbacks(foregroundTick) }

    override fun saveHotkeys(scope: String, list: List<Hotkey>) {
        val all = (ui.hotkeys + (scope to list)).filterValues { it.isNotEmpty() }
        store.hotkeys(all)
        update { it.copy(hotkeys = all) }
    }

    override fun loadKeyboard() {
        val link = ui.link as? Link.Online ?: return
        val p = store.paired() ?: return
        work.execute { runCatching { agent(p, link.address).keyboard() }.onSuccess { k -> update { it.copy(keyboard = k) } } }
    }
    override fun setLayout(id: String) = control("switch the layout") { a ->
        a.layout(id)
        Thread.sleep(300)
        val k = a.keyboard(); update { it.copy(keyboard = k) }
    }
    // Reads the history again after the change, so the list shows what Windows now says.
    override fun setWakeDevice(name: String, armed: Boolean) = control("change the device") {
        it.wakeDevice(name, armed)
        val h = it.history()
        update { u -> u.copy(history = Fetch.Ready(h)) }
    }

    private fun <T> fetch(set: (Ui, Fetch<T>) -> Ui, get: (Agent) -> T) {
        val link = ui.link as? Link.Online
        val p = store.paired()
        if (link == null || p == null) { update { set(it, Fetch.Failed("The PC is not answering")) }; return }
        update { set(it, Fetch.Loading) }
        work.execute {
            val f: Fetch<T> = try {
                Fetch.Ready(get(agent(p, link.address)))
            } catch (e: AgentError) {
                if (e.status == 401) update { it.copy(link = Link.Refused) }
                Fetch.Failed(e.message)
            } catch (_: Exception) {
                Fetch.Failed("The PC is not answering")
            }
            update { set(it, f) }
        }
    }

    /** Tells the PC's tray when the relay last answered, or that it is gone, once per change. */
    private fun reportRelay(a: Agent) {
        val relay = store.relay()
        if (relay == null) {
            if (store.relayDrop()) runCatching { a.relayForgotten() }.onSuccess { store.relayDropped() }
            return
        }
        val seen = store.relaySeen()
        if (seen == 0L || seen == store.relayReported()) return
        runCatching { a.relaySeen(relay.name, seen) }.onSuccess { store.relayReported(seen) }
    }

    private val appWanted = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val appSending = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Like [volume]: the newest value of each app's slider, one request at a time. */
    override fun appVolume(id: String, value: Int) {
        appWanted[id] = value
        if (!appSending.compareAndSet(false, true)) return
        if (ui.link !is Link.Online || store.paired() == null) {
            appWanted.clear(); appSending.set(false); messages.show("The PC is not answering"); return
        }
        control("change the volume") { a ->
            do {
                try {
                    while (true) {
                        val (k, v) = appWanted.entries.firstOrNull()?.toPair() ?: break
                        try { a.appVolume(k, v, null) } finally { appWanted.remove(k, v) }
                    }
                } finally { appSending.set(false) }
                // A value that came after the last send and before the flag dropped.
            } while (appWanted.isNotEmpty() && appSending.compareAndSet(false, true))
        }
    }

    private val volumeWanted = java.util.concurrent.atomic.AtomicInteger(-1)

    /** Sends only the newest value while a slider moves, one request at a time. */
    override fun volume(value: Int) {
        if (volumeWanted.getAndSet(value) != -1) return
        control("change the volume") { a ->
            while (true) {
                val v = volumeWanted.get()
                if (v == -1) break
                try { a.volume(v) } finally { volumeWanted.compareAndSet(v, -1) }
            }
        }
    }

    private val inputLink = AtomicReference<InputLink?>()
    /** A touchpad or keyboard page is open: the stream is kept open, and opened again when it drops or the app comes back. */
    @Volatile private var inputWanted = false
    /** Bumped whenever the stream is opened or closed on purpose, so an older retry stops. */
    private val inputSession = java.util.concurrent.atomic.AtomicInteger()

    override fun openInput() {
        inputWanted = true
        connectInput(inputSession.incrementAndGet(), 0)
    }

    private fun connectInput(session: Int, attempt: Int) {
        val link = ui.link as? Link.Online
        val p = store.paired()
        val token = store.token()
        if (link == null || p == null || token == null) { update { it.copy(input = InputStatus.Failed("The PC is not answering")) }; return }
        if (!link.state.signedIn) { update { it.copy(input = InputStatus.Failed("Sign in on the PC")) }; return }
        val l = InputLink(link.address, p.port, p.fingerprint, token, store.tunnel(p, link.address))
        l.onRefused = { refused -> update { if (inputLink.get() === l && it.inputRefused != refused) it.copy(inputRefused = refused) else it } }
        inputLink.getAndSet(l)?.close()
        update { it.copy(input = if (attempt == 0) InputStatus.Connecting else InputStatus.Reconnecting, inputRefused = false) }
        work.execute {
            var opened = false
            var final = false
            val why = try {
                l.run(onOpen = { opened = true; update { if (inputLink.get() === l) it.copy(input = InputStatus.Ready) else it } })
                null
            } catch (e: AgentError) {
                if (e.status == 401) update { it.copy(link = Link.Refused) }
                final = true
                e.message
            } catch (e: Exception) {
                e.message ?: "The input stream to the PC dropped"
            }
            // Closed on purpose, or replaced by a newer stream: nothing to do.
            if (!inputLink.compareAndSet(l, null)) return@execute
            if (why == null) { update { it.copy(input = InputStatus.Off) }; return@execute }
            val next = if (opened) 1 else attempt + 1
            val wait = if (final) null else InputRetry.delayMs(next)
            if (wait == null) { update { it.copy(input = InputStatus.Failed(why), inputRefused = false) }; return@execute }
            update { it.copy(input = InputStatus.Reconnecting, inputRefused = false) }
            Thread.sleep(wait)
            if (inputWanted && inputSession.get() == session && inputLink.get() == null) connectInput(session, next)
        }
    }

    /** The app went away: the stream closes, but comes back with the app if a touchpad or keyboard page is still open. */
    private fun pauseInput() {
        inputSession.incrementAndGet()
        inputLink.getAndSet(null)?.close()
        update { it.copy(input = InputStatus.Off, inputRefused = false) }
    }

    /** The PC answers again: a wanted stream that is not open (dropped, given up, or paused with the app) is opened. */
    private fun resumeInput() {
        if (inputWanted && inputLink.get() == null && ui.input != InputStatus.Reconnecting) connectInput(inputSession.incrementAndGet(), 0)
    }

    override fun closeInput() {
        inputWanted = false
        inputSession.incrementAndGet()
        inputLink.getAndSet(null)?.close()
        update { it.copy(input = InputStatus.Off, inputRefused = false) }
    }

    override fun input(input: Input) {
        inputLink.get()?.send(input)
        ui.recording?.let { r -> update { it.copy(recording = recordInto(r, input)) } }
    }

    override fun record() { update { it.copy(recording = emptyList()) } }

    override fun seek(session: String, ms: Long) = control("seek") { it.seek(session, ms) }
    override fun setMediaSleep(minutes: Int?) = control("set the media sleep timer") { it.mediaSleep(minutes) }
    override fun nightSchedule(time: NightSchedule?) = control("schedule night light") { it.nightSchedule(time) }
    override fun setNightLimit(limit: NightLimit?) = control("set the night limit") { it.nightLimit(limit) }
    override fun setMic(volume: Int?, muted: Boolean?) = control("change the microphone") { it.mic(volume, muted) }
    override fun setMicInput(id: String) = control("switch the microphone") { it.micInput(id) }
    override fun message(text: String) = control("show the message") { it.message(text); messages.show("On the PC's screen") }
    override fun say(text: String) = control("say it") { it.say(text) }
    override fun addReminder(text: String, atUnix: Long, countdown: Boolean) =
        control(if (countdown) "start the countdown" else "set the reminder") { it.addReminder(text, atUnix, countdown) }
    override fun removeReminder(id: String) = control("remove it") { it.removeReminder(id) }

    override fun saveSoundScene() {
        val sound = (ui.link as? Link.Online)?.state?.sound ?: return
        val out = sound.outputs.firstOrNull { it.isDefault }
        val steps = listOfNotNull(out?.let { Step.Output(it.id, it.name) }, Step.Volume(sound.volume), Step.Mute(sound.muted),
            sound.mic?.let { Step.MicMute(it.muted) })
        saveScene(Scene(Scenes.newId(), "Sound: ${out?.name?.substringBefore(" (") ?: "${sound.volume} %"}", steps))
        messages.show("Saved as a scene")
    }

    override fun lockMedia(on: Boolean) {
        store.lockMedia(on)
        update { it.copy(lockMedia = on) }
    }

    override fun stopRecording(name: String?) {
        val steps = ui.recording.orEmpty()
        update { it.copy(recording = null) }
        if (name != null && steps.isNotEmpty()) saveScene(Scene(Scenes.newId(), name, steps, pinned = false))
    }

    override fun speed(value: Float) {
        store.speed(value)
        update { it.copy(speed = value) }
    }

    override fun unpair() {
        ListenService.stop(context)
        CarAudio.disable()
        Watch.off(context)
        val link = ui.link as? Link.Online
        val p = store.paired()
        work.execute {
            if (link != null && p != null) runCatching { agent(p, link.address).unpair() }
            store.forget()
            CameraService.follow(context)
            synchronized(GameWatch) { GameWatch.stop(context) }
            stop()
            update { Ui(null, Link.Checking, atHome = false) }
        }
    }

    /** True when one of the phone's networks (also the one under a VPN such as Tailscale) holds the PC's home address. */
    private fun atHome(p: Paired?): Boolean = home(context, p)

    companion object {
        /** On the PC's home network now: one of the phone's networks has an address in the PC's home subnet. */
        fun home(context: Context, p: Paired?): Boolean {
            val home = p?.home?.let { runCatching { InetAddress.getByName(it) }.getOrNull() } as? Inet4Address ?: return false
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
            // Every network the phone has, so Wi-Fi counts while Tailscale's VPN is the active one.
            @Suppress("DEPRECATION") val nets = cm.allNetworks
            return nets.any { n ->
                cm.getLinkProperties(n)?.linkAddresses.orEmpty().any { la ->
                    val a = la.address as? Inet4Address ?: return@any false
                    sameSubnet(a, home, la.prefixLength)
                }
            }
        }

        const val WAKE_WAIT = 60
        /** How long a scene waits for Windows to show the sign-in screen, sign in, or start the desktop. */
        const val USER_WAIT = 90
        /** Power actions on the signed-in user's session. */
        val USER_POWER = setOf(PowerAction.LOCK, PowerAction.SIGN_OUT, PowerAction.SWITCH_USER)
        const val ART_PX = 384

        fun sameSubnet(a: Inet4Address, b: Inet4Address, prefix: Int): Boolean {
            if (prefix !in 1..32) return false
            val x = java.nio.ByteBuffer.wrap(a.address).int
            val y = java.nio.ByteBuffer.wrap(b.address).int
            val mask = if (prefix == 32) -1 else (-1 shl (32 - prefix))
            return (x and mask) == (y and mask)
        }
    }
}

/** Finds the paired agent on the home network by DNS-SD (`_pcagent._tcp`, TXT `fp` = start of its fingerprint). */
class Finder(private val context: Context) {
    fun find(fp: String, timeoutMs: Long): String? {
        val nsd = context.getSystemService(NsdManager::class.java) ?: return null
        val found = AtomicReference<String?>()
        val done = CountDownLatch(1)
        val exec = Executors.newSingleThreadExecutor()
        val callbacks = ArrayList<NsdManager.ServiceInfoCallback>()
        val discovery = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) {
                val cb = object : NsdManager.ServiceInfoCallback {
                    override fun onServiceUpdated(s: NsdServiceInfo) {
                        val txt = s.attributes["fp"]?.let { String(it) }
                        val host = s.hostAddresses.firstOrNull { it is Inet4Address }?.hostAddress
                        if (txt == fp && host != null && found.compareAndSet(null, host)) done.countDown()
                    }
                    override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {}
                    override fun onServiceLost() {}
                    override fun onServiceInfoCallbackUnregistered() {}
                }
                synchronized(callbacks) { callbacks += cb }
                runCatching { nsd.registerServiceInfoCallback(info, exec, cb) }
            }
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { done.countDown() }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }
        try {
            nsd.discoverServices("_pcagent._tcp", NsdManager.PROTOCOL_DNS_SD, discovery)
            done.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
        } finally {
            runCatching { nsd.stopServiceDiscovery(discovery) }
            synchronized(callbacks) { callbacks.forEach { runCatching { nsd.unregisterServiceInfoCallback(it) } } }
            exec.shutdown()
        }
        return found.get()
    }
}
