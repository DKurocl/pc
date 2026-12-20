package ua.olex.pc

import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import java.io.StringReader
import java.io.StringWriter

/** What PC Agent reports (`GET /v1/state` and each `/v1/events` line), as protocol/fixtures/state.json shows it. */
data class PcState(
    val name: String,
    val version: String,
    val signedIn: Boolean,
    val wake: Wake,
    val addresses: Addresses,
    val timer: Timer?,
    val sound: Sound?,
    val media: Media?,
    val display: Display? = null,
    val launch: List<LaunchItem> = emptyList(),
    /** Read only while a phone listens on the events stream; null until the first reading. */
    val monitor: Monitor? = null,
    val logon: Logon = Logon(null, null, false),
    val power: PowerState = PowerState(null, emptyList(), null),
    /** The night volume limit (M13a), kept on the PC. */
    val nightLimit: NightLimit? = null,
    /** When the media sleep timer pauses the media (Unix seconds). */
    val mediaSleep: Long? = null,
    /** Reminders and countdowns waiting on the PC (M13b), soonest first. */
    val reminders: List<Reminder> = emptyList(),
    val nightSchedule: NightSchedule? = null,
)

/** A reminder shows on the PC's screen at [atUnix]; a countdown shows at once and counts down to it (M13b). */
data class Reminder(val id: String, val text: String, val atUnix: Long, val countdown: Boolean)

const val COLOR_AGENT = "1.16.0"
const val NIGHT_AGENT = "1.16.0"

data class NightSchedule(val from: Int, val to: Int) {
    fun json() = Json.obj("from" to from, "to" to to)
}

/** Cap the PC volume from [from] to [to] in local minutes, including intervals across midnight. */
data class NightLimit(val from: Int, val to: Int, val max: Int) {
    fun json(): String = org.json.JSONObject().put("from", from).put("to", to).put("max", max).toString()
}

/** The default microphone (M13a). */
data class Mic(val inputs: List<Output>, val volume: Int, val muted: Boolean)

/** Keep awake and Windows' power plans (M11a), the weekly schedule and the watch for quiet (M11b). */
data class PowerState(
    val awakeUntil: Long?, val plans: List<PowerPlan>, val plan: String?,
    val schedule: List<PowerRule> = emptyList(), val quiet: Quiet? = null,
)
data class PowerPlan(val id: String, val name: String)

/** The PC sleeps, shuts down or restarts at [at] (its days are never empty here). */
data class PowerRule(val at: At, val action: TimerAction) {
    fun title() = "${action.label} at ${"%02d:%02d".format(at.hour, at.minute)}"
}

/** Whether PC Agent's [version] ("1.11.0") is at least [want]; an unreadable version counts as old. */
fun agentAtLeast(version: String?, want: String): Boolean {
    fun parts(v: String): List<Int>? = v.split('.').map { it.toIntOrNull() ?: return null }
    val have = version?.let(::parts) ?: return false
    val need = parts(want) ?: return false
    for (i in 0 until maxOf(have.size, need.size)) {
        val a = have.getOrElse(i) { 0 }; val b = need.getOrElse(i) { 0 }
        if (a != b) return a > b
    }
    return true
}

/** The agent that reads the hold frame (07) for a pinch. */
const val HOLD_AGENT = "1.11.0"

/** GET /v1/foreground (M12b): the app in front, [exe] being its program file name in lower case. */
data class Foreground(val exe: String, val name: String, val title: String)

/** GET /v1/keyboard (M12a): the lock keys and keyboard layouts on the PC, [layout] being the app in front's. */
data class KeyboardState(val caps: Boolean, val num: Boolean, val layout: String?, val layouts: List<KeyboardLayout>)
data class KeyboardLayout(val id: String, val name: String)

/** GET /v1/power/history (M11c): the last week, newest first; what keeps the PC awake; the devices that may wake it. */
data class PowerHistory(val events: List<PowerEvent>, val holders: List<AwakeHolder>, val wakeDevices: List<WakeDevice>)

enum class EventKind(val wire: String, val label: String) {
    BOOT("boot", "Started"), SHUTDOWN("shutdown", "Shut down"), CRASH("crash", "Went off without shutting down"),
    SLEEP("sleep", "Slept"), WAKE("wake", "Woke");
    companion object { fun of(wire: String) = entries.firstOrNull { it.wire == wire } }
}

