package ua.olex.pc

import org.json.JSONArray
import org.json.JSONObject

/**
 * A scene (docs/IDEAS.md 69, 170): steps the phone runs one after another with one tap, such as wake the PC, sign
 * in and start a game. Scenes live on the phone, because the first step is often Wake, which the PC cannot do itself.
 */
data class Scene(
    val id: String, val name: String, val steps: List<Step>, val pinned: Boolean = true, val at: At? = null,
    val trigger: Trigger? = null,
) {
    /** The steps in a few words, for the scene's row. */
    fun summary(): String = when {
        steps.isEmpty() -> "No steps yet"
        steps.size <= 3 -> steps.joinToString(", ") { it.label() }.replaceFirstChar(Char::uppercase)
        else -> steps.take(2).joinToString(", ") { it.label() }.replaceFirstChar(Char::uppercase) + " and ${steps.size - 2} more"
    }
}

/** One thing a scene does. Each maps to one call the app already makes, so a scene can do nothing the app cannot. */
sealed interface Step {
    data object Wake : Step
    data object SignIn : Step
    data class Power(val action: PowerAction) : Step
    data class Volume(val value: Int) : Step
    data class Mute(val on: Boolean) : Step
    data class Media(val action: MediaAction) : Step
    data class Screen(val on: Boolean) : Step
    data class NightLight(val on: Boolean) : Step
    data class Hdr(val on: Boolean) : Step
    data class Refresh(val hz: Int) : Step
    data class Output(val id: String, val name: String) : Step
    data class Launch(val id: String, val name: String) : Step
    data class Wait(val seconds: Int) : Step
    /** A shortcut pressed on the PC: a macro's keys (docs/IDEAS.md 95). */
    data class Keys(val mods: Int, val vk: Int) : Step
    data class Type(val text: String) : Step
    data class MicMute(val on: Boolean) : Step
    /** Text on the PC's screen, or read aloud by the PC (docs/IDEAS.md 99, 100). */
    data class Message(val text: String) : Step
    data class Say(val text: String) : Step
    /** The volume rises from where it is to [to] over [seconds], for an alarm (docs/IDEAS.md 98). */
    data class Rise(val to: Int, val seconds: Int) : Step

    /** Lower case; [Scene.summary] capitalises the first. */
    fun label(): String = when (this) {
        Wake -> "wake the PC"
        SignIn -> "sign in"
        is Power -> when (action) {
            PowerAction.SLEEP -> "sleep"; PowerAction.RESTART -> "restart"; PowerAction.SHUTDOWN -> "shut down"; PowerAction.LOCK -> "lock"
            PowerAction.SIGN_OUT -> "sign out"; PowerAction.SWITCH_USER -> "switch user"; PowerAction.FIRMWARE -> "restart into UEFI"
        }
        is Volume -> "volume $value %"
        is Mute -> if (on) "mute" else "unmute"
        is Media -> when (action) { MediaAction.PLAY_PAUSE -> "play or pause"; MediaAction.NEXT -> "next track"; MediaAction.PREVIOUS -> "previous track"; MediaAction.PLAY -> "play" }
        is Screen -> if (on) "screen on" else "screen off"
        is NightLight -> if (on) "night light on" else "night light off"
        is Hdr -> if (on) "HDR on" else "HDR off"
        is Refresh -> "$hz Hz"
        is Output -> "output $name"
        is Launch -> "start $name"
        is Wait -> "wait $seconds s"
        is MicMute -> if (on) "mute the microphone" else "unmute the microphone"
        is Keys -> "press ${keyLabel(mods, vk)}"
        is Type -> "type \"${short(text)}\""
        is Message -> "show \"${short(text)}\""
        is Say -> "say \"${short(text)}\""
        is Rise -> "raise the volume to $to % over $seconds s"
    }

    private fun short(text: String) = if (text.length > 24) text.take(23) + "..." else text

    fun json(): JSONObject = when (this) {
        Wake -> JSONObject().put("kind", "wake")
        SignIn -> JSONObject().put("kind", "signin")
        is Power -> JSONObject().put("kind", "power").put("action", action.wire)
        is Volume -> JSONObject().put("kind", "volume").put("value", value)
        is Mute -> JSONObject().put("kind", "mute").put("on", on)
        is Media -> JSONObject().put("kind", "media").put("action", action.wire)
        is Screen -> JSONObject().put("kind", "screen").put("on", on)
        is NightLight -> JSONObject().put("kind", "nightlight").put("on", on)
        is Hdr -> JSONObject().put("kind", "hdr").put("on", on)
        is Refresh -> JSONObject().put("kind", "refresh").put("hz", hz)
        is Output -> JSONObject().put("kind", "output").put("id", id).put("name", name)
        is Launch -> JSONObject().put("kind", "launch").put("id", id).put("name", name)
        is Wait -> JSONObject().put("kind", "wait").put("seconds", seconds)
        is MicMute -> JSONObject().put("kind", "micmute").put("on", on)
        is Keys -> JSONObject().put("kind", "keys").put("mods", mods).put("vk", vk)
        is Type -> JSONObject().put("kind", "type").put("text", text)
        is Message -> JSONObject().put("kind", "message").put("text", text)
        is Say -> JSONObject().put("kind", "say").put("text", text)
        is Rise -> JSONObject().put("kind", "rise").put("to", to).put("seconds", seconds)
    }

