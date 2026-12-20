package ua.olex.pc

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.MediaDescription
import android.media.MediaMetadata
import android.media.browse.MediaBrowser.MediaItem
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.service.media.MediaBrowserService
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import ua.olex.family.RowPlace
import ua.olex.family.SwitchRow

private const val HOST = "com.google.android.projection.gearhead"
private const val LIVE = "pc-live"
private const val ROOT = "pc-audio"
private const val TITLE = "Live PC audio"

internal fun autoHost(name: String, uid: Int, installedUid: Int, flags: Int) =
    name == HOST && uid >= 0 && uid == installedUid &&
        flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0

internal fun liveAudioQuery(text: String?) = text.orEmpty().trim().lowercase() in
    setOf("", "pc", "live pc audio", "pc audio", "pc sound", "звук пк")

internal fun carCanPlay(state: PcState) = agentAtLeast(state.version, AUDIO_AGENT) && state.signedIn &&
    state.logon.screen == null && state.sound?.outputs?.any { it.isDefault } == true

/** One live media item. Browsing never starts audio or contacts Windows. */
class CarAudio : MediaBrowserService() {
    private lateinit var session: MediaSession
    private var requested = false

    private fun trusted(name: String, uid: Int): Boolean {
        val store = Store(this)
        if (name != HOST || !store.carAudio() || store.paired() == null) return false
        val app = runCatching { packageManager.getApplicationInfo(HOST, PackageManager.ApplicationInfoFlags.of(0)) }
            .getOrNull() ?: return false
        return autoHost(name, uid, app.uid, app.flags)
    }

    override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: Bundle?): BrowserRoot? =
        if (trusted(clientPackageName, clientUid)) BrowserRoot(ROOT, null) else null

    override fun onLoadChildren(parentId: String, result: Result<MutableList<MediaItem>>) {
        val client = currentBrowserInfo
        val rows = mutableListOf<MediaItem>()
        if (parentId == ROOT && trusted(client.packageName, client.uid)) {
            rows += MediaItem(MediaDescription.Builder().setMediaId(LIVE).setTitle(TITLE).build(), MediaItem.FLAG_PLAYABLE)
        }
        result.sendResult(rows)
    }

    override fun onCreate() {
        super.onCreate()
        session = MediaSession(this, TITLE)
        session.setCallback(object : MediaSession.Callback() {
            private fun allowed(): Boolean {
                val controller = session.currentControllerInfo
                return trusted(controller.packageName, controller.uid)
            }

            override fun onPlayFromSearch(query: String?, extras: Bundle?) {
                if (!allowed()) return
                if (liveAudioQuery(query)) onPlay()
                else if (!requested) render(Listening(failure = "Try Live PC audio"))
            }
            override fun onPlayFromMediaId(mediaId: String?, extras: Bundle?) { if (mediaId == LIVE) onPlay() }
            override fun onPlay() {
                if (!allowed() || requested) return
                if (ListenService.status.active) { render(Listening(failure = "Stop phone playback first")); return }
                requested = true
                render(Listening(active = true))
                ListenService.start(this@CarAudio, "", car = true)
            }
            override fun onPause() = onStop()
            override fun onStop() { if (allowed()) halt() }
        })
        session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_MEDIA_ID, LIVE)
            .putString(MediaMetadata.METADATA_KEY_TITLE, TITLE).build())
        setSessionToken(session.sessionToken)
        render(Listening())
        browser = this
    }

    private fun render(value: Listening) {
        val state = when {
            value.failure != null -> PlaybackState.STATE_ERROR
            !value.active -> PlaybackState.STATE_STOPPED
            value.rate == null -> PlaybackState.STATE_BUFFERING
            else -> PlaybackState.STATE_PLAYING
        }
        val actions = if (value.active) PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_STOP
            else PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PLAY_FROM_MEDIA_ID or PlaybackState.ACTION_PLAY_FROM_SEARCH
        val builder = PlaybackState.Builder().setActions(actions)
            .setState(state, PlaybackState.PLAYBACK_POSITION_UNKNOWN, if (state == PlaybackState.STATE_PLAYING) 1f else 0f)
        if (value.failure != null) builder.setErrorMessage(value.failure)
        session.setPlaybackState(builder.build())
        session.isActive = value.active
    }

    private fun halt() {
        if (!requested) return
        requested = false
        ListenService.stop(this)
        render(Listening())
    }

    override fun onDestroy() {
        halt()
        browser = null
        session.release()
        super.onDestroy()
    }

    companion object {
        private var browser: CarAudio? = null
        internal fun requested() = browser?.requested == true
        internal fun changed(value: Listening) {
            val current = browser ?: return
            if (!current.requested) return
            if (!value.active) current.requested = false
            current.render(value)
        }
        internal fun disable() { browser?.halt() }

        /** Called inside ListenService's audio thread after an explicit Play. */
        internal fun address(context: Context, store: Store, pc: Paired): String {
            check(store.carAudio())
            return store.addresses(pc, Remote.home(context, pc)).first { (host, _) ->
                runCatching { carCanPlay(store.pc(pc, host).state(connectMs = 2000)) }.getOrDefault(false)
            }.first
        }
    }
}

@Composable
internal fun CarSetting(place: RowPlace) {
    val context = LocalContext.current
    val store = remember(context) { Store(context) }
    var on by remember { mutableStateOf(store.carAudio()) }
    SwitchRow(place, "Android Auto audio", "Offer live PC sound in Android Auto. Play sends all PC sound to the car, including private audio.", on) {
        store.carAudio(it)
        on = it
        if (!it) CarAudio.disable()
    }
}
