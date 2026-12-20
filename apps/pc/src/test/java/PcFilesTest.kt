package ua.olex.pc

import java.io.File
import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PcFilesTest {
    private fun fixture(name: String) = File("../../protocol/fixtures/$name.json").readText()

    @Test fun cameraRequestContainsNoCaptureOrFileTarget() {
        assertEquals(JSONObject(fixture("files-camera")).toString(), FilesWire.camera())
        assertEquals(JSONObject(fixture("files-camera-list")).toString(),
            FilesWire.list(cameraRoll.id, cameraRoll.sort, cameraRoll.page))
        val photo = FileListing.parse(fixture("files-camera-roll")).items.single()
        assertTrue(photo.mime.startsWith("image/"))
        assertFalse(photo.folder)
        assertFalse(photo.recycle)
    }

    @Test fun onlyIssuedFileIdsGoOnTheWire() {
        val rows = FileListing.parse(fixture("files"))
        val file = rows.items.first()
        assertEquals("Report.pdf", file.name)
        assertTrue(file.recycle)
        assertEquals(5864314400L, rows.items[1].size)
        assertFalse(rows.items.last().recycle)
        assertEquals(JSONObject(fixture("files-list")).toString(), FilesWire.list("downloads", "newest", 0))
        assertEquals(JSONObject(fixture("files-read")).toString(), FilesWire.read(file.id, 262144))
        assertEquals(JSONObject(fixture("files-recycle")).toString(), FilesWire.recycle(file.id))
        assertFalse(agentAtLeast("1.16.0", FILES_AGENT))
        assertTrue(agentAtLeast("1.17.0", FILES_AGENT))
    }

    @Test fun seeksInFilesLargerThanFourGiBAndCachesOnlyTheCurrentBlock() {
        val size = 5L * 1024 * 1024 * 1024 + 3
        val read = mutableListOf<Long>()
        val blocks = FileBlocks(size) { start ->
            read += start
            ByteArray(minOf(FILE_BLOCK.toLong(), size - start).toInt()) { (it % 128).toByte() }
        }
        val buffer = ByteArray(8)
        assertEquals(8, blocks.copy(0, 8, buffer))
        assertEquals(8, blocks.copy(10, 8, buffer))
        assertEquals(1, read.size)
        assertEquals(1, blocks.copy(size - 4, 8, buffer))
        assertEquals(3, blocks.copy(size - 3, 8, buffer))
        assertEquals(0, blocks.copy(size, 8, buffer))
        assertEquals(size - 3, read.last())
        assertEquals(8, blocks.copy(0, 8, buffer))
        assertEquals(4, read.size)
        assertThrows(IOException::class.java) { FileBlocks(99) { ByteArray(3) }.copy(0, 8, buffer) }
    }
}