enum class By(val wire: String, val label: String) {
    PHONE("phone", "from the phone"), TIMER("timer", "by the timer"), SCHEDULE("schedule", "by the schedule"), QUIET("quiet", "when it went quiet");
    companion object { fun of(wire: String) = entries.firstOrNull { it.wire == wire } }
}

data class PowerEvent(val at: Long, val kind: EventKind, val by: By?, val source: String?)

/** Something holding the PC ([kind] system, awaymode or execution) or its screen (display) awake. */
data class AwakeHolder(val kind: String, val who: String, val reason: String?)

data class WakeDevice(val name: String, val armed: Boolean, val network: Boolean)

/** Sleep or shut down when downloads finish, work finishes and nobody touched the PC for [idleMinutes]. */
data class Quiet(val action: TimerAction, val downloads: Boolean, val work: Boolean, val idleMinutes: Int?) {
    fun line(): String {
        val parts = listOfNotNull("downloads finish".takeIf { downloads }, "work finishes".takeIf { work },
            idleMinutes?.let { "nobody has used it for ${minutes(it)}" })
        val joined = if (parts.size <= 1) parts.joinToString() else parts.dropLast(1).joinToString(", ") + " and " + parts.last()
        return "${action.doing} when $joined"
    }

    companion object {
        fun minutes(m: Int) = if (m % 60 == 0) "${m / 60} h" else "$m min"
    }
}

/** Signing in from the phone (SPEC.md 1.13). */
data class Logon(
    /** The Windows account whose password the PC keeps, if one is stored. */
    val account: String?,
    /** The screen PC Agent's sign-in tile sits on now, if the PC shows one. */
    val screen: LogonScreen?,
    /** Sign in by itself after a restart or Wake from the phone, then lock at once. */
    val afterRestart: Boolean,
)

enum class LogonScreen { SIGN_IN, LOCKED }

/** Monitoring (SPEC.md 1.10). Sizes in bytes, rates in bytes a second. */
data class Monitor(
    val cpuLoad: Int, val memoryUsed: Long, val memoryTotal: Long, val gpu: Gpu?, val disks: List<Disk>,
    val netDown: Long, val netUp: Long, val uptime: Long, val batteries: List<Battery>,
    val mains: Boolean? = null,
    val updateRestart: Boolean? = null,
)
data class Gpu(
    val name: String, val load: Int, val temp: Int, val vramUsed: Long, val vramTotal: Long,
    val fan: Int? = null, val milliwatts: Long? = null, val throttled: Boolean? = null,
)
data class Disk(val name: String, val label: String, val used: Long, val total: Long)
data class Battery(val name: String, val level: Int)
/** The PC info page. */
data class PcInfo(val cpu: String, val gpu: String, val board: String, val memory: Long, val windows: String, val agent: String)

data class Wake(val ready: Boolean, val missing: List<String>, val mac: String, val broadcast: String?)
data class Addresses(val home: String?, val tailscale: String?, val port: Int)
data class Output(val id: String, val name: String, val isDefault: Boolean)
data class Sound(val outputs: List<Output>, val volume: Int, val muted: Boolean, val apps: List<AppVolume> = emptyList(), val mic: Mic? = null)
/** An app in the PC's volume mixer (SPEC.md 1.7); [id] is its program path, or `system`. */
data class AppVolume(val id: String, val name: String, val volume: Int, val muted: Boolean)

/** A Launch button (SPEC.md 1.8), kept on the PC. */
enum class LaunchKind(val wire: String, val label: String) {
    APP("app", "Program"), STEAM("steam", "Steam game"), LINK("link", "Link"), PLACE("place", "Windows");
    companion object { fun of(wire: String) = entries.firstOrNull { it.wire == wire } }
}
data class LaunchItem(val id: String, val kind: LaunchKind, val name: String, val target: String)
/** What can go on a button: the PC's Start menu programs and its installed Steam games. */
data class LaunchChoice(val name: String, val target: String)
data class LaunchChoices(val apps: List<LaunchChoice>, val games: List<LaunchChoice>)
data class Session(
    val id: String, val app: String, val title: String, val artist: String, val playing: Boolean,
    val canPlayPause: Boolean, val canNext: Boolean, val canPrevious: Boolean, val art: String?,
    /** Where it was at [updatedMs] (Unix milliseconds) and how long it is, when the app tells (M13a). */
    val positionMs: Long? = null, val durationMs: Long? = null, val updatedMs: Long? = null, val canSeek: Boolean = false,
) {
    /** Where it is at [nowMs]: still while paused, moving on while playing, never past the end. */
    fun positionAt(nowMs: Long): Long? {
        val p = positionMs ?: return null
        val moved = if (playing && updatedMs != null) (nowMs - updatedMs).coerceAtLeast(0) else 0
        return (p + moved).coerceAtMost(durationMs ?: Long.MAX_VALUE)
    }
}
data class Media(val sessions: List<Session>, val current: String?)

