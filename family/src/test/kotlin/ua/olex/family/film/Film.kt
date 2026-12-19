package ua.olex.family.film

import android.graphics.Bitmap
import androidx.compose.ui.test.hasTestTag
import ua.olex.family.MotionProbe
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal data class FilmSpec(
    val name: String,
    val kind: String,
    val settleMs: Int,
    val page: Int,
    val region: String? = null,
    val stable: List<String> = emptyList(),
    val overshoot: Boolean = false,
    val holds: List<Pair<Int, Int>> = emptyList(),
    val static: Boolean = false,
    val collection: String = "film",
)

internal class FilmProbe(val directory: String = "") : MotionProbe {
    private val readers = mutableMapOf<String, () -> Map<String, Number>>()
    override fun register(key: String, sample: () -> Map<String, Number>) { readers[key] = sample }
    override fun remove(key: String) { readers.remove(key) }
    fun read(): JSONObject = JSONObject().also { out ->
        readers.forEach { (key, values) -> out.put(key, JSONObject(values())) }
    }
}

/** Measure effective visible glyph opacity from the strongest covered text pixel within its clipped bounds. */
private fun ComposeTestRule.fabValues(root: Bitmap, values: JSONObject) {
    val fab = onNodeWithTag("film-fab", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    val result = JSONObject().put("widthDp", (fab.width / density.density).toDouble())
    val label = onAllNodes(hasTestTag("film-fab-label"), useUnmergedTree = true).fetchSemanticsNodes().singleOrNull()
    val colors = values.optJSONObject("fabLabelColors")
    var opacity = 0.0
    if (label != null && colors != null) {
        val rect = label.boundsInRoot
        val ink = colors.getInt("ink")
        val paper = colors.getInt("paper")
        val shifts = listOf(16, 8, 0)
        fun delta(a: Int, b: Int, shift: Int) = ((a ushr shift) and 255) - ((b ushr shift) and 255)
        val norm = shifts.sumOf { delta(ink, paper, it) * delta(ink, paper, it) }
        if (norm > 0) {
            for (y in rect.top.roundToInt().coerceAtLeast(0) until rect.bottom.roundToInt().coerceAtMost(root.height)) {
                for (x in rect.left.roundToInt().coerceAtLeast(0) until rect.right.roundToInt().coerceAtMost(root.width)) {
                    val pixel = root.getPixel(x, y)
                    val projection = shifts.sumOf { delta(pixel, paper, it) * delta(ink, paper, it) }
                    opacity = maxOf(opacity, projection.toDouble() / norm)
                }
            }
        }
    }
    values.put("fab", result.put("labelOpacity", opacity.coerceIn(0.0, 1.0)))
}

/** Capture a settled reference, a sampled action and an independent final reference. */
internal fun ComposeTestRule.film(spec: FilmSpec, probe: FilmProbe, atTime: (Long) -> Unit = {}, trigger: () -> Unit) {
    require(spec.kind in listOf("cut", "move") && spec.settleMs > 0)
    require(!mainClock.autoAdvance)
    val folder = File("build/reports/" + probe.directory + spec.collection, spec.name).apply { mkdirs() }
    val target = spec.region?.let { onNodeWithTag(it, useUnmergedTree = true) } ?: onRoot()
    fun capture(name: String): JSONObject {
        val time = mainClock.currentTime
        val root = onRoot().captureToImage().asAndroidBitmap()
        val bitmap = if (spec.region == null) root else {
            val rect = target.fetchSemanticsNode().boundsInRoot
            val x = rect.left.toInt().coerceIn(0, root.width - 1)
            val y = rect.top.toInt().coerceIn(0, root.height - 1)
            Bitmap.createBitmap(root, x, y, (rect.right.toInt() - x).coerceIn(1, root.width - x),
                (rect.bottom.toInt() - y).coerceIn(1, root.height - y))
        }
        check(mainClock.currentTime == time) { "Capture advanced the calibrated clock" }
        folder.resolve(name).outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        val values = runOnIdle { probe.read() }
        if ((spec.name == "page-forward" || spec.name == "page-back") && (name == "before.png" || name == "after.png")) {
            val text = androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.Text)
            val boxes = JSONArray()
            for (node in onAllNodes(text, useUnmergedTree = true).fetchSemanticsNodes()) {
                val b = node.boundsInRoot
                if (b.width > 0f && b.height > 0f) boxes.put(JSONArray(listOf(b.left.roundToInt(), b.top.roundToInt(), b.right.roundToInt(), b.bottom.roundToInt())))
            }
            check(boxes.length() > 0)
            values.put("textBounds", boxes)
        }
        if (spec.name == "switch-toggle" || spec.name == "switch-off") {
            val box = onNodeWithTag("film-switch-thumb", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            values.put("thumb", JSONObject().put("centerXdp", (box.center.x / density.density).toDouble()))
        }
        if (spec.name.startsWith("fab-")) fabValues(root, values)
        return values
    }
    val before = capture("before.png")
    mainClock.advanceTimeByFrame()
    val origin = mainClock.currentTime
    val frames = JSONArray()
    fun record() {
        val index = frames.length()
        val bounds = JSONObject()
        for (tag in spec.stable) {
            val box = onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            bounds.put(tag, JSONArray(listOf(box.left, box.top, box.right, box.bottom)))
        }
        val values = capture(index.toString().padStart(4, '0') + ".png")
        frames.put(JSONObject().put("index", index).put("t_ms", mainClock.currentTime - origin)
            .put("bounds", bounds).put("values", values))
    }
    record()
    trigger()
    check(mainClock.currentTime == origin) { "Trigger consumed virtual frames" }
    do {
        mainClock.advanceTimeByFrame()
        record()
        atTime(mainClock.currentTime - origin)
    } while (mainClock.currentTime - origin < spec.settleMs + 32)
    mainClock.advanceTimeBy(160)
    val after = capture("after.png")
    val rgb = listOf(16, 8, 0).map { spec.page ushr it and 255 }
    val metadata = JSONObject().put("name", spec.name).put("kind", spec.kind)
        .put("settle_ms", spec.settleMs).put("overshoot", spec.overshoot)
        .put("holds", JSONArray(spec.holds.map { (a, b) -> JSONArray(listOf(a, b)) })).put("static", spec.static)
        .put("region", spec.region ?: "page").put("density", density.density.toDouble()).put("page", JSONArray(rgb)).put("stable", JSONArray(spec.stable))
    folder.resolve("frames.json").writeText(JSONObject().put("before", before).put("frames", frames).put("after", after).toString(2))
    folder.resolve("spec.json").writeText(metadata.toString(2))
}
