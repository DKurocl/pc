package ua.olex.pc

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The one paired PC as the phone remembers it. [last] is the address that answered last. */
data class Paired(
    val name: String, val home: String?, val tailscale: String?, val port: Int, val mac: String, val broadcast: String?,
    val fingerprint: String, val last: String?, val version: String?,
)

/**
 * The paired PC Relay: paired at home on [lan], reached from away through the router's [public] endpoint
 * (`host:port`, set in Settings) or, when it has one, its [tailscale] address.
 */
data class RelayPaired(val name: String, val lan: String, val port: Int, val public: String?, val tailscale: String?, val fingerprint: String,
    val ready: Boolean = false,
) {
    /** Where to send Wake from away, in order: the public endpoint, then Tailscale. */
    fun away(): List<Pair<String, Int>> = listOfNotNull(public?.let(Endpoint::parse), tailscale?.let { it to port })
}

/** Keeps the pairing in private preferences (excluded from backup and transfer) and the token sealed by a Keystore key. */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("pc", Context.MODE_PRIVATE)
    private val resolver = context.contentResolver

    fun paired(): Paired? {
        val fp = prefs.getString("fingerprint", null) ?: return null
        return Paired(prefs.getString("name", "PC")!!, prefs.getString("home", null), prefs.getString("tailscale", null),
            prefs.getInt("port", PORT), prefs.getString("mac", "")!!, prefs.getString("broadcast", null), fp,
            prefs.getString("last", null), prefs.getString("version", null))
    }

    fun token(): String? = prefs.getString("token", null)?.let { runCatching { open(it) }.getOrNull() }

    fun save(code: PairCode, token: String, answered: String) {
        prefs.edit {
            remove("watch_id")
            remove("car_audio")
            putString("name", code.name).putString("home", code.home).putString("tailscale", code.tailscale)
            .putInt("port", code.port).putString("mac", code.mac).putString("broadcast", code.broadcast)
            .putString("fingerprint", code.fingerprint).putString("last", answered).remove("version")
            .putString("token", seal(token)).remove("control_pc")
        }
    }

    /** What the agent reports about itself and the address that answered, so the next start tries it first. */
    fun seen(state: PcState, answered: String) {
        val home = state.addresses.home
        prefs.edit {
            putString("name", state.name).putString("version", state.version)
            if (!answered.startsWith(RELAY_PREFIX)) putString("last", answered)
            if (home != null) putString("home", home)
            putString("tailscale", state.addresses.tailscale)
            if (state.wake.mac.isNotEmpty()) putString("mac", state.wake.mac)
            if (state.wake.broadcast != null) putString("broadcast", state.wake.broadcast)
        }
    }

    fun clipHistory(): List<String> {
        val value = prefs.getString("clip_history", null) ?: return emptyList()
        val entries = org.json.JSONArray(open(value))
        return List(minOf(10, entries.length())) { entries.getString(it) }.filter(ClipText::valid)
    }

    fun clipHistory(entries: List<String>) {
        prefs.edit {
            if (entries.isEmpty()) remove("clip_history")
            else putString("clip_history", seal(org.json.JSONArray(entries).toString()))
        }
    }

    fun lastRecap(pin: String) = prefs.getLong("recap:$pin", 0)
    fun lastRecap(pin: String, stamp: Long) { prefs.edit { putLong("recap:$pin", stamp) } }

    fun updateReminder() = prefs.getLong("update_reminder", 0L)
    fun updateReminder(until: Long) { prefs.edit { putLong("update_reminder", until) } }

    fun carAudio() = prefs.getBoolean("car_audio", false)
    fun carAudio(on: Boolean) { prefs.edit { putBoolean("car_audio", on) } }

    fun watchId() = prefs.getLong("watch_id", 0L)
    fun watchId(id: Long) { prefs.edit { putLong("watch_id", id) } }

    fun healthAlerts() = prefs.getBoolean("health_alerts", false)
    fun healthAlerts(on: Boolean) { prefs.edit { putBoolean("health_alerts", on) } }

    fun forget() { prefs.edit { clear() } }

    /** The scenes (docs/IDEAS.md 69): kept on this phone, since they start with Wake, which the PC cannot do itself. */
    fun scenes(): List<Scene> = Scenes.decode(prefs.getString("scenes", null))
    fun scenes(list: List<Scene>) { prefs.edit { putString("scenes", Scenes.encode(list)) } }

    /** The owner's own shortcuts per app (docs/IDEAS.md 12). */
    fun hotkeys(): Map<String, List<Hotkey>> = Hotkeys.decode(prefs.getString("hotkeys", null))
    fun hotkeys(all: Map<String, List<Hotkey>>) { prefs.edit { putString("hotkeys", Hotkeys.encode(all)) } }

    /** The timer the phone set its warning for, as "action:due", so the same timer is not set again on every event. */
    fun warned(): String? = prefs.getString("timer_warned", null)
    fun warned(v: String?) { prefs.edit { putString("timer_warned", v) } }
    fun warnedPc(): String? = prefs.getString("timer_pc", null)
    fun warnedPc(v: String) { prefs.edit { putString("timer_pc", v) } }

    /** Whether the phone was at home at the last look, for home and away triggers; null before the first. */
    fun wasHome(): Boolean? = if (prefs.contains("was_home")) prefs.getBoolean("was_home", false) else null
    fun wasHome(v: Boolean) { prefs.edit { putBoolean("was_home", v) } }

    /** The touchpad's pointer speed, a multiplier of finger travel. */
    /** Whether the PC's media shows on the lock screen while PC is in the background (docs/IDEAS.md 16). */
    fun muteListening(): Boolean = prefs.getBoolean("mute_listening", false)
    fun muteListening(on: Boolean) { prefs.edit { putBoolean("mute_listening", on) } }

    fun lockMedia(): Boolean = prefs.getBoolean("lock_media", false)
    fun lockMedia(on: Boolean) { prefs.edit { putBoolean("lock_media", on) } }

    /** What Omni gave this phone to be its camera (SPEC.md 1.54); null until the paired PC has passed it on. */
    fun camera(): String? = prefs.getString("camera_pair", null)?.let { runCatching { open(it) }.getOrNull() }
    fun camera(pair: String) { prefs.edit { putString("camera_pair", seal(pair)) } }

    fun cameraOn(): Boolean = prefs.getBoolean("camera_on", true)
    fun cameraOn(on: Boolean) { prefs.edit { putBoolean("camera_on", on) } }

    /** Tells this phone from another one of the same model. */
    fun cameraId(): ByteArray = Base64.decode(prefs.getString("camera_id", null)
        ?: Base64.encodeToString(ua.olex.pc.camera.random(8), Base64.NO_WRAP).also { prefs.edit { putString("camera_id", it) } }, Base64.NO_WRAP)

    /** The name the owner gave this phone. */
    fun phone(): String = (android.provider.Settings.Global.getString(resolver, android.provider.Settings.Global.DEVICE_NAME) ?: android.os.Build.MODEL).take(60)

    fun speed(): Float = prefs.getFloat("speed", 1.5f)
    fun speed(v: Float) { prefs.edit { putFloat("speed", v) } }

    /** A relay paired before mutual TLS (it has no home address here) no longer counts: it must be paired again. */
    fun relay(): RelayPaired? {
        val fp = prefs.getString("relay_fp", null) ?: return null
        val lan = prefs.getString("relay_lan", null) ?: return null
        return RelayPaired(prefs.getString("relay_name", "Relay")!!, lan, prefs.getInt("relay_port", 47601),
            prefs.getString("relay_public", null), prefs.getString("relay_tailscale", null), fp,
            prefs.getString("control_pc", null)?.let { it == prefs.getString("fingerprint", null) } == true)
    }

    fun controlReady(pc: String?) { prefs.edit { putString("control_pc", pc) } }

    fun relayToken(): String? = prefs.getString("relay_token", null)?.let { runCatching { open(it) }.getOrNull() }

    fun saveRelay(code: RelayCode, token: String) {
        prefs.edit {
            remove("relay_host").remove("control_pc")
            putString("relay_name", code.name).putString("relay_lan", code.lan).putInt("relay_port", code.port)
            .putString("relay_public", code.public).putString("relay_tailscale", code.tailscale)
            .putString("relay_fp", code.fingerprint).putString("relay_token", seal(token))
        }
    }

    /** The router's address and forwarded port the owner typed in Settings, or null to clear it. */
    fun relayPublic(endpoint: String?) { prefs.edit { putString("relay_public", endpoint) } }

    fun forgetRelay() {
        prefs.edit {
            remove("relay_name"); remove("relay_host"); remove("relay_lan"); remove("relay_public"); remove("relay_tailscale")
            remove("control_pc"); remove("relay_port"); remove("relay_fp"); remove("relay_token")
            remove("relay_seen"); remove("relay_reported"); putBoolean("relay_drop", true)
        }
    }

    /** When the relay last answered (Unix seconds), and what of it the PC's tray already knows (SPEC.md 1.11). */
    fun relaySeen(): Long = prefs.getLong("relay_seen", 0)
    fun relaySeen(unix: Long) { prefs.edit { putLong("relay_seen", unix).putBoolean("relay_drop", false) } }
    fun relayReported(): Long = prefs.getLong("relay_reported", 0)
    fun relayReported(unix: Long) { prefs.edit { putLong("relay_reported", unix) } }
    /** The relay was forgotten and the PC has not been told yet. */
    fun relayDrop(): Boolean = prefs.getBoolean("relay_drop", false)
    fun relayDropped() { prefs.edit { putBoolean("relay_drop", false) } }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
        }.generateKey()
    }

    private fun seal(text: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(c.iv + c.doFinal(text.toByteArray()), Base64.NO_WRAP)
    }

    private fun open(sealed: String): String {
        val all = Base64.decode(sealed, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, all, 0, 12)) }
        return String(c.doFinal(all, 12, all.size - 12))
    }

    private companion object { const val ALIAS = "pc-token" }
}