/** The monitor (SPEC.md 1.5). [hdr] is null without HDR; [nightLight] is null when the agent does not know Windows' format. */
data class Display(
    val monitor: String, val screenOn: Boolean, val hdr: Boolean?, val width: Int, val height: Int, val refresh: Int,
    val rates: List<Int>, val nightLight: Boolean?,
)

enum class TimerAction(val wire: String, val label: String, val doing: String) {
    SLEEP("sleep", "Sleep", "Sleeps"), SHUTDOWN("shutdown", "Shut down", "Shuts down"), RESTART("restart", "Restart", "Restarts");
    companion object { fun of(wire: String) = entries.firstOrNull { it.wire == wire } }
}

data class Timer(val action: TimerAction, val dueUnix: Long)

enum class PowerAction(val wire: String) {
    SLEEP("sleep"), RESTART("restart"), SHUTDOWN("shutdown"), LOCK("lock"), SIGN_OUT("signout"), SWITCH_USER("switchuser"), FIRMWARE("firmware")
}
/** [PLAY] only plays, for an alarm scene; it needs agent [PLAY_AGENT]. */
enum class MediaAction(val wire: String) { PLAY_PAUSE("playpause"), NEXT("next"), PREVIOUS("previous"), PLAY("play") }

/** The first agent that knows media "play", messages, speech and reminders (M13b). */
const val PLAY_AGENT = "1.14.0"
const val AUDIO_AGENT = "1.15.0"
const val MIRROR_AGENT = "1.16.0"

/** A refusal from the agent: `{ "error": ..., "message": ... }` with its HTTP status. */
class AgentError(val status: Int, val code: String, override val message: String) : Exception(message)

