package ua.olex.pc

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import java.time.ZonedDateTime
import ua.olex.family.Messages

/**
 * Scenes on a schedule (docs/IDEAS.md 71). Each scheduled scene has one exact alarm; the alarm starts [SceneService],
 * a short foreground service that runs the scene the same way the app does and says how it ended in a notification.
 * The only work PC does while closed, and only at the times the owner set.
 */
object Alarms {
    private const val FIRE = "ua.olex.pc.SCENE_TIME"

    private fun pending(context: Context, id: String): PendingIntent = PendingIntent.getForegroundService(context, id.hashCode(),
        Intent(context, SceneService::class.java).setAction(FIRE).putExtra(Outside.SCENE, id), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /**
     * Sets one alarm per scheduled scene and clears the ones of scenes that lost their time or were deleted. Lint
     * knows only SCHEDULE_EXACT_ALARM; the manifest's USE_EXACT_ALARM grants the same, checked by canScheduleExactAlarms.
     */
    @android.annotation.SuppressLint("MissingPermission")
    fun arm(context: Context, scenes: List<Scene>, before: List<Scene> = emptyList(), now: ZonedDateTime = ZonedDateTime.now()) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        for (s in before) if (scenes.none { it.id == s.id && it.at != null }) am.cancel(pending(context, s.id))
        for (s in scenes) {
            val at = s.at ?: continue
            if (s.steps.isEmpty()) { am.cancel(pending(context, s.id)); continue }
            val t = at.next(now).toInstant().toEpochMilli()
            // Exact, and allowed in Doze: a scene set for 07:30 runs at 07:30, and such an alarm may start the service.
            // USE_EXACT_ALARM grants it; the check is there for a phone where it was taken away.
            if (am.canScheduleExactAlarms()) runCatching { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pending(context, s.id)) }
        }
    }

    /** The next time any scene runs by itself, for its row. */
    fun next(scene: Scene, now: ZonedDateTime = ZonedDateTime.now()): ZonedDateTime? = scene.at?.next(now)
}

/** Sets the alarms again after a restart, an update or a change of time zone. */
class AlarmsBack : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_TIME_CHANGED)) return
        Alarms.arm(context, Store(context).scenes())
        HomeWatch.arm(context, Store(context).scenes())
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) ua.olex.pc.camera.CameraService.remind(context)
    }
}

