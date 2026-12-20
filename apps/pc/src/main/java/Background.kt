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