object Json {
    fun state(text: String): PcState = JsonReader(StringReader(text)).use { r ->
        var pc: Triple<String, String, Boolean>? = null
        var wake: Wake? = null
        var addresses: Addresses? = null
        var timer: Timer? = null
        var sound: Sound? = null
        var media: Media? = null
        var display: Display? = null
        var launch = emptyList<LaunchItem>()
        var monitor: Monitor? = null
        var logon = Logon(null, null, false)
        var power = PowerState(null, emptyList(), null)
        var nightSchedule: NightSchedule? = null
        var nightLimit: NightLimit? = null
        var mediaSleep: Long? = null
        var reminders = emptyList<Reminder>()
        r.obj { key ->
            when (key) {
                "pc" -> {
                    var name = ""; var version = ""; var signedIn = false
                    r.obj { when (it) { "name" -> name = r.nextString(); "version" -> version = r.nextString(); "signedIn" -> signedIn = r.nextBoolean(); else -> r.skipValue() } }
                    pc = Triple(name, version, signedIn)
                }
                "wake" -> wake = r.orNull {
                    var ready = false; var missing = emptyList<String>(); var mac = ""; var broadcast: String? = null
                    r.obj { when (it) {
                        "ready" -> ready = r.nextBoolean(); "missing" -> missing = r.strings(); "mac" -> mac = r.nextString()
                        "broadcast" -> broadcast = r.stringOrNull(); else -> r.skipValue() } }
                    Wake(ready, missing, mac, broadcast)
                }
                "addresses" -> addresses = r.orNull {
                    var home: String? = null; var tailscale: String? = null; var port = 0
                    r.obj { when (it) { "home" -> home = r.stringOrNull(); "tailscale" -> tailscale = r.stringOrNull(); "port" -> port = r.nextInt(); else -> r.skipValue() } }
                    Addresses(home, tailscale, port)
                }
                "timer" -> timer = r.orNull {
                    var action: TimerAction? = null; var due = 0L
                    r.obj { when (it) { "action" -> action = TimerAction.of(r.nextString()); "dueUnix" -> due = r.nextLong(); else -> r.skipValue() } }
                    action?.let { Timer(it, due) }
                }
                "sound" -> sound = r.orNull {
                    var outputs = emptyList<Output>(); var volume = 0; var muted = false; var apps = emptyList<AppVolume>(); var mic: Mic? = null
                    r.obj { when (it) {
                        "outputs" -> outputs = r.list { output(r) }
                        "mic" -> mic = r.orNull {
                            var inputs = emptyList<Output>(); var v = 0; var m = false
                            r.obj { k -> when (k) { "inputs" -> inputs = r.list { output(r) }; "volume" -> v = r.nextInt(); "muted" -> m = r.nextBoolean(); else -> r.skipValue() } }
                            Mic(inputs, v, m)
                        }
                        "apps" -> apps = r.list {
                            var id = ""; var name = ""; var v = 0; var m = false
                            r.obj { k -> when (k) { "id" -> id = r.nextString(); "name" -> name = r.nextString(); "volume" -> v = r.nextInt(); "muted" -> m = r.nextBoolean(); else -> r.skipValue() } }
                            AppVolume(id, name, v, m)
                        }
                        "volume" -> volume = r.nextInt(); "muted" -> muted = r.nextBoolean(); else -> r.skipValue() } }
                    Sound(outputs, volume, muted, apps, mic)
                }
                "media" -> media = r.orNull {
                    var sessions = emptyList<Session>(); var current: String? = null
                    r.obj { when (it) {
                        "sessions" -> sessions = r.list { session(r) }
                        "current" -> current = r.stringOrNull(); else -> r.skipValue() } }
                    Media(sessions, current)
                }
                "display" -> display = r.orNull { display(r) }
                "launch" -> launch = r.list {
                    var id = ""; var kind: LaunchKind? = null; var name = ""; var target = ""
                    r.obj { k -> when (k) { "id" -> id = r.nextString(); "kind" -> kind = LaunchKind.of(r.nextString()); "name" -> name = r.nextString(); "target" -> target = r.nextString(); else -> r.skipValue() } }
                    kind?.let { LaunchItem(id, it, name, target) }
                }.filterNotNull()
                "monitor" -> monitor = r.orNull { monitor(r) }
                "logon" -> logon = r.orNull {
                    var account: String? = null; var screen: LogonScreen? = null; var after = false
                    r.obj { when (it) {
                        "account" -> account = r.stringOrNull()
                        "screen" -> screen = when (r.stringOrNull()) { "signIn" -> LogonScreen.SIGN_IN; "locked" -> LogonScreen.LOCKED; else -> null }
                        "afterRestart" -> after = r.nextBoolean(); else -> r.skipValue() } }
                    Logon(account, screen, after)
                } ?: logon
                "power" -> power = r.orNull {
                    var until: Long? = null; var plans = emptyList<PowerPlan>(); var plan: String? = null
                    var schedule = emptyList<PowerRule>(); var quiet: Quiet? = null
                    r.obj { when (it) {
                        "awakeUntil" -> until = if (r.peek() == JsonToken.NULL) { r.nextNull(); null } else r.nextLong()
                        "plans" -> plans = r.list {
                            var id = ""; var name = ""
                            r.obj { k -> when (k) { "id" -> id = r.nextString(); "name" -> name = r.nextString(); else -> r.skipValue() } }
                            PowerPlan(id, name)
                        }
                        "plan" -> plan = r.stringOrNull()
                        "schedule" -> schedule = r.list {
                            var days = emptySet<Int>(); var hour = 0; var minute = 0; var action: TimerAction? = null
                            r.obj { k -> when (k) {
                                "days" -> days = r.list { r.nextInt() }.toSet(); "hour" -> hour = r.nextInt(); "minute" -> minute = r.nextInt()
                                "action" -> action = TimerAction.of(r.nextString()); else -> r.skipValue() } }
                            action?.let { PowerRule(At(hour, minute, days), it) }
                        }.filterNotNull()
                        "quiet" -> quiet = r.orNull {
                            var action: TimerAction? = null; var downloads = false; var work = false; var idle: Int? = null
                            r.obj { k -> when (k) {
                                "action" -> action = TimerAction.of(r.nextString()); "downloads" -> downloads = r.nextBoolean()
                                "work" -> work = r.nextBoolean()
                                "idleMinutes" -> idle = if (r.peek() == JsonToken.NULL) { r.nextNull(); null } else r.nextInt()
                                else -> r.skipValue() } }
                            action?.let { Quiet(it, downloads, work, idle) }
                        }
                        else -> r.skipValue() } }
                    PowerState(until, plans, plan, schedule, quiet)
                } ?: power
                "nightSchedule" -> nightSchedule = r.orNull {
                    var from = 0; var to = 0
                    r.obj { k -> when (k) { "from" -> from = r.nextInt(); "to" -> to = r.nextInt(); else -> r.skipValue() } }
                    NightSchedule(from, to)
                }
                "nightLimit" -> nightLimit = r.orNull {
                    var from = 0; var to = 0; var max = 0
                    r.obj { k -> when (k) { "from" -> from = r.nextInt(); "to" -> to = r.nextInt(); "max" -> max = r.nextInt(); else -> r.skipValue() } }
                    NightLimit(from, to, max)
                }
                "mediaSleep" -> mediaSleep = r.orNull { r.nextLong() }
                "reminders" -> reminders = r.list {
                    var id = ""; var text = ""; var at = 0L; var countdown = false
                    r.obj { k -> when (k) { "id" -> id = r.nextString(); "text" -> text = r.nextString(); "atUnix" -> at = r.nextLong()
                        "countdown" -> countdown = r.nextBoolean(); else -> r.skipValue() } }
                    Reminder(id, text, at, countdown)
                }
                else -> r.skipValue()
            }
        }
        val (name, version, signedIn) = pc ?: error("no pc")
        PcState(name, version, signedIn, wake ?: Wake(false, emptyList(), "", null), addresses ?: Addresses(null, null, PORT),
            timer, sound, media, display, launch, monitor, logon, power, nightLimit, mediaSleep, reminders, nightSchedule)
    }