    companion object {
        /** A step written by [json], or null for one this version does not know. */
        fun of(j: JSONObject): Step? = when (j.optString("kind")) {
            "wake" -> Wake
            "signin" -> SignIn
            "power" -> PowerAction.entries.firstOrNull { it.wire == j.optString("action") }?.let(::Power)
            "volume" -> Volume(j.getInt("value").coerceIn(0, 100))
            "mute" -> Mute(j.getBoolean("on"))
            "media" -> MediaAction.entries.firstOrNull { it.wire == j.optString("action") }?.let(::Media)
            "screen" -> Screen(j.getBoolean("on"))
            "nightlight" -> NightLight(j.getBoolean("on"))
            "hdr" -> Hdr(j.getBoolean("on"))
            "refresh" -> Refresh(j.getInt("hz"))
            "output" -> Output(j.getString("id"), j.getString("name"))
            "launch" -> Launch(j.getString("id"), j.getString("name"))
            "wait" -> Wait(j.getInt("seconds").coerceIn(1, 600))
            "micmute" -> MicMute(j.getBoolean("on"))
            "keys" -> Keys(j.getInt("mods") and 15, j.getInt("vk")).takeIf { it.vk in 1..255 }
            "type" -> Type(j.getString("text").take(Input.MAX_TEXT / 4)).takeIf { it.text.isNotEmpty() }
            "message" -> Message(j.getString("text").take(MAX_PC_TEXT)).takeIf { it.text.isNotBlank() }
            "say" -> Say(j.getString("text").take(MAX_PC_TEXT)).takeIf { it.text.isNotBlank() }
            "rise" -> Rise(j.getInt("to").coerceIn(0, 100), j.getInt("seconds").coerceIn(5, 600))
            else -> null
        }
    }
}

/** The longest text the PC shows or says (the agent refuses more). */
const val MAX_PC_TEXT = 300

/**
 * The volume [Step.Rise] sets after [elapsed] of [seconds], climbing in a straight line from [from] to [to]; the steps
 * of the climb are 2 seconds apart.
 */
fun riseAt(from: Int, to: Int, seconds: Int, elapsed: Int): Int =
    if (elapsed >= seconds) to else from + (to - from) * elapsed / seconds

/** A wake-up scene to change (docs/IDEAS.md 98): the PC wakes at 7:00 on weekdays and plays music, quietly at first. */
fun alarmScene(): Scene = Scene(Scenes.newId(), "Alarm", listOf(Step.Wake, Step.SignIn, Step.Volume(5), Step.Media(MediaAction.PLAY),
    Step.Rise(40, 120)), pinned = false, at = At(7, 0, setOf(1, 2, 3, 4, 5)))

object Scenes {
    fun encode(scenes: List<Scene>): String = JSONArray().apply {
        for (s in scenes) put(JSONObject().put("id", s.id).put("name", s.name).put("pinned", s.pinned).put("at", s.at?.json()).put("trigger", s.trigger?.wire)
            .put("steps", JSONArray().apply { s.steps.forEach { put(it.json()) } }))
    }.toString()

    fun decode(text: String?): List<Scene> {
        if (text.isNullOrEmpty()) return emptyList()
        return runCatching {
            val a = JSONArray(text)
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                val steps = o.getJSONArray("steps")
                Scene(o.getString("id"), o.getString("name"), (0 until steps.length()).mapNotNull { Step.of(steps.getJSONObject(it)) },
                    o.optBoolean("pinned", true), At.of(o.optJSONObject("at")), Trigger.of(o.optString("trigger").ifEmpty { null }))
            }
        }.getOrDefault(emptyList())
    }

    fun newId(): String = java.util.UUID.randomUUID().toString().take(8)
}

/**
 * When a scene runs by itself (docs/IDEAS.md 71): at [hour]:[minute] on [days] (ISO numbers, Monday 1 to Sunday 7);
 * no days means once, at the next such time.
 */
data class At(val hour: Int, val minute: Int, val days: Set<Int>) {
    /** The next time at or after [from]'s next minute. */
    fun next(from: java.time.ZonedDateTime): java.time.ZonedDateTime {
        var t = from.withSecond(0).withNano(0).withHour(hour).withMinute(minute)
        if (!t.isAfter(from)) t = t.plusDays(1)
        if (days.isNotEmpty()) while (t.dayOfWeek.value !in days) t = t.plusDays(1)
        return t
    }

    fun days(): String = when (days) {
        emptySet<Int>() -> "Once"
        (1..7).toSet() -> "Every day"
        (1..5).toSet() -> "Weekdays"
        setOf(6, 7) -> "Weekends"
        else -> days.sorted().joinToString(", ") { java.time.DayOfWeek.of(it).getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH) }
    }

    fun json(): JSONObject = JSONObject().put("hour", hour).put("minute", minute).put("days", JSONArray(days.sorted()))

    companion object {
        fun of(j: JSONObject?): At? {
            j ?: return null
            val d = j.optJSONArray("days") ?: JSONArray()
            return At(j.getInt("hour").coerceIn(0, 23), j.getInt("minute").coerceIn(0, 59),
                (0 until d.length()).map { d.getInt(it) }.filter { it in 1..7 }.toSet())
        }
    }
}

/** When a scene runs on its own as the phone comes or goes (docs/IDEAS.md 70). */
enum class Trigger(val wire: String, val label: String) {
    ARRIVE("arrive", "When I come home"), LEAVE("leave", "When I leave home");
    companion object { fun of(wire: String?) = entries.firstOrNull { it.wire == wire } }
}

/** A scene that is running: which one and the step it is on. */
data class SceneRun(val id: String, val step: Int)
