package ua.olex.pc

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.edit
import org.json.JSONObject
import kotlin.concurrent.thread

const val GAMES_AGENT = "1.17.0"

internal fun gameMinutes(n: Long) = when {
    n < 60 -> "$n min"
    n % 60 == 0L -> (n / 60).toString() + " h"
    else -> (n / 60).toString() + " h " + (n % 60) + " min"
}

internal fun gamesIssue(state: PcState?) = when {
    state == null -> "Connect to the PC"
    !agentAtLeast(state.version, GAMES_AGENT) -> "Update PC Agent to $GAMES_AGENT or later"
    !state.signedIn || state.logon.screen != null -> "Unlock the PC"
    else -> null
}

internal data class SteamGame(
    val id: String, val name: String, val ready: Boolean, val build: Long, val size: Long, val updated: Long,
    val lastPlayed: Long?, val minutes: Long?, val downloaded: Long, val total: Long, val staged: Long, val stageTotal: Long,
) {
    private val installing get() = downloaded >= total && stageTotal > 0
    private val current get() = if (installing) staged else downloaded
    private val target get() = if (installing) stageTotal else total
    val percent get() = if (ready || target == 0L) null else (100.0 * current / target).toInt().coerceIn(0, 100)
    val progress get() = when {
        ready -> "Ready to play"
        target == 0L -> if (build > 0) "Update pending" else "Install pending"
        current >= target -> "Finishing installation"
        else -> (if (installing) "Installing" else "Download") + " $percent% \u00b7 " + share(current, target)
    }

    val playtime get() = minutes?.let(::gameMinutes)
}

internal data class SteamLibrary(val steam: Boolean, val games: List<SteamGame>, val tracking: Boolean, val seconds: Map<String, Long>) {
    fun filtered(query: String, downloads: Boolean) = games.filter {
        (!downloads || !it.ready) && it.name.contains(query.trim(), ignoreCase = true)
    }.sortedWith(compareBy<SteamGame> { it.ready }.thenBy { it.name.lowercase() })

    fun builds() = JSONObject().apply {
        for (game in games) put(game.id, if (game.ready) game.build else -1L)
    }

    /** No banner on the first observation or when a disk with a new library is attached. */
    fun completed(known: JSONObject) = games.filter {
        val old = known.optLong(it.id, 0)
        it.ready && (old == -1L || old > 0 && it.build > 0 && it.build != old)
    }

    companion object {
        fun parse(text: String): SteamLibrary {
            val root = JSONObject(text)
            val list = root.getJSONArray("games")
            val time = root.getJSONObject("seconds")
            val games = List(list.length()) { i ->
                val o = list.getJSONObject(i)
                SteamGame(o.getString("id"), o.getString("name"), o.getBoolean("ready"), o.getLong("build"),
                    o.getLong("size"), o.getLong("updated"), if (o.isNull("lastPlayed")) null else o.getLong("lastPlayed"),
                    if (o.isNull("minutes")) null else o.getLong("minutes"), o.getLong("downloaded"), o.getLong("total"),
                    o.getLong("staged"), o.getLong("stageTotal"))
            }
            return SteamLibrary(root.getBoolean("steam"), games, root.getBoolean("tracking"),
                time.keys().asSequence().associateWith { time.getLong(it) })
        }
    }
}

internal data class GameProfile(val hz: Int?, val hdr: Boolean?, val output: String?, val micMuted: Boolean?,
    val discordMute: Boolean = false) {
    val empty get() = hz == null && hdr == null && output == null && micMuted == null && !discordMute
    fun json() = JSONObject().put("hz", hz).put("hdr", hdr).put("output", output).put("micMuted", micMuted)
        .apply { if (discordMute) put("discordMute", true) }
    fun issue(s: PcState) = when {
        hz != null && hz != s.display?.refresh && s.display?.rates?.contains(hz) != true -> "Refresh rate unavailable"
        hdr != null && s.display?.hdr == null -> "HDR unavailable"
        output != null && s.sound?.outputs?.none { it.id == output } != false -> "Sound output disconnected"
        micMuted != null && s.sound?.mic == null -> "Microphone disconnected"
        else -> null
    }
    fun changes(s: PcState) = GameProfile(hz?.takeUnless { it == s.display?.refresh }, hdr?.takeUnless { it == s.display?.hdr },
        output?.takeUnless { id -> s.sound?.outputs?.any { it.isDefault && it.id == id } == true },
        micMuted?.takeUnless { it == s.sound?.mic?.muted }, discordMute).takeUnless { it.empty }

    companion object {
        fun current(s: PcState) = GameProfile(s.display?.refresh?.takeIf { it > 0 }, s.display?.hdr,
            s.sound?.outputs?.firstOrNull { it.isDefault }?.id, s.sound?.mic?.muted)
        fun parse(json: String): GameProfile {
            val o = JSONObject(json)
            return GameProfile(if (o.isNull("hz")) null else o.getInt("hz"), if (o.isNull("hdr")) null else o.getBoolean("hdr"),
                if (o.isNull("output")) null else o.getString("output"), if (o.isNull("micMuted")) null else o.getBoolean("micMuted"),
                o.optBoolean("discordMute"))
        }
    }
}

internal fun gameLaunch(id: String, profile: GameProfile?) = JSONObject().put("action", "launch")
    .put("id", id).put("profile", profile?.json()).toString()