    private fun output(r: JsonReader): Output {
        var id = ""; var name = ""; var isDefault = false
        r.obj { k -> when (k) { "id" -> id = r.nextString(); "name" -> name = r.nextString(); "isDefault" -> isDefault = r.nextBoolean(); else -> r.skipValue() } }
        return Output(id, name, isDefault)
    }

    private fun monitor(r: JsonReader): Monitor {
        var cpu = 0; var memUsed = 0L; var memTotal = 0L; var gpu: Gpu? = null; var disks = emptyList<Disk>()
        var down = 0L; var up = 0L; var uptime = 0L; var batteries = emptyList<Battery>()
        var mains: Boolean? = null
        var updateRestart: Boolean? = null
        r.obj { when (it) {
            "cpuLoad" -> cpu = r.nextInt(); "memoryUsed" -> memUsed = r.nextLong(); "memoryTotal" -> memTotal = r.nextLong()
            "gpu" -> gpu = r.orNull {
                var name = ""; var load = 0; var temp = 0; var vu = 0L; var vt = 0L
                var fan: Int? = null; var power: Long? = null; var throttled: Boolean? = null
                r.obj { k -> when (k) { "name" -> name = r.nextString(); "load" -> load = r.nextInt(); "temp" -> temp = r.nextInt()
                    "fan" -> fan = r.nextInt(); "milliwatts" -> power = r.nextLong(); "throttled" -> throttled = r.nextBoolean()
                    "vramUsed" -> vu = r.nextLong(); "vramTotal" -> vt = r.nextLong(); else -> r.skipValue() } }
                Gpu(name, load, temp, vu, vt, fan, power, throttled)
            }
            "disks" -> disks = r.list {
                var name = ""; var label = ""; var used = 0L; var total = 0L
                r.obj { k -> when (k) { "name" -> name = r.nextString(); "label" -> label = r.nextString(); "used" -> used = r.nextLong(); "total" -> total = r.nextLong(); else -> r.skipValue() } }
                Disk(name, label, used, total)
            }
            "netDown" -> down = r.nextLong(); "netUp" -> up = r.nextLong(); "uptime" -> uptime = r.nextLong()
            "mains" -> mains = r.orNull { r.nextBoolean() }
            "updateRestart" -> updateRestart = r.orNull { r.nextBoolean() }
            "batteries" -> batteries = r.list {
                var name = ""; var level = 0
                r.obj { k -> when (k) { "name" -> name = r.nextString(); "level" -> level = r.nextInt(); else -> r.skipValue() } }
                Battery(name, level)
            }
            else -> r.skipValue() } }
        return Monitor(cpu, memUsed, memTotal, gpu, disks, down, up, uptime, batteries, mains, updateRestart)
    }

    fun foreground(text: String): Foreground = org.json.JSONObject(text).let { Foreground(it.getString("exe"), it.getString("name"), it.optString("title")) }

    /** The body of POST /v1/input/once (protocol/fixtures/input-once.json); keys and text only. */
    fun inputOnce(inputs: List<Input>): String = org.json.JSONObject().put("inputs", org.json.JSONArray().apply {
        for (i in inputs) put(when (i) {
            is Input.Key -> org.json.JSONObject().put("t", "key").put("mods", i.mods).put("vk", i.vk)
            is Input.Text -> org.json.JSONObject().put("t", "text").put("text", i.text)
            else -> error("only keys and text go once")
        })
    }).toString()

