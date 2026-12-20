package ua.olex.pc.relay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.math.BigInteger
import java.net.ServerSocket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date
import java.util.concurrent.Executors
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.security.auth.x500.X500Principal

/** The relay's one state, shared by its screen and its service (one process). */
object Relay {
    @Volatile private var pairing: Pairing? = null

    fun pairing(context: Context): Pairing = pairing ?: synchronized(this) {
        pairing ?: Pairing(prefsKeep(context.applicationContext)).also { pairing = it }
    }

    private fun prefsKeep(context: Context) = object : Keep {
        private val prefs = context.getSharedPreferences("relay", Context.MODE_PRIVATE)
        override fun get(key: String) = prefs.getString(key, null)
        override fun put(key: String, value: String?) {
            prefs.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply()
        }
    }

    fun name(): String = (Build.MANUFACTURER + " " + Build.MODEL).trim()
}

/** The relay's self-signed certificate, made once in the Android Keystore; PC pins its SHA-256. */
object Tls {
    private const val ALIAS = "relay-tls"

    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    fun certificate(): X509Certificate {
        val ks = store()
        if (!ks.containsAlias(ALIAS)) {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
                initialize(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256)
                    .setCertificateSubject(X500Principal("CN=PC Relay"))
                    .setCertificateSerialNumber(BigInteger.ONE)
                    .setCertificateNotBefore(Date(1_700_000_000_000))
                    .setCertificateNotAfter(Date(4_102_444_800_000))
                    .build())
            }.generateKeyPair()
        }
        return ks.getCertificate(ALIAS) as X509Certificate
    }

    fun fingerprint(): String = Pairing.hex(MessageDigest.getInstance("SHA-256").digest(certificate().encoded))

    fun context(): SSLContext {
        certificate()
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store(), null) }
        return SSLContext.getInstance("TLSv1.3").apply { init(kmf.keyManagers, null, null) }
    }
}

/**
 * Keeps the relay listening: a foreground service that holds the CPU and Wi-Fi awake (the relay lives on a
 * charger) and serves the API over TLS 1.3 on [PORT].
 */
class RelayService : Service() {
    private var server: ServerSocket? = null
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null
    private val workers = Executors.newFixedThreadPool(2)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(1, notification())
        if (server == null) start()
        return START_STICKY
    }

    // Held for as long as the relay runs, on purpose: it lives on a charger and must answer at any moment.
    @android.annotation.SuppressLint("WakelockTimeout")
    private fun start() {
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pcrelay:serve")
            .apply { setReferenceCounted(false); acquire() }
        @Suppress("DEPRECATION")
        wifi = getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "pcrelay:serve")
            .apply { setReferenceCounted(false); acquire() }
        val api = Api(Relay.pairing(this), Relay::name, versionName()) { mac, broadcast ->
            Magic.send(mac, listOfNotNull(broadcast) + Networks.broadcasts())
            Log.i(TAG, "woke $mac")
        }
        Thread({ serve(api) }, "relay-accept").start()
    }

    private fun serve(api: Api) {
        val s = runCatching {
            (Tls.context().serverSocketFactory.createServerSocket(PORT) as SSLServerSocket).apply {
                enabledProtocols = arrayOf("TLSv1.3")
            }
        }.getOrElse { Log.e(TAG, "cannot listen", it); stopSelf(); return }
        server = s
        while (!s.isClosed) {
            val c = runCatching { s.accept() }.getOrNull() ?: continue
            workers.execute {
                runCatching {
                    c.use {
                        it.soTimeout = 10_000
                        val r = Http.read(it.getInputStream()) ?: return@use
                        val (status, body) = api.handle(r)
                        Http.write(it.getOutputStream(), status, body)
                    }
                }
            }
        }
    }

    private fun versionName(): String =
        runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "1"

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Relay", NotificationManager.IMPORTANCE_MIN))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle("PC Relay is on")
            .setContentText("Waiting to wake the PC")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        runCatching { server?.close() }
        workers.shutdownNow()
        wake?.release()
        wifi?.release()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "PCRelay"
        private const val CHANNEL = "relay"
        fun start(context: Context) = context.startForegroundService(Intent(context, RelayService::class.java))
    }
}

/** Starts the relay after a reboot or an update, so it needs no hands once set up. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            RelayService.start(context)
        }
    }
}