/** Runs one scene with the app closed, under a notification that shows the step; ends within Android's three minutes. */
class SceneService : Service() {
    private var remote: Remote? = null
    private val notes by lazy { getSystemService(NotificationManager::class.java) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        channels(this)
        val id = intent?.getStringExtra(Outside.SCENE)
        val store = Store(this)
        val scene = store.scenes().firstOrNull { it.id == id }
        startForeground(RUNNING, running(scene?.name ?: "Scene", scene?.summary() ?: ""), ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
        if (remote != null) return START_NOT_STICKY
        if (scene == null) { stop(); return START_NOT_STICKY }
        // A scene set for once loses its time; one set for some days waits for the next.
        val left = store.scenes().map { if (it.id == scene.id && it.at?.days?.isEmpty() == true) it.copy(at = null) else it }
        store.scenes(left)
        Alarms.arm(this, left)
        Outside.refresh(this, left)
        val r = Remote(applicationContext, Messages(), {}) { word ->
            result(this, scene, word, "At ${scene.at?.let { "%02d:%02d".format(it.hour, it.minute) } ?: "its time"}")
            stop()
        }
        remote = r
        r.start()
        r.runFromOutside(scene.id)
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        remote?.stopScene()
        stop()
    }

    private fun stop() {
        remote?.stop()
        remote = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun running(name: String, text: String): Notification = Notification.Builder(this, RUN).setSmallIcon(R.drawable.ic_auto_awesome)
        .setContentTitle(name).setContentText(text).setOngoing(true).setContentIntent(Outside.openApp(this)).build()

    companion object {
        const val RUN = "scene-running"
        const val RESULTS = "scene-results"
        private const val RUNNING = 7

        /** How a scene that ran by itself ended. */
        fun result(context: Context, scene: Scene, word: String, why: String) {
            channels(context)
            context.getSystemService(NotificationManager::class.java)?.notify(scene.id.hashCode(), Notification.Builder(context, RESULTS)
                .setSmallIcon(R.drawable.ic_auto_awesome).setContentTitle(word).setContentText(why)
                .setContentIntent(Outside.openApp(context)).setAutoCancel(true).build())
        }

        fun channels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            nm.createNotificationChannel(NotificationChannel(RUN, "Scene running", NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(RESULTS, "Scene results", NotificationManager.IMPORTANCE_DEFAULT))
        }
    }
}


/**
 * Home and away (docs/IDEAS.md 70). While a scene has a trigger, Android tells PC when a network comes up (coming
 * home is joining home Wi-Fi), and a job looks every 15 minutes (leaving is seen there, or when another network comes
 * up). A change runs the scenes for it in an expedited job.
 */
object HomeWatch {
    private const val CHECK = 1
    private const val SEEN = "ua.olex.pc.NETWORK_SEEN"

    /** The scenes to run when the phone was [last] at home (null: not known yet) and is [now]. */
    fun fire(last: Boolean?, now: Boolean, scenes: List<Scene>): List<Scene> {
        if (last == null || last == now) return emptyList()
        val t = if (now) Trigger.ARRIVE else Trigger.LEAVE
        return scenes.filter { it.trigger == t && it.steps.isNotEmpty() }
    }

    private fun seen(context: Context) = PendingIntent.getBroadcast(context, 0, Intent(context, NetworkSeen::class.java).setAction(SEEN),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** Starts or stops watching, by whether any scene has a trigger. */
    fun arm(context: Context, scenes: List<Scene>) {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return
        val jobs = context.getSystemService(android.app.job.JobScheduler::class.java) ?: return
        runCatching { cm.unregisterNetworkCallback(seen(context)) }
        if (scenes.none { it.trigger != null }) { jobs.cancel(CHECK); return }
        val request = android.net.NetworkRequest.Builder().addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .removeCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
        runCatching { cm.registerNetworkCallback(request, seen(context)) }
        if (jobs.getPendingJob(CHECK) == null) jobs.schedule(android.app.job.JobInfo.Builder(CHECK, android.content.ComponentName(context, SceneJob::class.java))
            .setPeriodic(15 * 60_000L).setPersisted(true).build())
        check(context, scenes)
    }

    /** Looks where the phone is; on a change, queues the scenes for it. */
    fun check(context: Context, scenes: List<Scene> = Store(context).scenes()) {
        val store = Store(context)
        val now = Remote.home(context, store.paired())
        val run = fire(store.wasHome(), now, scenes)
        store.wasHome(now)
        val jobs = context.getSystemService(android.app.job.JobScheduler::class.java) ?: return
        for (s in run) jobs.schedule(android.app.job.JobInfo.Builder(100 + (s.id.hashCode() and 0xffff), android.content.ComponentName(context, SceneJob::class.java))
            .setExpedited(true).setExtras(android.os.PersistableBundle().apply { putString(Outside.SCENE, s.id) }).build())
    }
}

/** A network came up: home may have changed. Only a few registry-free reads, so it runs here. */
class NetworkSeen : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != "ua.olex.pc.NETWORK_SEEN") return
        HomeWatch.check(context)
    }
}

/** The periodic home check, and a scene run for coming home or leaving. */
class SceneJob : android.app.job.JobService() {
    private var remote: Remote? = null

    override fun onStartJob(params: android.app.job.JobParameters): Boolean {
        val id = params.extras.getString(Outside.SCENE)
        if (id == null) { HomeWatch.check(this); return false }
        val scene = Store(this).scenes().firstOrNull { it.id == id } ?: return false
        val r = Remote(applicationContext, Messages(), {}) { word ->
            SceneService.result(this, scene, word, scene.trigger?.label ?: "")
            remote?.stop(); remote = null
            jobFinished(params, false)
        }
        remote = r
        r.start()
        r.runFromOutside(id)
        return true
    }

    override fun onStopJob(params: android.app.job.JobParameters): Boolean {
        remote?.stopScene()
        remote?.stop()
        remote = null
        return false
    }
}