    fun keyboard(text: String): KeyboardState = JsonReader(StringReader(text)).use { r ->
        var caps = false; var num = false; var layout: String? = null; var layouts = emptyList<KeyboardLayout>()
        r.obj { when (it) {
            "caps" -> caps = r.nextBoolean(); "num" -> num = r.nextBoolean(); "layout" -> layout = r.stringOrNull()
            "layouts" -> layouts = r.list {
                var id = ""; var name = ""
                r.obj { k -> when (k) { "id" -> id = r.nextString(); "name" -> name = r.nextString(); else -> r.skipValue() } }
                KeyboardLayout(id, name)
            }
            else -> r.skipValue() } }
        KeyboardState(caps, num, layout, layouts)
    }

    fun history(text: String): PowerHistory = JsonReader(StringReader(text)).use { r ->
        var events = emptyList<PowerEvent>(); var holders = emptyList<AwakeHolder>(); var devices = emptyList<WakeDevice>()
        r.obj { key -> when (key) {
            "events" -> events = r.list {
                var at = 0L; var kind: EventKind? = null; var by: By? = null; var source: String? = null
                r.obj { when (it) {
                    "at" -> at = r.nextLong(); "kind" -> kind = EventKind.of(r.nextString())
                    "by" -> by = r.stringOrNull()?.let(By::of); "source" -> source = r.stringOrNull(); else -> r.skipValue() } }
                kind?.let { PowerEvent(at, it, by, source) }
            }.filterNotNull()
            "requests" -> holders = r.list {
                var kind = ""; var who = ""; var reason: String? = null
                r.obj { when (it) { "kind" -> kind = r.nextString(); "who" -> who = r.nextString(); "reason" -> reason = r.stringOrNull(); else -> r.skipValue() } }
                AwakeHolder(kind, who, reason)
            }
            "wakeDevices" -> devices = r.list {
                var name = ""; var armed = false; var network = false
                r.obj { when (it) { "name" -> name = r.nextString(); "armed" -> armed = r.nextBoolean(); "network" -> network = r.nextBoolean(); else -> r.skipValue() } }
                WakeDevice(name, armed, network)
            }
            else -> r.skipValue()
        } }
        PowerHistory(events, holders, devices)
    }

    fun info(text: String): PcInfo = JsonReader(StringReader(text)).use { r ->
        val s = HashMap<String, String>(); var memory = 0L
        r.obj { k -> when (k) { "memory" -> memory = r.nextLong(); "cpu", "gpu", "board", "windows", "agent" -> s[k] = r.nextString(); else -> r.skipValue() } }
        PcInfo(s["cpu"].orEmpty(), s["gpu"].orEmpty(), s["board"].orEmpty(), memory, s["windows"].orEmpty(), s["agent"].orEmpty())
    }

    fun launchChoices(text: String): LaunchChoices = JsonReader(StringReader(text)).use { r ->
        var apps = emptyList<LaunchChoice>(); var games = emptyList<LaunchChoice>()
        val choice = {
            var name = ""; var target = ""
            r.obj { k -> when (k) { "name" -> name = r.nextString(); "target" -> target = r.nextString(); else -> r.skipValue() } }
            LaunchChoice(name, target)
        }
        r.obj { when (it) { "apps" -> apps = r.list { choice() }; "games" -> games = r.list { choice() }; else -> r.skipValue() } }
        LaunchChoices(apps, games)
    }

    private fun display(r: JsonReader): Display {
        var monitor = ""; var screenOn = true; var hdr: Boolean? = null; var width = 0; var height = 0; var refresh = 0
        var rates = emptyList<Int>(); var night: Boolean? = null
        r.obj { when (it) {
            "monitor" -> monitor = r.nextString(); "screenOn" -> screenOn = r.nextBoolean(); "hdr" -> hdr = r.orNull { r.nextBoolean() }
            "width" -> width = r.nextInt(); "height" -> height = r.nextInt(); "refresh" -> refresh = r.nextInt()
            "rates" -> rates = r.list { r.nextInt() }; "nightLight" -> night = r.orNull { r.nextBoolean() }
            else -> r.skipValue() } }
        return Display(monitor, screenOn, hdr, width, height, refresh, rates, night)
    }

