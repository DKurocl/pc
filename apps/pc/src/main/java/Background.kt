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
            notes.notify(scene.id.hashCode(), Notification.Builder(this, RESULTS).setSmallIcon(R.drawable.ic_auto_awesome)
                .setContentTitle(word).setContentText("At ${scene.at?.let { "%02d:%02d".format(it.hour, it.minute) } ?: "its time"}")
                .setContentIntent(Outside.openApp(this)).setAutoCancel(true).build())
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

        fun channels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            nm.createNotificationChannel(NotificationChannel(RUN, "Scene running", NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(RESULTS, "Scene results", NotificationManager.IMPORTANCE_DEFAULT))
        }
    }
}
