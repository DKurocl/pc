package ua.olex.pc

import android.content.Intent
import android.content.pm.PackageManager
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
        remote = Remote(applicationContext, messages) { scan.launch(Unit) }
        val actions = object : Actions by remote {
            override fun pair() {
                if (checkSelfPermission(LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED) remote.pair()
                else { pendingPair = true; localNetwork.launch(LOCAL_NETWORK) }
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

    private companion object { const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK" }
}