    private fun session(r: JsonReader): Session {
        val s = HashMap<String, Any?>()
        r.obj { k ->
            when (k) {
                "playing", "canPlayPause", "canNext", "canPrevious", "canSeek" -> s[k] = r.nextBoolean()
                "id", "app", "title", "artist", "art" -> s[k] = r.stringOrNull()
                "positionMs", "durationMs", "updatedMs" -> s[k] = r.orNull { r.nextLong() }
                else -> r.skipValue()
            }
        }
        return Session(s["id"] as? String ?: "", s["app"] as? String ?: "", s["title"] as? String ?: "", s["artist"] as? String ?: "",
            s["playing"] == true, s["canPlayPause"] == true, s["canNext"] == true, s["canPrevious"] == true, s["art"] as? String,
            s["positionMs"] as? Long, s["durationMs"] as? Long, s["updatedMs"] as? Long, s["canSeek"] == true)
    }

    /** The token from a pairing answer. */
    fun pairToken(text: String): String {
        var token: String? = null
        JsonReader(StringReader(text)).use { r -> r.obj { if (it == "token") token = r.nextString() else r.skipValue() } }
        return token?.takeIf { it.length == 64 && it.all(Char::isHexDigitLower) } ?: error("no token")
    }

    /** The relay's answer to `POST /v1/up` (protocol/fixtures/relay-up.json). */
    fun relayUp(text: String): Boolean {
        var up = false
        JsonReader(StringReader(text)).use { r -> r.obj { if (it == "up") up = r.nextBoolean() else r.skipValue() } }
        return up
    }

    fun error(status: Int, text: String): AgentError {
        var code = "http_$status"; var message = "The PC answered $status"
        runCatching {
            JsonReader(StringReader(text)).use { r -> r.obj { when (it) { "error" -> code = r.nextString(); "message" -> message = r.nextString(); else -> r.skipValue() } } }
        }
        return AgentError(status, code, message)
    }

    /** A small JSON object of strings, numbers and booleans, in the given order. */
    fun obj(vararg fields: Pair<String, Any?>): String = StringWriter().also { out ->
        JsonWriter(out).use { w ->
            w.beginObject()
            for ((k, v) in fields) {
                w.name(k)
                when (v) {
                    null -> w.nullValue()
                    is String -> w.value(v)
                    is Boolean -> w.value(v)
                    is Number -> w.value(v)
                    else -> error("unsupported $v")
                }
            }
            w.endObject()
        }
    }.toString()

    /** The body of PUT /v1/power/schedule (protocol/fixtures/power-schedule.json). */
    fun schedule(rules: List<PowerRule>): String = StringWriter().also { out ->
        JsonWriter(out).use { w ->
            w.beginObject().name("rules").beginArray()
            for (r in rules) {
                w.beginObject().name("days").beginArray()
                r.at.days.sorted().forEach { w.value(it) }
                w.endArray().name("hour").value(r.at.hour).name("minute").value(r.at.minute).name("action").value(r.action.wire).endObject()
            }
            w.endArray().endObject()
        }
    }.toString()

    /** The body of PUT /v1/power/quiet (protocol/fixtures/power-quiet.json). */
    fun quiet(q: Quiet): String = obj("action" to q.action.wire, "downloads" to q.downloads, "work" to q.work, "idleMinutes" to q.idleMinutes)
}

/**
 * A PC Relay's QR code (SPEC.md 1.9, protocol/fixtures/relay-code.txt): the spare phone that wakes the PC. Version 2
 * carries its home address [lan] (pairing happens there), the [public] endpoint the owner forwarded on the router and
 * its [tailscale] address, each of the last two only when there is one.
 */