internal fun gameTime(on: Boolean) = Json.obj("action" to "screenTime", "enabled" to on)
internal fun Agent.games() = SteamLibrary.parse(String(call("GET", "/v1/games", readMs = 12_000)))

/** Preferences are private to the current pairing and cleared with it. */
internal class GameSettings(private val context: Context, private val pin: String) {
    private val prefs = context.getSharedPreferences("pc", Context.MODE_PRIVATE)
    private val builds = "steam:$pin"
    val watching get() = prefs.contains(builds)

    fun profile(id: String) = prefs.getString("game:$pin:$id", null)?.let { runCatching { GameProfile.parse(it) }.getOrNull() }
    fun save(id: String, value: GameProfile?) {
        prefs.edit { putString("game:$pin:$id", value?.json()?.toString()) }
    }

    fun profiles(): Map<String, String> {
        val prefix = "game:$pin:"
        return prefs.all.keys.filter { it.startsWith(prefix) }.mapNotNull { key ->
            val id = key.removePrefix(prefix)
            profile(id)?.let { id to it.json().toString() }
        }.toMap()
    }

    fun replaceProfiles(values: Map<String, String>) {
        val old = profiles().keys
        prefs.edit {
            for (id in old) remove("game:$pin:$id")
            for ((id, data) in values) putString("game:$pin:$id", data)
        }
    }

    fun watch(library: SteamLibrary, enabled: Boolean): Boolean {
        if (!enabled) {
            synchronized(GameWatch) {
                prefs.edit { remove(builds) }
                GameWatch.stop(context)
            }
            return true
        }
        val jobs = context.getSystemService(JobScheduler::class.java) ?: return false
        val ok = runCatching {
            jobs.schedule(JobInfo.Builder(GameWatch.JOB, ComponentName(context, GameJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPeriodic(15 * 60_000L)
                .setPersisted(true).build()) == JobScheduler.RESULT_SUCCESS
        }.getOrDefault(false)
        if (ok) {
            prefs.edit { putString(builds, library.builds().toString()) }
            check(library)
        }
        return ok
    }

    fun check(library: SteamLibrary) = synchronized(GameWatch) {
        val known = prefs.getString(builds, null) ?: return@synchronized
        if (Store(context).paired()?.fingerprint != pin || !library.steam ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return@synchronized
        val nm = context.getSystemService(NotificationManager::class.java) ?: return@synchronized
        if (!nm.areNotificationsEnabled()) return@synchronized
        val previous = JSONObject(known)
        val done = library.completed(previous)
        val pending = library.games.filterNot { it.ready }
        val channel = "steam"
        nm.createNotificationChannel(NotificationChannel(channel, "Steam downloads", NotificationManager.IMPORTANCE_DEFAULT))
        val progress = "steam.progress"
        nm.createNotificationChannel(NotificationChannel(progress, "Steam progress", NotificationManager.IMPORTANCE_LOW))
        fun note(title: String, body: String, target: String = channel) = Notification.Builder(context, target)
            .setContentTitle(title).setContentText(body).setSmallIcon(R.drawable.ic_tile)
            .setContentIntent(Outside.openApp(context)).setAutoCancel(true)
        if (done.isNotEmpty()) {
            val title = if (done.size > 1) "Steam games ready" else "Steam game ready"
            val text = done.joinToString { it.name }
            nm.notify(GameWatch.READY, note(title, text).setStyle(Notification.BigTextStyle().bigText(text)).build())
        }
        if (pending.isEmpty()) nm.cancel(GameWatch.DOWNLOAD)
        else {
            val g = pending.maxBy { it.percent ?: -1 }
            val title = if (pending.size == 1) g.name else g.name + " + " + (pending.size - 1)
            nm.notify(GameWatch.DOWNLOAD, note(title, g.progress, progress).setOnlyAlertOnce(true)
                .setProgress(100, g.percent ?: 0, g.percent == null).build())
        }
        prefs.edit { putString(builds, library.builds().toString()) }
    }
}

internal object GameWatch {
    const val JOB = 70181
    const val DOWNLOAD = 70182
    const val READY = 70183
    fun stop(context: Context) {
        context.getSystemService(JobScheduler::class.java)?.cancel(JOB)
        context.getSystemService(NotificationManager::class.java)?.let { it.cancel(DOWNLOAD); it.cancel(READY) }
    }
}

class GameJob : JobService() {
    @Volatile private var running: JobParameters? = null

    override fun onStartJob(params: JobParameters): Boolean {
        running = params
        thread(name = "Steam updates") {
            try {
                val store = Store(this)
                val pc = store.paired() ?: return@thread
                val settings = GameSettings(this, pc.fingerprint)
                if (!settings.watching) return@thread
                for ((address, _) in store.addresses(pc, Remote.home(this, pc))) {
                    if (running !== params) return@thread
                    val agent = runCatching { store.pc(pc, address) }.getOrNull() ?: continue
                    val state = runCatching { agent.state(connectMs = 1500) }.getOrNull() ?: continue
                    if (gamesIssue(state) != null) return@thread
                    val library = runCatching { agent.games() }.getOrNull() ?: return@thread
                    if (running === params) runCatching { settings.check(library) }
                    break
                }
            } finally {
                if (running === params) jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        if (running === params) running = null
        return false
    }
}
