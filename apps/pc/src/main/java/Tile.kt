package ua.olex.pc

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import java.util.concurrent.Executors

/**
 * Quick Settings tile "PC": Online or Asleep or off, looked up only while the tile is visible. When the PC is not up a
 * tap sends Wake (at home); when it is up a tap opens the app.
 */
class PcTile : TileService() {
    private val work = Executors.newSingleThreadExecutor()
    @Volatile private var online: Boolean? = null
    @Volatile private var listening = false

    override fun onStartListening() {
        listening = true
        show(online, if (online == null) "Checking" else null)
        work.execute { look() }
    }

    override fun onStopListening() { listening = false }

    override fun onDestroy() { work.shutdownNow(); super.onDestroy() }

    private fun look() {
        val store = Store(this)
        val p = store.paired()
        val token = store.token()
        if (p == null || token == null) { if (listening) show(null, "Not paired"); return }
        val up = store.addresses(p, Remote.home(this, p)).any { (host, _) ->
            runCatching { store.pc(p, host).state(connectMs = 1200) }.isSuccess
        }
        online = up
        if (listening) show(up, null)
    }

    private fun show(up: Boolean?, text: String?) {
        val tile = qsTile ?: return
        tile.label = "PC"
        tile.icon = Icon.createWithResource(this, R.drawable.ic_tile)
        tile.state = if (up == true) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = text ?: if (up == true) "Online" else "Asleep or off"
        tile.updateTile()
    }

    override fun onClick() {
        if (online == true || Store(this).paired() == null) {
            val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
            return
        }
        val p = Store(this).paired() ?: return
        if (p.mac.isEmpty()) return
        show(false, "Waking")
        work.execute {
            val store = Store(this)
            if (Remote.home(this, p)) {
                runCatching { WakeOnLan.send(p.mac, listOfNotNull(p.broadcast, p.home, p.last).filter(PairCode::ipv4)) }
            } else if (store.relay()?.let { store.wakeAway(it, p) == null } != true) {
                if (listening) show(false, "Check PC Relay")
                return@execute
            }
            // Look again in a while so the tile turns Online once the PC answers, while it is still shown.
            repeat(12) {
                if (!listening) return@execute
                Thread.sleep(5000)
                look()
                if (online == true) return@execute
            }
        }
    }
}
