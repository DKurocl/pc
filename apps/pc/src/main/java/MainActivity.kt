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
        remote.start()
        scene?.let { scene = null; remote.runFromOutside(it) }
        if (remote.ui.paired != null && checkSelfPermission(LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED) localNetwork.launch(LOCAL_NETWORK)
    }

    override fun onStop() {
        remote.stop()
        super.onStop()
    }

    private companion object {
        const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        const val NOTIFY = android.Manifest.permission.POST_NOTIFICATIONS
    }
}
