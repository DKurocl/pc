package ua.olex.pc.camera

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE
import android.hardware.camera2.CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP
import android.hardware.camera2.CameraCharacteristics.CONTROL_MAX_REGIONS_AF
import android.hardware.camera2.CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE
import android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE
import android.hardware.camera2.CameraCharacteristics.LENS_FACING
import android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT
import android.hardware.camera2.CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS
import android.hardware.camera2.CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP
import android.hardware.camera2.CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE
import android.hardware.camera2.CameraCharacteristics.SENSOR_ORIENTATION
import android.hardware.camera2.CameraManager
import android.media.MediaCodec
import android.util.Range
import android.util.Size
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ceil

/** What Omni can choose: a camera of the phone, or one lens of a camera that has several. */
class Lens(
    val id: String, val name: String,
    /** What Android opens, and the lens inside it when there are several. */
    val camera: String, val inside: String?,
    val front: Boolean, val turned: Int, val sizes: List<Size>, val zoom: Range<Float>,
    /** Steps of brightness to each side, and how many make up twice the light. */
    val brighter: Range<Int>, val step: Float, val light: Boolean,
    /** It can be told where to focus. */
    val aims: Boolean,
) {
    fun json(): JSONObject = JSONObject().put("id", id).put("name", name).put("front", front).put("light", light).put("aims", aims)
        .put("sizes", JSONArray(sizes.map { JSONArray(listOf(it.width, it.height)) }))
        .put("zoom", JSONArray(listOf(tenths(zoom.lower), tenths(zoom.upper))))
        .put("bright", JSONArray(listOf(brighter.lower, brighter.upper))).put("step", step.toDouble())

    private fun tenths(zoom: Float) = Math.round(zoom * 100) / 100.0
}

/** What Omni wants to see. [point] is where in the upright picture to focus, or null for wherever the phone thinks best. */
data class Wish(val lens: String = "", val size: Size = Size(1920, 1080), val zoom: Float = 1f, val bright: Int = 0, val light: Boolean = false,
    val point: Pair<Float, Float>? = null) {
    /** With the words of an order in place of what was wished before. */
    fun with(o: JSONObject) = Wish(
        o.optString("lens", lens),
        o.optJSONArray("size")?.let { Size(it.getInt(0), it.getInt(1)) } ?: size,
        o.optDouble("zoom", zoom.toDouble()).toFloat(), o.optInt("bright", bright), o.optBoolean("light", light),
        if (o.has("point")) o.optJSONArray("point")?.let { it.getDouble(0).toFloat().coerceIn(0f, 1f) to it.getDouble(1).toFloat().coerceIn(0f, 1f) } else point,
    )
}

/** The sizes a PC can use without trouble, the largest first. */
private val SIZES = listOf(Size(1920, 1080), Size(1280, 720))

/**
 * How a camera of several lenses is shared out: which lens (its place in [reach]), its name, and from which zoom to which it is the one
 * that sees. A lens's reach is its focal length over the width of its sensor, [own] is that of the camera at zoom 1. Android changes
 * lenses by the zoom alone, and phones do so at whole numbers, so a longer lens begins at the next one.
 */
internal fun shares(reach: List<Float>, own: Float, zoom: Range<Float>): List<Triple<Int, String, Range<Float>>> {
    if (own <= 0f) return emptyList()
    val seen = reach.withIndex().filter { it.value > 0f }.sortedBy { it.value }.map { it.index to it.value / own }
        // Two lenses that see the same are one to whoever chooses.
        .fold(emptyList<Pair<Int, Float>>()) { all, one -> if (all.isNotEmpty() && one.second < all.last().second * 1.15f) all else all + one }
    val main = seen.minByOrNull { abs(it.second - 1f) } ?: return emptyList()
    val wide = seen.lastOrNull { it.second < main.second }.takeIf { zoom.lower < 0.95f }
    val long = seen.filter { it.second > main.second }.map { it.first to ceil(it.second - 0.05f) }.filter { it.second > 1f && it.second < zoom.upper }.distinctBy { it.second }
    if (wide == null && long.isEmpty()) return emptyList()
    val all = mutableListOf(Triple(main.first, "Main", Range(1f, long.firstOrNull()?.let { it.second - 0.1f } ?: zoom.upper)))
    if (wide != null) all += Triple(wide.first, "Ultrawide", Range(zoom.lower, 0.9f))
    long.forEachIndexed { i, (at, from) ->
        all += Triple(at, if (i == 0) "Telephoto" else "Telephoto ${i + 1}", Range(from, long.getOrNull(i + 1)?.let { it.second - 0.1f } ?: zoom.upper))
    }
    return all
}