/**
 * The timer's warning on the phone (docs/IDEAS.md 8): a minute before the PC sleeps, restarts or shuts down by its
 * timer, a notification offers Cancel and +15 min. Set whenever the app sees the PC's timer; works with PC closed.
 */
object TimerWarn {
    const val BEFORE = 60
    private const val SHOW = "ua.olex.pc.TIMER_WARN"
    const val CANCEL = "ua.olex.pc.TIMER_CANCEL"
    const val EXTEND = "ua.olex.pc.TIMER_EXTEND"
    const val NOTE = 9

    private fun show(context: Context) = PendingIntent.getBroadcast(context, NOTE, Intent(context, TimerWarnSeen::class.java).setAction(SHOW),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** Sets the warning for [timer], moves it when the timer changed, and clears it when there is none. */
    @android.annotation.SuppressLint("MissingPermission") // USE_EXACT_ALARM, as in Alarms.arm.
    fun sync(context: Context, timer: Timer?, pc: String) {
        val store = Store(context)
        val key = timer?.let { "${it.action.wire}:${it.dueUnix}" }
        if (key == store.warned()) return
        store.warned(key)
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        am.cancel(show(context))
        if (timer == null) { context.getSystemService(NotificationManager::class.java)?.cancel(NOTE); return }
        store.warnedPc(pc)
        val at = (timer.dueUnix - BEFORE) * 1000
        if (at > System.currentTimeMillis() && am.canScheduleExactAlarms()) runCatching { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, show(context)) }
    }

    fun note(context: Context, title: String, text: String, buttons: Boolean) {
        SceneService.channels(context)
        fun act(action: String) = PendingIntent.getBroadcast(context, action.hashCode(), Intent(context, TimerWarnSeen::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(context, SceneService.RESULTS).setSmallIcon(R.drawable.ic_tile).setContentTitle(title).setContentText(text)
            .setContentIntent(Outside.openApp(context)).setAutoCancel(true)
        if (buttons) {
            b.addAction(Notification.Action.Builder(null, "Cancel", act(CANCEL)).build())
            b.addAction(Notification.Action.Builder(null, "+15 min", act(EXTEND)).build())
        }
        context.getSystemService(NotificationManager::class.java)?.notify(NOTE, b.build())
    }
}

/** The warning's alarm, and its two buttons: each button asks the PC directly, the way the tile reaches it. */
class TimerWarnSeen : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val store = Store(context)
        val warned = store.warned() ?: return
        val (wire, due) = warned.split(':').let { it[0] to (it.getOrNull(1)?.toLongOrNull() ?: return) }
        val action = TimerAction.of(wire) ?: return
        val pc = store.warnedPc() ?: "The PC"
        when (intent.action) {
            "ua.olex.pc.TIMER_WARN" -> TimerWarn.note(context, "$pc ${action.doing.lowercase()} in a minute", "By its timer", buttons = true)
            TimerWarn.CANCEL, TimerWarn.EXTEND -> {
                val cancel = intent.action == TimerWarn.CANCEL
                val done = goAsync()
                Thread {
                    val ok = runCatching {
                        val p = store.paired() ?: error("not paired")
                        val host = store.addresses(p, Remote.home(context, p)).first { (h, _) ->
                            runCatching { store.pc(p, h).state(connectMs = 1500) }.isSuccess
                        }.first
                        val agent = store.pc(p, host)
                        if (cancel) agent.cancelTimer() else agent.extendTimer(15)
                    }.isSuccess
                    TimerWarn.note(context, when {
                        !ok -> "Could not reach $pc"
                        cancel -> "Timer cancelled"
                        else -> "$pc ${action.doing.lowercase()} 15 minutes later"
                    }, if (ok) "On $pc" else "It ${action.doing.lowercase()} at its time", buttons = false)
                    if (ok && cancel) store.warned(null)
                    // The new time gets its own warning.
                    if (ok && !cancel) { store.warned(null); TimerWarn.sync(context, Timer(action, due + 15 * 60), pc) }
                    done.finish()
                }.start()
            }
        }
    }
}
