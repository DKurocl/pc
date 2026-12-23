package ua.olex.pc.camera

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraManager
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.PowerManager
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import ua.olex.pc.MainActivity
import ua.olex.pc.R
import ua.olex.pc.Store

/** What the settings and the notification say. */
sealed interface State {
    data object Off : State
    data object Ready : State
    /** Omni has the camera now. */
    data class Watched(val lens: String) : State
    data class Failed(val why: String) : State
}

/**
 * The phone's camera for Omni on the paired PC (SPEC.md 1.54). It waits with the app closed and the screen off as well. The camera itself is
 * on only for as long as Omni watches: it ends with the line, and with six seconds of silence from the PC.
 */
class CameraService : Service() {
    private lateinit var store: Store
    private var doors: List<AutoCloseable> = emptyList()
    private val visitor = AtomicReference<Visit?>(null)
    private var served: String? = null
    /** Strangers in the network can knock, but only a few at a time. */
    private val knocking = Semaphore(4)
    private val ears by lazy { getSystemService(WifiManager::class.java).createMulticastLock("pc:camera").apply { setReferenceCounted(false) } }
    /** With the screen off Android keeps Omni's search from the phone to save the battery. On a charger there is nothing to save. */
    private val charger = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0) ears.acquire() else ears.release()
        }
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        store = Store(this)
        if (intent?.action == OFF) store.cameraOn(false)
        val code = store.camera()
        if (!store.cameraOn() || code == null || !allowed(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        // Once it is there Android need not be asked again, and could say no while the app is closed.
        if (doors.isEmpty()) try {
            startForeground(NOTE, notification(this, state), ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
        } catch (e: IllegalStateException) {
            return refused(e)
        } catch (e: SecurityException) {
            return refused(e)
        }
        // Another PC now, or the same one with a new key.
        if (code != served) visitor.getAndSet(null)?.close()
        served = code
        if (doors.isEmpty()) listen()
        // Started again by Android and not by the app, it could not have the camera.
        return START_NOT_STICKY
    }

    /** The app left the screen before Android had started this. The next time it is opened tries again. */
    private fun refused(e: Exception): Int {
        Log.w(TAG, e)
        stopSelf()
        return START_NOT_STICKY
    }

    private fun listen() {
        try {
            val line = ServerSocket(PORT)
            val finder = DatagramSocket(PORT)
            doors = listOf(line, finder)
            registerReceiver(charger, IntentFilter(Intent.ACTION_BATTERY_CHANGED), RECEIVER_NOT_EXPORTED)
            thread(name = "camera door") { accept(line) }
            thread(name = "camera finder") { find(finder) }
            say(State.Ready)
        } catch (e: IOException) {
            Log.w(TAG, e)
            say(State.Failed("The network did not let PC wait for Omni. Switch it off and on."))
        }
    }

    private fun accept(door: ServerSocket) {
        while (true) {
            val socket = try { door.accept() } catch (_: IOException) { return }
            if (!knocking.tryAcquire()) { socket.close(); continue }
            thread(name = "camera visit") {
                // It is a guest only once its first packet has proved the key.
                val visit = try { Visit.of(this, socket, key()) } catch (_: IOException) { null } finally { knocking.release() }
                if (visit == null) { socket.close(); return@thread }
                visitor.getAndSet(visit)?.close()
                visit.run()
                if (visitor.compareAndSet(visit, null) && !door.isClosed) say(State.Ready)
            }
        }
    }

    private fun key() = store.camera()?.let(Pairing::decode)?.key

    private fun find(door: DatagramSocket) {
        val packet = DatagramPacket(ByteArray(256), 256)
        while (true) {
            try {
                packet.length = 256
                door.receive(packet)
                val words = answer(key() ?: continue, packet.data.copyOf(packet.length), store.cameraId(), store.phone()) ?: continue
                door.send(DatagramPacket(words, words.size, packet.socketAddress))
            } catch (e: IOException) {
                if (door.isClosed) return
                Log.w(TAG, e)
            }
        }
    }

    internal fun say(now: State) {
        state = now
        getSystemService(NotificationManager::class.java).notify(NOTE, notification(this, now))
    }

    override fun onDestroy() {
        if (doors.isNotEmpty()) unregisterReceiver(charger)
        ears.release()
        doors.forEach(AutoCloseable::close)
        doors = emptyList()
        visitor.getAndSet(null)?.close()
        state = State.Off
        getSystemService(NotificationManager::class.java).cancel(NOTE)
    }

    companion object {
        const val TAG = "PcCamera"
        const val OFF = "off"
        private const val NOTE = 54
        var state by mutableStateOf<State>(State.Off)
            private set

        fun allowed(context: Context) = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

        /** As the pairing and the switch in Settings say. Only while the app is open: Android lets a service that began later have no camera. */
        fun follow(context: Context) {
            val intent = Intent(context, CameraService::class.java)
            val store = Store(context)
            // It makes itself a foreground service, so that a refusal of Android's is no crash.
            if (store.cameraOn() && store.camera() != null && allowed(context)) try {
                context.startService(intent)
            } catch (e: IllegalStateException) {
                Log.w(TAG, e)
            } else context.stopService(intent)
        }

        private fun channel(context: Context) = NotificationChannel("camera", "Camera for the PC", NotificationManager.IMPORTANCE_LOW)
            .also { it.setShowBadge(false); context.getSystemService(NotificationManager::class.java).createNotificationChannel(it) }.id

        private fun open(context: Context) = PendingIntent.getActivity(context, NOTE, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)

        private fun notification(context: Context, state: State): Notification {
            val off = PendingIntent.getService(context, NOTE, Intent(context, CameraService::class.java).setAction(OFF), PendingIntent.FLAG_IMMUTABLE)
            return Notification.Builder(context, channel(context)).setSmallIcon(R.drawable.ic_tile).setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open(context))
                .setContentTitle(when (state) {
                    is State.Watched -> "The PC sees this camera"
                    is State.Failed -> "The camera cannot be used"
                    else -> "Ready as the PC's camera"
                })
                .setContentText(when (state) {
                    is State.Watched -> state.lens
                    is State.Failed -> state.why
                    else -> "The camera is off until Omni opens it"
                })
                .addAction(Notification.Action.Builder(Icon.createWithResource(context, R.drawable.ic_tile), "Switch off", off).build()).build()
        }

        /** After a restart or an update only the owner can bring the camera back, by opening the app. */
        fun remind(context: Context) {
            if (Store(context).run { !cameraOn() || camera() == null } || !allowed(context)) return
            val told = Notification.Builder(context, channel(context)).setSmallIcon(R.drawable.ic_tile).setContentIntent(open(context)).setAutoCancel(true)
                .setContentTitle("Tap to use this phone as the PC's camera").setContentText("Android asks for it once after a restart or an update").build()
            context.getSystemService(NotificationManager::class.java).notify(NOTE, told)
        }
    }
}

