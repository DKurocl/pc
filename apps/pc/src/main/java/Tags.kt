package ua.olex.pc

import android.content.Intent
import android.net.Uri
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.Tag
import android.nfc.tech.Ndef
import android.nfc.tech.NdefFormatable

/** Writing a scene to an NFC tag (docs/IDEAS.md 72): where it stands while the tag page is open. */
sealed interface TagWrite {
    data object Off : TagWrite
    data object Waiting : TagWrite
    data object Written : TagWrite
    data class Failed(val message: String) : TagWrite
}

/**
 * A tag holds `pc-scene://run/<id>` and an Android application record, so touching it opens PC (or its Play-less
 * install page never: the record names this package) and runs the scene. The scene itself stays on the phone.
 */
object Tags {
    const val SCHEME = "pc-scene"
    const val HOST = "run"

    fun uri(id: String): Uri = Uri.Builder().scheme(SCHEME).authority(HOST).appendPath(id).build()

    fun message(id: String): NdefMessage = NdefMessage(NdefRecord.createUri(uri(id)), NdefRecord.createApplicationRecord("ua.olex.pc"))

    /** The scene a tag's intent asks for, or null. */
    fun id(intent: Intent?): String? {
        val data = intent?.data ?: return null
        if (data.scheme != SCHEME || data.host != HOST) return null
        return data.pathSegments.singleOrNull()?.takeIf { it.matches(Regex("[A-Za-z0-9-]{1,40}")) }
    }

    /** Writes [id] to [tag]; returns why it could not, or null. */
    fun write(tag: Tag, id: String): String? {
        val msg = message(id)
        return try {
            val ndef = Ndef.get(tag)
            if (ndef != null) {
                ndef.connect()
                ndef.use {
                    if (!it.isWritable) return "This tag is locked"
                    if (it.maxSize < msg.byteArrayLength) return "This tag is too small"
                    it.writeNdefMessage(msg)
                }
                null
            } else {
                val blank = NdefFormatable.get(tag) ?: return "This tag cannot hold a scene"
                blank.connect()
                blank.use { it.format(msg) }
                null
            }
        } catch (_: Exception) {
            "The tag moved away. Hold it still and try again."
        }
    }
}
