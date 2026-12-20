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
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.compose.ui.graphics.asAndroidBitmap
import ua.olex.family.Messages

/**
 * What the lock screen shows for the PC's media (docs/IDEAS.md 16), worked out from the PC's state so it can be
 * tested: the session in front, or null when nothing is there to control.
 */
data class LockCard(val title: String, val artist: String, val app: String, val playing: Boolean,
    val canPlayPause: Boolean, val canNext: Boolean, val canPrevious: Boolean, val art: String?) {
    companion object {
        fun of(link: Link): LockCard? {
            val media = (link as? Link.Online)?.state?.media ?: return null
            val s = media.sessions.firstOrNull { it.id == media.current } ?: media.sessions.firstOrNull { it.playing } ?: return null
            return LockCard(s.title.ifEmpty { s.app }, s.artist, s.app, s.playing, s.canPlayPause, s.canNext, s.canPrevious, s.art)
        }
    }
}

/**
 * Keeps the PC's media on the phone's lock screen and in the notification shade while PC is in the background.
 * It follows the PC's state with its own [Remote], and stops once nothing has played for [IDLE_MS] or the PC has
 * been out of reach for [LOST_MS], when the card is closed, or when the app opens again.
 */
class LockMediaService : Service() {
    private var remote: Remote? = null
    private var session: MediaSession? = null
    private val main = Handler(Looper.getMainLooper())
    /** The card on screen and whether its cover had arrived, so a cover that comes later is shown. */
    private var shown: Pair<LockCard?, Boolean>? = null
    private var lastPlaying = 0L
    private var lastOnline = 0L
    private val notes by lazy { getSystemService(NotificationManager::class.java) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        channel(this)
        when (intent?.action) {
            CLOSE -> { stop(); return START_NOT_STICKY }
            PLAY_PAUSE -> remote?.media(MediaAction.PLAY_PAUSE, null)
            NEXT -> remote?.media(MediaAction.NEXT, null)
            PREVIOUS -> remote?.media(MediaAction.PREVIOUS, null)
        }
        if (remote != null) return START_NOT_STICKY
        val s = MediaSession(this, "PC").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlayFromSearch(query: String?, extras: android.os.Bundle?) {
                    val card = shown?.first ?: return
                    if (!card.playing && card.canPlayPause && (liveAudioQuery(query) || card.title.equals(query?.trim(), true))) onPlay()
                }
                override fun onPlay() { remote?.media(MediaAction.PLAY_PAUSE, null) }
                override fun onPause() { remote?.media(MediaAction.PLAY_PAUSE, null) }
                override fun onSkipToNext() { remote?.media(MediaAction.NEXT, null) }
                override fun onSkipToPrevious() { remote?.media(MediaAction.PREVIOUS, null) }
                override fun onStop() { stop() }
            })
            isActive = true
        }
        session = s
        startForeground(NOTE, note(null, s), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        val r = Remote(applicationContext, Messages(), {})
        remote = r
        r.start()
        lastPlaying = System.currentTimeMillis(); lastOnline = lastPlaying
        main.post(tick)
        return START_NOT_STICKY
    }

    private val tick = object : Runnable {
        override fun run() {
            val r = remote ?: return
            val s = session ?: return
            val now = System.currentTimeMillis()
            val card = LockCard.of(r.ui.link)
            if (r.ui.link is Link.Online) lastOnline = now
            if (card?.playing == true) lastPlaying = now
            if (now - lastPlaying > IDLE_MS || now - lastOnline > LOST_MS) { stop(); return }
            val cover = card?.art?.let { r.ui.art[it] }
            if (card to (cover != null) != shown) {
                shown = card to (cover != null)
                s.setMetadata(MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, card?.title ?: "PC")
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, card?.artist ?: "")
                    .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, cover?.asAndroidBitmap())
                    .build())
                var actions = PlaybackState.ACTION_STOP
                if (card?.canPlayPause == true) actions = actions or PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE
                if (card?.canNext == true) actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT
                if (card?.canPrevious == true) actions = actions or PlaybackState.ACTION_SKIP_TO_PREVIOUS
                s.setPlaybackState(PlaybackState.Builder().setActions(actions)
                    .setState(if (card?.playing == true) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                    .build())
                notes?.notify(NOTE, note(card, s))
            }
            main.postDelayed(this, 1000)
        }
    }

    private fun action(name: String, code: Int): PendingIntent =
        PendingIntent.getService(this, code, Intent(this, LockMediaService::class.java).setAction(name), PendingIntent.FLAG_IMMUTABLE)

    private fun note(card: LockCard?, s: MediaSession): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle(card?.title ?: "PC media")
            .setContentText(card?.artist?.ifEmpty { null } ?: card?.app ?: "Looking at the PC")
            .setSubText(card?.app)
            .setContentIntent(open)
            .setDeleteIntent(action(CLOSE, 4))
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(card?.playing == true)
        val shownActions = ArrayList<Int>()
        fun add(icon: Int, title: String, name: String, code: Int) {
            b.addAction(Notification.Action.Builder(Icon.createWithResource(this, icon), title, action(name, code)).build())
            shownActions += shownActions.size
        }
        if (card?.canPrevious == true) add(R.drawable.ic_skip_previous, "Previous", PREVIOUS, 1)
        if (card?.canPlayPause == true) add(if (card.playing) R.drawable.ic_pause else R.drawable.ic_play_arrow, if (card.playing) "Pause" else "Play", PLAY_PAUSE, 2)
        if (card?.canNext == true) add(R.drawable.ic_skip_next, "Next", NEXT, 3)
        b.style = Notification.MediaStyle().setMediaSession(s.sessionToken).setShowActionsInCompactView(*shownActions.take(3).toIntArray())
        return b.build()
    }

    private fun stop() {
        main.removeCallbacks(tick)
        remote?.stop(); remote = null
        session?.release(); session = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        main.removeCallbacks(tick)
        remote?.stop(); remote = null
        session?.release(); session = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "pc_media"
        private const val NOTE = 31
        private const val CLOSE = "ua.olex.pc.media.CLOSE"
        private const val PLAY_PAUSE = "ua.olex.pc.media.PLAY_PAUSE"
        private const val NEXT = "ua.olex.pc.media.NEXT"
        private const val PREVIOUS = "ua.olex.pc.media.PREVIOUS"
        const val IDLE_MS = 10 * 60_000L
        const val LOST_MS = 2 * 60_000L

        fun channel(context: Context) {
            context.getSystemService(NotificationManager::class.java)
                ?.createNotificationChannel(NotificationChannel(CHANNEL, "PC media", NotificationManager.IMPORTANCE_LOW))
        }

        /** Called as the app goes to the background: shows the card when the setting is on and the PC is playing. */
        fun leaving(context: Context, link: Link) {
            if (!Store(context).lockMedia() || LockCard.of(link)?.playing != true) return
            runCatching { context.startForegroundService(Intent(context, LockMediaService::class.java)) }
        }

        /** Called as the app comes back: the app shows the media itself. */
        fun back(context: Context) {
            context.stopService(Intent(context, LockMediaService::class.java))
        }
    }
}
