package ua.olex.pc

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import ua.olex.family.RowPlace
import ua.olex.family.SwitchRow

/** The notification is bridged by Wear OS. The paired phone keeps the credentials and runs each action. */
internal object Watch {
    const val CHANNEL = "watch-controls"
    private const val ID = 7801
    val buttons = listOf("Wake", "Lock", "Mute")

    fun allowed(id: Long, request: Intent) =
        id > 0 && request.identifier == id.toString() && (request.action in buttons || request.action == "Dismiss")

    fun available(context: Context): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        return context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED &&
            manager.areNotificationsEnabled() && manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    fun off(context: Context) {
        Store(context).watchId(0)
        context.getSystemService(NotificationManager::class.java)?.cancel(ID)
    }

    fun post(context: Context, id: Long, text: String): Boolean {
        val store = Store(context)
        if (id <= 0 || store.watchId() != id || store.paired() == null) return false
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Watch controls", NotificationManager.IMPORTANCE_DEFAULT))
        if (!available(context)) return false
        fun tap(label: String) = PendingIntent.getBroadcast(context, ID,
            Intent(context, WatchTap::class.java).setAction(label).setIdentifier(id.toString()), PendingIntent.FLAG_IMMUTABLE)
        val note = Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_tile).setContentTitle("PC controls")
            .setContentText(text).setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PRIVATE)
            .setLocalOnly(false).setContentIntent(Outside.openApp(context)).setDeleteIntent(tap("Dismiss"))
        for (label in buttons) note.addAction(Notification.Action.Builder(null, label, tap(label))
            .setAuthenticationRequired(true).build())
        if (store.watchId() != id || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            return false
        manager.notify(ID, note.build())
        return true
    }
}

class WatchTap : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val store = Store(context)
        val id = store.watchId()
        if (!Watch.allowed(id, intent)) return
        if (intent.action == "Dismiss") { Watch.off(context); return }
        val p = store.paired() ?: return
        if (!Watch.available(context)) return
        val pending = goAsync()
        Thread {
            try {
                val result = runCatching {
                    val home = Remote.home(context, p)
                    check(store.watchId() == id)
                    when (intent.action) {
                        "Wake" -> {
                            if (p.mac.isEmpty()) return@runCatching "Wake needs a wired PC"
                            if (home) {
                                val addresses = listOfNotNull(p.broadcast, p.home, p.last).filter(PairCode::ipv4)
                                check(addresses.isNotEmpty())
                                WakeOnLan.send(p.mac, addresses)
                            } else {
                                val relay = store.relay() ?: return@runCatching "Wake needs home Wi-Fi or a relay"
                                check(store.wakeAway(relay, p) == null)
                            }
                            "Wake requested"
                        }
                        "Lock", "Mute" -> {
                            val host = store.addresses(p, home).first { (address, _) ->
                                runCatching { store.pc(p, address).call("GET", "/v1/state", connectMs = 1200, readMs = 1600) }.isSuccess
                            }.first
                            check(store.watchId() == id)
                            val pc = store.pc(p, host)
                            if (intent.action == "Lock") { pc.power(PowerAction.LOCK); "Lock requested" }
                            else { pc.mute(true); "PC muted" }
                        }
                        else -> return@Thread
                    }
                }.getOrDefault("Could not complete the action")
                runCatching { Watch.post(context, id, result) }
            } finally { pending.finish() }
        }.start()
    }
}

@Composable
internal fun WatchSetting(place: RowPlace) {
    val context = LocalContext.current
    val store = remember(context) { Store(context) }
    var enabled by remember(LocalWindowInfo.current.isWindowFocused) { mutableStateOf(store.watchId() > 0 && Watch.available(context)) }
    var blocked by remember { mutableStateOf(false) }
    fun change(on: Boolean) {
        if (on) {
            val id = System.currentTimeMillis()
            store.watchId(id)
            enabled = runCatching { Watch.post(context, id, "Choose a control or dismiss to turn off") }.getOrDefault(false)
        } else enabled = false
        if (!enabled) Watch.off(context)
        blocked = on && !enabled
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        change(granted)
        blocked = !granted || !enabled
    }
    SwitchRow(place, "Pixel Watch controls",
        if (blocked) "Allow PC notifications and the Watch controls channel in Android settings"
        else "Show Wake, Lock and Mute on the phone and paired Wear OS watches. Allow PC notifications in the watch app. Dismiss to turn off.",
        enabled) { on ->
        if (on && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        else change(on)
    }
}
