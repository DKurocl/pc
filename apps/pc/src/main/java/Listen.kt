package ua.olex.pc

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.DataInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.util.concurrent.atomic.AtomicReference
import ua.olex.family.*

/** One 20 ms stereo packet. Validate both fields before allocating or reading the body. */
internal class AudioFrames(private val input: DataInputStream) {
    private var buffer = ByteArray(0)
    fun next(accept: (Int, ByteArray) -> Unit) {
        val rate = Integer.reverseBytes(input.readInt())
        val size = Integer.reverseBytes(input.readInt())
        if (rate !in 8000..192000 || size != rate / 50 * 4) throw IOException("Invalid PC audio frame")
        if (buffer.size != size) buffer = ByteArray(size)
        input.readFully(buffer)
        accept(rate, buffer)
    }
}

internal data class Listening(val active: Boolean = false, val rate: Int? = null, val failure: String? = null)

class ListenService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val connection = AtomicReference<HttpURLConnection?>()
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attrs)
        .setOnAudioFocusChangeListener({ if (it < 0) finish("Another app needs the phone's audio") }, main).build()
    @Volatile private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val host = intent?.getStringExtra("host")
        if (host == null) {
            finish()
            return START_NOT_STICKY
        }
        if (running) return START_NOT_STICKY
        val car = intent?.getBooleanExtra("car", false) == true
        if (car && (!CarAudio.requested() || !Store(this).carAudio())) {
            stopSelf()
            return START_NOT_STICKY
        }
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(CHANNEL, "PC audio", NotificationManager.IMPORTANCE_LOW))
        startForeground(NOTE, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        if (audio?.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            finish("The phone's audio is busy")
            return START_NOT_STICKY
        }
        running = true
        publish(Listening(active = true))
        Thread({
            val failure = try {
                play(host, car)
                "The PC stopped sending audio"
            } catch (e: AgentError) {
                e.message
            } catch (_: Exception) {
                "Lost PC audio. Check the output and connection, then try again."
            }
            main.post { if (running) finish(failure) }
        }, "PC audio").start()
        return START_NOT_STICKY
    }

    private fun play(host: String, car: Boolean) {
        val store = Store(this)
        val p = store.paired() ?: return
        val address = if (car) CarAudio.address(this, store, p) else host
        if (!running || (car && !store.carAudio())) return
        val agent = store.pc(p, address)
        val c = agent.audio(store.muteListening())
        connection.set(c)
        var track: AudioTrack? = null
        var current = 0
        try {
            if (!running) return
            if (c.responseCode != 200) throw AgentError(c.responseCode, "audio", "PC audio unavailable. Check that you are signed in.")
            val frames = AudioFrames(DataInputStream(c.inputStream.buffered()))
            while (running) frames.next { rate, pcm ->
                if (!running) return@next
                if (current != rate) {
                    track?.release()
                    track = null
                    val mask = AudioFormat.CHANNEL_OUT_STEREO
                    val encoding = AudioFormat.ENCODING_PCM_16BIT
                    val min = AudioTrack.getMinBufferSize(rate, mask, encoding)
                    if (min <= 0) throw IOException("Unsupported sample rate")
                    val output = AudioTrack.Builder().setAudioAttributes(attrs)
                        .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(encoding).setChannelMask(mask).build())
                        .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(maxOf(min, pcm.size * 3)).build()
                    track = output
                    output.play()
                    current = rate
                    main.post { if (running) publish(Listening(true, rate)) }
                }
                var sent = 0
                while (running && sent < pcm.size) {
                    val count = checkNotNull(track).write(pcm, sent, pcm.size - sent)
                    if (count <= 0) throw IOException("Audio stopped")
                    sent += count
                }
            }
        } finally {
            track?.release()
            connection.compareAndSet(c, null)
            c.disconnect()
        }
    }

    private fun notification(): Notification {
        val stop = PendingIntent.getService(this, 0, Intent(this, ListenService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_tile)
            .setContentTitle("PC audio").setContentText("Listening on this phone").setContentIntent(open)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_pause), "Stop", stop).build())
            .setOngoing(true).setDeleteIntent(stop).build()
    }

    private fun finish(error: String? = null) {
        publish(Listening(failure = error))
        release()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun release() {
        if (!running) return
        running = false
        audio?.abandonAudioFocusRequest(focus)
        connection.getAndSet(null)?.let { c -> Thread { c.disconnect() }.start() }
    }

    override fun onDestroy() {
        if (running) publish(Listening())
        release()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "listen"
        private const val NOTE = 32
        internal var status by mutableStateOf(Listening())
            private set

        private fun publish(value: Listening) {
            status = value
            CarAudio.changed(value)
        }

        fun start(context: Context, host: String, car: Boolean = false) {
            runCatching { context.startForegroundService(Intent(context, ListenService::class.java).putExtra("host", host).putExtra("car", car)) }
                .onFailure { publish(Listening(failure = "Could not start playback")) }
        }

        fun stop(context: Context) { context.stopService(Intent(context, ListenService::class.java)) }
    }
}

@Composable
internal fun ListenPage(ui: Ui, back: () -> Unit, status: Listening = ListenService.status) {
    val context = LocalContext.current
    val store = remember(context) { Store(context) }
    var mute by remember { mutableStateOf(store.muteListening()) }
    val link = ui.link as? Link.Online
    val state = link?.state
    val unavailable = when {
        state == null -> "Connect to the PC"
        !agentAtLeast(state.version, AUDIO_AGENT) -> "Update PC Agent to $AUDIO_AGENT or later"
        state.sound?.outputs?.none { it.isDefault } != false -> "Sign in and choose an output on the PC"
        else -> null
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (link != null && unavailable == null) ListenService.start(context, link.address)
    }
    PageScaffold("Listen on the phone", back) {
        if (!status.active && unavailable != null) {
            EmptyState(Glyph.HEADPHONES, "PC audio unavailable", unavailable)
            return@PageScaffold
        }
        val notes = context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true
        FamilyGroup("PC audio", listOf(
            { place -> FamilyRow(place, when {
                status.rate != null -> "Listening in stereo at ${status.rate} Hz"
                status.active -> "Connecting to the PC"
                else -> state?.sound?.outputs?.firstOrNull { it.isDefault }?.name ?: "PC output"
            }, status.failure ?: if (notes) "Stop here or from the notification" else "Notifications are off. Stop here when done.") },
            { place -> SwitchRow(place, "Mute the PC while listening",
                if (status.active) "Stop listening to change this" else "Restore the previous mute setting when you stop",
                mute, enabled = !status.active) { mute = it; store.muteListening(it) } },
        ))
        FamilyButton(if (status.active) "Stop" else "Start listening", {
            if (status.active) ListenService.stop(context)
            else if (link != null) {
                if (!notes) permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                else ListenService.start(context, link.address)
            }
        }, Modifier.padding(horizontal = 16.dp).fillMaxWidth(), kind = ButtonKind.PRIMARY, glyph = Glyph.HEADPHONES)
    }
}