/** Every lens of the phone, the main one first. */
fun lenses(manager: CameraManager): List<Lens> {
    val ids = manager.cameraIdList.toList()
    // Some phones also list a lens by itself that is part of another camera.
    val parts = ids.flatMap { id -> manager.getCameraCharacteristics(id).physicalCameraIds - id }.toSet()
    val all = (ids - parts).flatMap { id -> split(manager, id) }
    // Several on one side are told apart by a number.
    return all.mapIndexed { i, lens ->
        val before = all.take(i).count { it.name == lens.name }
        if (before == 0) lens else with(lens) { Lens(id, "$name ${before + 1}", camera, inside, front, turned, sizes, zoom, brighter, step, light, aims) }
    }
}

private fun focal(c: CameraCharacteristics): Float = c.get(LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 0f

private fun reach(c: CameraCharacteristics): Float {
    val focal = focal(c)
    val width = c.get(SENSOR_INFO_PHYSICAL_SIZE)?.width ?: return 0f
    return if (width > 0f) focal / width else 0f
}

/**
 * The reach of each lens, given its focal length and reach, and 0 for what is no lens: phones also list the middle of a sensor as a camera of
 * its own, with the same glass in front of it (a Pixel 10 Pro has three lenses behind and five such cameras).
 */
internal fun real(all: List<Pair<Float, Float>>): List<Float> =
    all.map { (focal, reach) -> if (all.any { abs(it.first - focal) < focal * 0.03f && it.second < reach * 0.9f && it.second > 0f }) 0f else reach }

private fun split(manager: CameraManager, id: String): List<Lens> {
    val c = manager.getCameraCharacteristics(id)
    val found = c.get(SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(MediaCodec::class.java).orEmpty()
    val sizes = SIZES.filter { it in found }
    if (sizes.isEmpty()) return emptyList()
    val front = c.get(LENS_FACING) == LENS_FACING_FRONT
    val zoom = c.get(CONTROL_ZOOM_RATIO_RANGE) ?: Range(1f, 1f)
    fun lens(name: String, inside: String?, zoom: Range<Float>) = Lens(if (inside == null) id else "$id/$inside", name, id, inside, front, c.get(SENSOR_ORIENTATION) ?: 0, sizes, zoom,
        c.get(CONTROL_AE_COMPENSATION_RANGE) ?: Range(0, 0), c.get(CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0f, c.get(FLASH_INFO_AVAILABLE) == true, (c.get(CONTROL_MAX_REGIONS_AF) ?: 0) > 0)
    val inside = c.physicalCameraIds.sorted()
    val shares = if (inside.size < 2 || front) emptyList() else shares(real(inside.map(manager::getCameraCharacteristics).map { focal(it) to reach(it) }), reach(c), zoom)
    return if (shares.isEmpty()) listOf(lens(if (front) "Front" else "Back", null, zoom)) else shares.map { (at, name, zoom) -> lens(name, inside[at], zoom) }
}

/** How many quarter turns to the right bring a picture upright. [held] is how far the phone itself is turned to the right, in degrees. */
fun upright(lens: Lens, held: Int): Int {
    val quarter = (held + 45) / 90 * 90
    return (lens.turned + (if (lens.front) -quarter else quarter) + 360) % 360 / 90
}

/** The same place before the picture was turned that many quarters to the right. */
internal fun back(point: Pair<Float, Float>, turns: Int): Pair<Float, Float> {
    val (x, y) = point
    return when (turns) {
        1 -> y to 1f - x
        2 -> 1f - x to 1f - y
        3 -> 1f - y to x
        else -> point
    }
}

/** Left, top and side of the square around a [point] of the picture (before turning), on a sensor of which the picture shows the middle. */
internal fun square(point: Pair<Float, Float>, sensor: Size, picture: Size): Triple<Int, Int, Int> {
    val scale = minOf(sensor.width / picture.width.toFloat(), sensor.height / picture.height.toFloat())
    val (wide, high) = picture.width * scale to picture.height * scale
    val side = (minOf(wide, high) / 5f).toInt()
    val left = (sensor.width - wide) / 2f + point.first * wide - side / 2f
    val top = (sensor.height - high) / 2f + point.second * high - side / 2f
    return Triple(left.toInt().coerceIn(0, sensor.width - side), top.toInt().coerceIn(0, sensor.height - side), side)
}
