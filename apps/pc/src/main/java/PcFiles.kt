package ua.olex.pc

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.SystemClock
import android.os.storage.StorageManager
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import android.webkit.MimeTypeMap
import java.io.FileNotFoundException
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

const val FILES_AGENT = "1.17.0"
internal const val FILE_BLOCK = 256 * 1024

internal data class PcItem(val id: String, val name: String, val folder: Boolean, val size: Long, val modified: Long,
    val recycle: Boolean = false) {
    val mime get() = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
        ?: if (name.endsWith(".jpg", true) || name.endsWith(".jpeg", true)) "image/jpeg" else "application/octet-stream"
}

internal data class FileListing(val items: List<PcItem>, val more: Boolean) {
    companion object {
        fun parse(text: String): FileListing {
            val root = JSONObject(text)
            val items = root.getJSONArray("items")
            return FileListing(List(items.length()) { i ->
                val item = items.getJSONObject(i)
                val folder = item.getBoolean("folder")
                val name = item.getString("name")
                require(name.isNotBlank() && (folder || name.none { it in "/\\:\u0000" }))
                PcItem(item.getString("id"), name, folder, item.getLong("size").also { require(it >= 0) },
                    item.getLong("modified"), !folder && item.getBoolean("recycle"))
            }, root.getBoolean("more"))
        }
    }
}

internal object FilesWire {
    fun camera() = Json.obj("action" to "camera")
    fun list(folder: String, sort: String, page: Int) =
        Json.obj("action" to "list", "folder" to folder, "sort" to sort, "page" to page)
    fun read(id: String, offset: Long) = Json.obj("action" to "read", "id" to id, "offset" to offset)
    fun recycle(id: String) = Json.obj("action" to "recycle", "id" to id, "confirm" to true)
}

internal fun Agent.files(request: String) = call("POST", "/v1/files", request, readMs = 15_000)

/** Seekable remote file with a one-block cache. A short reply must never look like a complete download. */
internal class FileBlocks(private val size: Long, private val read: (Long) -> ByteArray) {
    private var start = -1L
    private var bytes = byteArrayOf()

    fun copy(offset: Long, length: Int, output: ByteArray): Int {
        require(offset >= 0 && length in 0..output.size)
        if (offset >= size || length == 0) return 0
        val base = offset / FILE_BLOCK * FILE_BLOCK
        if (base != start) {
            val block = read(base)
            if (block.size.toLong() != minOf(size - base, FILE_BLOCK.toLong())) throw IOException("Incomplete block")
            bytes = block
            start = base
        }
        val from = (offset - start).toInt()
        val n = minOf(length, bytes.size - from)
        bytes.copyInto(output, 0, from, from + n)
        return n
    }
}

internal suspend fun savePcFile(context: Context, agent: Agent, item: PcItem, photos: Boolean, progress: (Long) -> Unit) {
    val resolver = context.contentResolver
    val image = photos && item.mime.startsWith("image/")
    val folder = if (image) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_DOWNLOADS
    val collection = if (image) MediaStore.Images.Media.EXTERNAL_CONTENT_URI else MediaStore.Downloads.EXTERNAL_CONTENT_URI
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, item.name)
        put(MediaStore.MediaColumns.MIME_TYPE, item.mime)
        put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/PC")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = checkNotNull(resolver.insert(collection, values))
    var complete = false
    try {
        val blocks = FileBlocks(item.size) { agent.files(FilesWire.read(item.id, it)) }
        checkNotNull(resolver.openOutputStream(uri)).use { output ->
            val buffer = ByteArray(FILE_BLOCK)
            var offset = 0L
            do {
                currentCoroutineContext().ensureActive()
                if (item.size == 0L) check(agent.files(FilesWire.read(item.id, 0)).isEmpty())
                val n = blocks.copy(offset, buffer.size, buffer)
                output.write(buffer, 0, n)
                offset += n
                progress(offset)
            } while (offset < item.size)
        }
        currentCoroutineContext().ensureActive()
        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        check(resolver.update(uri, values, null, null) == 1)
        complete = true
    } finally {
        if (!complete) runCatching { resolver.delete(uri, null, null) }
    }
}

/** A one-file read grant to the selected Android viewer. The PC address and credentials never cross the URI. */
class PcFileProvider : ContentProvider() {
    private data class Grant(val item: PcItem, val fingerprint: String, val address: String, var used: Long)

    companion object {
        private val grants = LinkedHashMap<Uri, Grant>()
        private const val EXPIRY = 30 * 60_000L

        internal fun open(context: Context, pc: Paired, address: String, file: PcItem) {
            val uri = Uri.Builder().scheme("content").authority(context.packageName + ".read")
                .appendPath(UUID.randomUUID().toString()).appendPath(file.name).build()
            synchronized(grants) {
                grants.entries.removeAll { SystemClock.elapsedRealtime() - it.value.used >= EXPIRY }
                if (grants.size >= 24) grants.remove(grants.keys.first())
                grants[uri] = Grant(file, pc.fingerprint, address, SystemClock.elapsedRealtime())
            }
            val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, file.mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            try {
                context.startActivity(intent)
            } catch (e: Exception) {
                synchronized(grants) { grants.remove(uri) }
                throw e
            }
        }

        private fun resolve(uri: Uri): Grant = synchronized(grants) {
            val grant = grants[uri] ?: throw FileNotFoundException()
            val now = SystemClock.elapsedRealtime()
            if (now - grant.used >= EXPIRY) {
                grants.remove(uri)
                throw FileNotFoundException()
            }
            grant.used = now
            grant
        }
    }

    override fun onCreate() = true
    override fun getType(uri: Uri): String? = runCatching { resolve(uri).item.mime }.getOrNull()

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?,
        sortOrder: String?): Cursor? {
        val file = runCatching { resolve(uri).item }.getOrNull() ?: return null
        val fields = mapOf(OpenableColumns.DISPLAY_NAME to file.name, OpenableColumns.SIZE to file.size)
        val names = projection?.filter { it in fields } ?: fields.keys.toList()
        return MatrixCursor(names.toTypedArray()).apply { addRow(names.map { fields[it] }) }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException()
        val grant = resolve(uri)
        val app = checkNotNull(context).applicationContext
        val manager = checkNotNull(app.getSystemService(StorageManager::class.java))
        val store by lazy { Store(app) }
        val agent by lazy {
            val pc = checkNotNull(store.paired())
            check(pc.fingerprint == grant.fingerprint)
            store.pc(pc, grant.address)
        }
        val blocks = FileBlocks(grant.item.size) { offset ->
            check(resolve(uri) === grant)
            check(store.paired()?.fingerprint == grant.fingerprint)
            agent.files(FilesWire.read(grant.item.id, offset))
        }
        val thread = HandlerThread("PC file reader").apply { start() }
        val callback = object : ProxyFileDescriptorCallback() {
            override fun onGetSize() = grant.item.size
            override fun onRead(offset: Long, size: Int, data: ByteArray): Int = try {
                blocks.copy(offset, size, data)
            } catch (_: Exception) {
                throw ErrnoException("read", OsConstants.EIO)
            }
            override fun onRelease() { thread.quitSafely() }
        }
        return try {
            manager.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, callback, Handler(thread.looper))
        } catch (_: Exception) {
            thread.quitSafely()
            throw FileNotFoundException("Cannot open this file")
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
}