data class RelayCode(
    val name: String, val lan: String, val port: Int, val public: String?, val tailscale: String?,
    val fingerprint: String, val secret: String,
) {
    companion object {
        /** A code from a relay older than mutual TLS, which this PC no longer pairs with. */
        fun isOld(text: String) = text.trim().startsWith("pcrelay:1?")

        fun parse(text: String): RelayCode? {
            val rest = text.trim().removePrefix("pcrelay:2?").takeIf { it != text.trim() } ?: return null
            val q = HashMap<String, String>()
            for (part in rest.split('&')) {
                val eq = part.indexOf('=')
                if (eq <= 0) return null
                q[part.substring(0, eq)] = PairCode.unpct(part.substring(eq + 1)) ?: return null
            }
            val name = q["n"]?.takeIf { it.isNotBlank() && it.length <= 64 } ?: return null
            val lan = q["l"]?.takeIf(PairCode::ipv4) ?: return null
            val port = q["p"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            val public = q["e"]?.let { Endpoint.format(it) ?: return null }
            val tail = q["t"]?.let { it.takeIf(PairCode::ipv4) ?: return null }
            val fp = q["f"]?.takeIf { it.length == 64 && it.all(Char::isHexDigitLower) } ?: return null
            val secret = q["s"]?.takeIf { it.length == 32 && it.all(Char::isHexDigitLower) } ?: return null
            return RelayCode(name, lan, port, public, tail, fp, secret)
        }
    }
}

/** A public endpoint, `host:port`: the router's address (IPv4 or a name) and the port it forwards to the relay. */
object Endpoint {
    fun parse(s: String): Pair<String, Int>? {
        val t = s.trim()
        val c = t.lastIndexOf(':')
        if (c <= 0) return null
        val host = t.substring(0, c).lowercase()
        val port = t.substring(c + 1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val name = host.length <= 253 && host.split('.').all { l ->
            l.isNotEmpty() && l.length <= 63 && l.all { it in 'a'..'z' || it in '0'..'9' || it == '-' } && !l.startsWith('-') && !l.endsWith('-')
        }
        return if (PairCode.ipv4(host) || name && host.any { it in 'a'..'z' }) host to port else null
    }

    fun format(s: String): String? = parse(s)?.let { "${it.first}:${it.second}" }
}

private fun Char.isHexDigitLower() = this in '0'..'9' || this in 'a'..'f'

private inline fun JsonReader.obj(field: (String) -> Unit) {
    beginObject()
    while (hasNext()) field(nextName())
    endObject()
}

private inline fun <T> JsonReader.list(item: () -> T): List<T> {
    val out = ArrayList<T>()
    beginArray()
    while (hasNext()) out.add(item())
    endArray()
    return out
}

private fun JsonReader.strings(): List<String> = list { nextString() }

private fun JsonReader.stringOrNull(): String? = if (peek() == JsonToken.NULL) { nextNull(); null } else nextString()

private inline fun <T> JsonReader.orNull(read: () -> T): T? = if (peek() == JsonToken.NULL) { nextNull(); null } else read()

const val PORT = 47600

/** The pairing code the PC shows: `pcagent:1?n=&h=&p=&t=&m=&b=&f=&s=` (SPEC.md section 3). */
data class PairCode(
    val name: String, val home: String?, val port: Int, val tailscale: String?, val mac: String, val broadcast: String?,
    val fingerprint: String, val secret: String,
) {
    companion object {
        fun parse(text: String): PairCode? {
            val rest = text.trim().removePrefix("pcagent:1?").takeIf { it != text.trim() } ?: return null
            val q = HashMap<String, String>()
            for (part in rest.split('&')) {
                val eq = part.indexOf('=')
                if (eq <= 0) return null
                q[part.substring(0, eq)] = unpct(part.substring(eq + 1)) ?: return null
            }
            val name = q["n"]?.takeIf { it.isNotBlank() && it.length <= 64 } ?: return null
            val port = q["p"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            val mac = q["m"]?.takeIf { it.isEmpty() || hex(it, 12) } ?: return null
            val fp = q["f"]?.takeIf { hex(it, 64) } ?: return null
            val secret = q["s"]?.takeIf { hex(it, 32) } ?: return null
            val home = q["h"]?.takeIf { it.isNotEmpty() }
            val tail = q["t"]?.takeIf { it.isNotEmpty() }
            if (home == null && tail == null) return null
            if (listOfNotNull(home, tail, q["b"]?.takeIf { it.isNotEmpty() }).any { !ipv4(it) }) return null
            return PairCode(name, home, port, tail, mac, q["b"]?.takeIf { it.isNotEmpty() }, fp, secret)
        }

        private fun hex(s: String, len: Int) = s.length == len && s.all(Char::isHexDigitLower)
        fun ipv4(s: String) = s.split('.').let { p -> p.size == 4 && p.all { it.toIntOrNull() in 0..255 && it.isNotEmpty() && it.length <= 3 } }

        internal fun unpct(s: String): String? {
            val out = java.io.ByteArrayOutputStream()
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '%') {
                    if (i + 2 >= s.length) return null
                    out.write(s.substring(i + 1, i + 3).toIntOrNull(16) ?: return null)
                    i += 3
                } else {
                    if (c.code > 0x7e) return null
                    out.write(c.code); i++
                }
            }
            return runCatching { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(out.toByteArray())).toString() }.getOrNull()
        }
    }
}
