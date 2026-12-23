package ua.olex.pc

import android.content.Intent
import android.content.pm.PackageManager
import android.nfc.NfcAdapter
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.Modifier
import ua.olex.family.FamilyTheme
import ua.olex.family.Messages
import ua.olex.family.RevealState
import ua.olex.family.SplashHandoff
import ua.olex.family.splashReveal
import ua.olex.pc.camera.CameraService

class MainActivity : ComponentActivity() {
    private val messages = Messages()
    private lateinit var remote: Remote
    private var pendingPair = false

    private val scan = registerForActivityResult(ScanCode()) { text -> if (text != null) remote.scanned(text) }
    private val notify = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    // Android 17 asks before an app reaches the home network; pairing is the moment it is first needed.
    private val localNetwork = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (pendingPair) {
            pendingPair = false
            if (granted) remote.pair() else messages.show("PC needs the home network permission to reach the PC")
        }
        remote.stop(); remote.start()
    }

    // A page that took the volume keys (Presenter, Touchpad) gets them before Android changes the phone's volume.
    private fun volumeKey(code: Int) = VolumeKeys.handler != null &&
        (code == android.view.KeyEvent.KEYCODE_VOLUME_UP || code == android.view.KeyEvent.KEYCODE_VOLUME_DOWN)

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean {
        if (!volumeKey(keyCode)) return super.onKeyDown(keyCode, event)
        VolumeKeys.handler?.invoke(keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP)
        return true
    }

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean =
        volumeKey(keyCode) || super.onKeyUp(keyCode, event)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        remote = Remote(applicationContext, messages, onScan = { scan.launch(Unit) })
        val actions = object : Actions by remote {
            override fun pair() {
                if (checkSelfPermission(LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED) remote.pair()
                else { pendingPair = true; localNetwork.launch(LOCAL_NETWORK) }
            }

            override fun saveScene(scene: Scene) {
                remote.saveScene(scene)
                // A scheduled scene says how it went in a notification.
                if ((scene.at != null || scene.trigger != null) && checkSelfPermission(NOTIFY) != PackageManager.PERMISSION_GRANTED) notify.launch(NOTIFY)
            }

            override fun writeTag(scene: Scene) {
                val nfc = NfcAdapter.getDefaultAdapter(this@MainActivity)
                when {
                    nfc == null -> remote.tag(TagWrite.Failed("This phone has no NFC"))
                    !nfc.isEnabled -> remote.tag(TagWrite.Failed("Turn on NFC in Android settings, then try again"))
                    else -> {
                        remote.tag(TagWrite.Waiting)
                        nfc.enableReaderMode(this@MainActivity, { tag ->
                            val failed = Tags.write(tag, scene.id)
                            remote.tag(if (failed == null) TagWrite.Written else TagWrite.Failed(failed))
                            if (failed == null) runOnUiThread { nfc.disableReaderMode(this@MainActivity) }
                        }, NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or NfcAdapter.FLAG_READER_NFC_F or
                            NfcAdapter.FLAG_READER_NFC_V or NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS, null)
                    }
                }
            }

            override fun stopTag() {
                runCatching { NfcAdapter.getDefaultAdapter(this@MainActivity)?.disableReaderMode(this@MainActivity) }
                remote.tag(TagWrite.Off)
            }
        }
        val reveal = RevealState(start = 1f)
        SplashHandoff.install(this, reveal)
        setContent {
            FamilyTheme { PcApp(remote.ui, actions, messages, Modifier.splashReveal(reveal)) }
        }
        if (savedInstanceState == null) asked(intent)
    }

    /** A scene from a shortcut, a Quick Settings tile or the widget; run once the app is started. */
    private var scene: String? = null

    private fun asked(intent: Intent?) {
        if (intent?.action == android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) {
            // An exported activity can be launched by any app. Only the trusted car session can start the stream.
            if (liveAudioQuery(intent.getStringExtra(android.app.SearchManager.QUERY))) remote.offerListening()
            else messages.show("Try Live PC audio")
            setIntent(Intent(this, MainActivity::class.java))
            return
        }
        if (intent?.action == Intent.ACTION_SEND) {
            remote.clips.share(intent)
            setIntent(Intent(this, MainActivity::class.java))
            return
        }
        if (intent?.action == Outside.RUN) scene = intent.getStringExtra(Outside.SCENE)
        if (intent?.action == NfcAdapter.ACTION_NDEF_DISCOVERED) scene = Tags.id(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        asked(intent)
        scene?.let { scene = null; remote.runFromOutside(it) }
    }

    override fun onStart() {
        super.onStart()
        LockMediaService.back(this)
        remote.start()
        scene?.let { scene = null; remote.runFromOutside(it) }
        if (remote.ui.paired != null && checkSelfPermission(LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED) localNetwork.launch(LOCAL_NETWORK)
    }

    // Not in onStart: Android gives the camera only to a service that began while the app was already in front.
    override fun onResume() {
        super.onResume()
        CameraService.follow(this)
    }

    override fun onStop() {
        LockMediaService.leaving(this, remote.ui.link)
        remote.stop()
        super.onStop()
    }

    private companion object {
        const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        const val NOTIFY = android.Manifest.permission.POST_NOTIFICATIONS
    }
}