/** Omni on the line. */
private class Visit(private val service: CameraService, private val socket: Socket, private val line: Line, private val first: ByteArray) : AutoCloseable {
    private var eye: Eye? = null
    private var wish = Wish()
    private var lenses: List<Lens> = emptyList()
    @Volatile private var lens: Lens? = null

    fun run() {
        val power = service.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pc:camera")
        val wifi = service.getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "pc:camera")
        @SuppressLint("WakelockTimeout") // It ends with the line, and the line with six seconds of silence.
        power.acquire()
        wifi.acquire()
        try {
            lenses = lenses(service.getSystemService(CameraManager::class.java))
            if (lenses.isEmpty()) return fail("The phone shows no camera to the app.")
            line.send('A', JSONObject().put("name", Store(service).phone()).put("model", android.os.Build.MODEL).put("lenses", JSONArray(lenses.map(Lens::json))).toString().toByteArray())
            var order: ByteArray? = first
            while (true) {
                if (order != null) follow(JSONObject(String(order)))
                val (kind, bytes) = line.receive()
                order = bytes.takeIf { kind == 'O' }
            }
        } catch (_: IOException) {
            // Omni has left, or the network has.
        } catch (e: JSONException) {
            Log.w(CameraService.TAG, e)
        } catch (e: CameraAccessException) {
            Log.w(CameraService.TAG, e)
            fail("The phone's camera did not start.")
        } catch (e: IllegalStateException) {
            Log.w(CameraService.TAG, e)
            fail("The phone could not press the video together.")
        } finally {
            // Awake until the camera is off.
            try {
                close()
                eye?.close()
            } finally {
                power.release()
                wifi.release()
            }
        }
    }

    private fun follow(order: JSONObject) {
        val old = wish
        val asked = old.with(order)
        val to = lenses.firstOrNull { it.id == asked.lens } ?: lenses.first()
        wish = asked.copy(lens = to.id, size = asked.size.takeIf { it in to.sizes } ?: to.sizes.first())
        val from = lens
        lens = to
        if (from != to) service.say(State.Watched(to.name))
        val now = eye
        // Another lens begins anew, though it is only another zoom to Android: on the owner's Pixel the main one went on seeing for the telephoto.
        if (now != null && from == to && wish.size == old.size) return now.set(wish)
        now?.close()
        eye = Eye(service, to, wish, { bytes, whole, turn ->
            try { line.send('F', byteArrayOf(if (whole) 1 else 0, turn.toByte()), bytes) } catch (_: IOException) { close() }
        }, { inside ->
            val sees = lenses.firstOrNull { it.camera == lens?.camera && it.inside == inside }
            if (sees != null) try { line.send('S', JSONObject().put("sees", sees.id).toString().toByteArray()) } catch (_: IOException) { close() }
        }, ::fail)
    }

    /** Omni shows why, and the line ends. */
    private fun fail(why: String) {
        try { line.send('E', why.toByteArray()) } catch (_: IOException) {}
        close()
    }

    override fun close() {
        try { socket.close() } catch (_: IOException) {}
    }

    companion object {
        /** Whoever proves to be Omni. Throws for everybody else. */
        fun of(service: CameraService, socket: Socket, key: ByteArray?): Visit {
            if (key == null) throw IOException("not paired")
            socket.soTimeout = 6000
            socket.tcpNoDelay = true
            // A second of video at most: what waits here is seen late.
            socket.sendBufferSize = 256 * 1024
            val line = Line.meet(key, socket.getInputStream().buffered(), socket.getOutputStream())
            val (kind, order) = line.receive()
            if (kind != 'O') throw IOException("not Omni")
            return Visit(service, socket, line, order)
        }
    }
}
