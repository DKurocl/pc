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

/** The paired PC Relay, reached through Tailscale. */
data class RelayPaired(val name: String, val host: String, val port: Int, val fingerprint: String)

/** Keeps the pairing in private preferences (excluded from backup and transfer) and the token sealed by a Keystore key. */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("pc", Context.MODE_PRIVATE)

    fun paired(): Paired? {
        val fp = prefs.getString("fingerprint", null) ?: return null
        return Paired(prefs.getString("name", "PC")!!, prefs.getString("home", null), prefs.getString("tailscale", null),
            prefs.getInt("port", PORT), prefs.getString("mac", "")!!, prefs.getString("broadcast", null), fp,
            prefs.getString("last", null), prefs.getString("version", null))
    }

    fun token(): String? = prefs.getString("token", null)?.let { runCatching { open(it) }.getOrNull() }

    fun save(code: PairCode, token: String, answered: String) {
        prefs.edit {
            putString("name", code.name).putString("home", code.home).putString("tailscale", code.tailscale)
            .putInt("port", code.port).putString("mac", code.mac).putString("broadcast", code.broadcast)
            .putString("fingerprint", code.fingerprint).putString("last", answered).remove("version")
            .putString("token", seal(token))
        }
    }

    /** What the agent reports about itself and the address that answered, so the next start tries it first. */
    fun seen(state: PcState, answered: String) {
        val home = state.addresses.home
        prefs.edit {
            putString("name", state.name).putString("version", state.version).putString("last", answered)
            if (home != null) putString("home", home)
            putString("tailscale", state.addresses.tailscale)
            if (state.wake.mac.isNotEmpty()) putString("mac", state.wake.mac)
            if (state.wake.broadcast != null) putString("broadcast", state.wake.broadcast)
        }
    }

    fun forget() { prefs.edit { clear() } }

    /** The touchpad's pointer speed, a multiplier of finger travel. */
    fun speed(): Float = prefs.getFloat("speed", 1.5f)
    fun speed(v: Float) { prefs.edit { putFloat("speed", v) } }

    fun relay(): RelayPaired? {
        val fp = prefs.getString("relay_fp", null) ?: return null
        val host = prefs.getString("relay_host", null) ?: return null
        return RelayPaired(prefs.getString("relay_name", "Relay")!!, host, prefs.getInt("relay_port", 47601), fp)
    }

    fun relayToken(): String? = prefs.getString("relay_token", null)?.let { runCatching { open(it) }.getOrNull() }

    fun saveRelay(code: RelayCode, token: String) {
        prefs.edit {
            putString("relay_name", code.name).putString("relay_host", code.tailscale).putInt("relay_port", code.port)
            .putString("relay_fp", code.fingerprint).putString("relay_token", seal(token))
        }
    }

    fun forgetRelay() {
        prefs.edit {
            remove("relay_name"); remove("relay_host"); remove("relay_port"); remove("relay_fp"); remove("relay_token")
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
