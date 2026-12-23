package ua.olex.pc.camera

import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/*
 * How Omni on the PC and this phone talk (SPEC.md 1.54). The other half is omni/src/modules/devices/camera/phone.rs in
 * DKurocl/library, and both are tested against the same numbers.
 *
 * Omni makes a key of 32 random bytes and hands it over through the paired PC. Whoever has it is Omni, and nobody else gets an answer. Finding the
 * phone is one packet each way, both signed with it. A line begins with 16 random bytes from each side; from them and the key come
 * two keys, one for each direction, and everything after that is sealed with AES-256-GCM and numbered.
 */

/** TCP for the line, UDP for finding the phone. */
const val PORT = 47650
private const val MARK = "OMC1"
private const val NONCE = 16
private const val SIGN = 32
/** An order is a few words. */
private const val LARGEST = 64 * 1024

/** What Omni hands over. */
class Pairing(val key: ByteArray, val pc: String) {
    fun encode() = "omnicam:1:" + Base64.getUrlEncoder().withoutPadding().encodeToString(key) + ":" + pc

    companion object {
        fun decode(text: String): Pairing? {
            val parts = text.split(":", limit = 4)
            if (parts.size != 4 || parts[0] != "omnicam" || parts[1] != "1") return null
            val key = try { Base64.getUrlDecoder().decode(parts[2]) } catch (_: IllegalArgumentException) { return null }
            return Pairing(key, parts[3].trim().take(40)).takeIf { key.size == 32 && it.pc.isNotEmpty() }
        }
    }
}

fun random(size: Int) = ByteArray(size).also { SecureRandom().nextBytes(it) }

fun sign(key: ByteArray, vararg parts: ByteArray): ByteArray =
    Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); parts.forEach(::update); doFinal() }

/** The answer to a packet that asks for this phone, or null if it does not come from Omni. */
fun answer(key: ByteArray, asked: ByteArray, id: ByteArray, name: String): ByteArray? {
    if (asked.size != MARK.length + NONCE + SIGN || String(asked, 0, MARK.length, Charsets.US_ASCII) != MARK) return null
    val nonce = asked.copyOfRange(MARK.length, MARK.length + NONCE)
    if (!MessageDigest.isEqual(sign(key, "find".toByteArray(), nonce), asked.copyOfRange(asked.size - SIGN, asked.size))) return null
    val body = MARK.toByteArray() + id + name.toByteArray()
    return body + sign(key, "here".toByteArray(), nonce, body)
}

/** One line to Omni, sealed. Any thread may [send], one of them receives. */
class Line private constructor(private val input: DataInputStream, private val output: OutputStream, private val mine: SecretKeySpec, private val theirs: SecretKeySpec) {
    private var sent = 0L
    private var received = 0L
    private val seal = Cipher.getInstance("AES/GCM/NoPadding")
    private val open = Cipher.getInstance("AES/GCM/NoPadding")

    /** A kind and what belongs to it, in one or two parts. */
    @Synchronized fun send(kind: Char, head: ByteArray, body: ByteBuffer? = null) {
        seal.init(Cipher.ENCRYPT_MODE, mine, GCMParameterSpec(128, number(sent++)))
        val size = 1 + head.size + (body?.remaining() ?: 0)
        val packet = ByteBuffer.allocate(4 + size + 16).putInt(size + 16)
        seal.update(ByteBuffer.wrap(byteArrayOf(kind.code.toByte()) + head), packet)
        if (body != null) seal.update(body, packet)
        seal.doFinal(ByteBuffer.allocate(0), packet)
        output.write(packet.array(), 0, packet.position())
    }

    /** The next kind and its bytes. An [IOException] ends the line: it was cut, or somebody else wrote on it. */
    fun receive(): Pair<Char, ByteArray> {
        val size = input.readInt()
        if (size !in 17..LARGEST) throw IOException("not Omni")
        val sealed = ByteArray(size).also(input::readFully)
        open.init(Cipher.DECRYPT_MODE, theirs, GCMParameterSpec(128, number(received++)))
        val plain = try { open.doFinal(sealed) } catch (e: java.security.GeneralSecurityException) { throw IOException("not Omni", e) }
        return Char(plain[0].toInt() and 0xff) to plain.copyOfRange(1, plain.size)
    }

    companion object {
        private fun number(n: Long) = ByteBuffer.allocate(12).putInt(0).putLong(n).array()

        private fun keys(key: ByteArray, pc: ByteArray, phone: ByteArray) =
            listOf("pc", "phone").map { SecretKeySpec(sign(key, it.toByteArray(), pc, phone), "AES") }

        /** The phone's side of the first words. Omni has proved nothing yet: that takes its first packet. */
        fun meet(key: ByteArray, input: InputStream, output: OutputStream, own: ByteArray = random(NONCE)): Line {
            val data = DataInputStream(input)
            val first = ByteArray(MARK.length + NONCE)
            try { data.readFully(first) } catch (e: EOFException) { throw IOException("not Omni", e) }
            if (String(first, 0, MARK.length, Charsets.US_ASCII) != MARK) throw IOException("not Omni")
            output.write(own)
            val (pc, phone) = keys(key, first.copyOfRange(MARK.length, first.size), own)
            return Line(data, output, mine = phone, theirs = pc)
        }

        /** The PC's side, for the tests. */
        internal fun call(key: ByteArray, input: InputStream, output: OutputStream, own: ByteArray = random(NONCE)): Line {
            output.write(MARK.toByteArray() + own)
            val data = DataInputStream(input)
            val (pc, phone) = keys(key, own, ByteArray(NONCE).also(data::readFully))
            return Line(data, output, mine = pc, theirs = phone)
        }
    }
}
