package ua.olex.pc

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LocalInputToolsTest {
    @Test fun requestsDoNotAcceptDurationsOrPointerPaths() {
        for ((name, tool) in listOf("clean-input" to LocalInputTool.CLEAN, "pointer-demo" to LocalInputTool.DEMO)) {
            val expected = JSONObject(File("../../protocol/fixtures/$name.json").readText())
            val request = JSONObject(tool.request())
            assertEquals(expected.toString(), request.toString())
            assertEquals(2, request.length())
        }
    }
}
