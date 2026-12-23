package ua.olex.pc.camera

import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.util.Range
import android.util.Size
import android.util.SizeF
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowCameraCharacteristics
import org.robolectric.shadows.StreamConfigurationMapBuilder

internal fun lens(front: Boolean, turned: Int, id: String = "0") =
    Lens(id, "Back", id, null, front, turned, listOf(Size(1920, 1080), Size(1280, 720)), Range(1f, 8f), Range(-12, 12), 1 / 6f, true, true)

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LensTest {
    @Test fun picturesStandUpright() {
        val back = lens(false, 90)
        assertEquals(listOf(1, 1, 2, 3, 0, 1), listOf(0, 44, 90, 180, 270, 359).map { upright(back, it) })
        assertEquals(listOf(3, 2, 1, 0), listOf(0, 90, 180, 270).map { upright(lens(true, 270), it) })
    }

    private fun told(reach: List<Float>, own: Float, zoom: Range<Float>) = shares(reach, own, zoom).map { (at, name, z) -> "$at $name %.1f..%.1f".format(java.util.Locale.ROOT, z.lower, z.upper) }

    @Test fun lensesShareTheZoom() {
        // Reach of 13, 24 and 110 mm lenses, as in the Pro phones: the long one takes over at 5, not at 4.6.
        assertEquals(listOf("1 Main 1.0..4.9", "0 Ultrawide 0.5..0.9", "2 Telephoto 5.0..30.0"), told(listOf(0.36f, 0.667f, 3.05f), 0.667f, Range(0.5f, 30f)))
        assertEquals(listOf("0 Main 1.0..2.9", "1 Telephoto 3.0..9.9", "2 Telephoto 2 10.0..100.0"), told(listOf(0.7f, 2.1f, 6.8f), 0.7f, Range(1f, 100f)))
        // Android does not let this one zoom out, or two lenses see the same: there is nothing to choose.
        assertEquals(emptyList<String>(), told(listOf(0.36f, 0.667f), 0.667f, Range(1f, 8f)))
        assertEquals(emptyList<String>(), told(listOf(0.66f, 0.667f), 0.667f, Range(0.5f, 8f)))
        assertEquals(emptyList<String>(), told(listOf(0f, 0f), 0f, Range(0.5f, 8f)))
    }

    private fun camera(id: String, focal: Float, front: Boolean = false, zoom: Range<Float> = Range(1f, 1f), inside: List<String> = emptyList(), listed: Boolean = true, sensor: Float = 36f): CameraCharacteristics {
        val c = ShadowCameraCharacteristics.newCameraCharacteristics()
        shadowOf(c).run {
            set(CameraCharacteristics.LENS_FACING, if (front) CameraMetadata.LENS_FACING_FRONT else CameraMetadata.LENS_FACING_BACK)
            set(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS, floatArrayOf(focal))
            set(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE, SizeF(sensor, sensor * 0.75f))
            set(CameraCharacteristics.SENSOR_ORIENTATION, if (front) 270 else 90)
            set(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE, zoom)
            set(CameraCharacteristics.CONTROL_MAX_REGIONS_AF, 1)
            set(CameraCharacteristics.FLASH_INFO_AVAILABLE, !front)
            set(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP, StreamConfigurationMapBuilder.newBuilder()
                .addOutputSize(ImageFormat.PRIVATE, Size(1920, 1080)).addOutputSize(ImageFormat.PRIVATE, Size(1280, 720)).build())
            set(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES, intArrayOf(if (inside.isEmpty()) CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE
                else CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA))
            if (inside.isNotEmpty()) {
                val key = CameraCharacteristics::class.java.getField("LOGICAL_MULTI_CAMERA_PHYSICAL_IDS")
                @Suppress("UNCHECKED_CAST")
                set(key.get(null) as CameraCharacteristics.Key<ByteArray>, inside.joinToString("") { "$it\u0000" }.toByteArray())
            }
        }
        val manager = RuntimeEnvironment.getApplication().getSystemService(Context.CAMERA_SERVICE) as CameraManager
        if (listed) shadowOf(manager).addCamera(id, c)
        return c
    }

    @Test fun aPhoneWithThreeLensesBehindOffersFour() {
        camera("0", 24f, zoom = Range(0.5f, 30f), inside = listOf("2", "3", "4"))
        camera("1", 20f, front = true, zoom = Range(1f, 8f))
        camera("2", 24f); camera("3", 13f); camera("4", 110f)
        val all = lenses(RuntimeEnvironment.getApplication().getSystemService(CameraManager::class.java))
        assertEquals(listOf("0/2 Main", "0/3 Ultrawide", "0/4 Telephoto", "1 Front"), all.map { "${it.id} ${it.name}" })
        assertEquals(listOf("0", "0", "0", "1"), all.map { it.camera })
        assertEquals("[5,30]", all[2].json().getJSONArray("zoom").toString())
        assertEquals("[[1920,1080],[1280,720]]", all[0].json().getJSONArray("sizes").toString())
        assertTrue(all.all { it.aims })
    }

    /** The owner's Pixel 10 Pro XL: 5 is the middle of 2, and 6 that of 4. */
    @Test fun theMiddleOfASensorIsNoLens() {
        camera("0", 24f, zoom = Range(0.51f, 30f), inside = listOf("2", "3", "4", "5", "6"))
        camera("2", 24f); camera("3", 13f); camera("4", 106f); camera("5", 24f, sensor = 18f); camera("6", 106f, sensor = 18f)
        val all = lenses(RuntimeEnvironment.getApplication().getSystemService(CameraManager::class.java))
        assertEquals(listOf("0/2 Main 4.9", "0/3 Ultrawide 0.9", "0/4 Telephoto 30.0"), all.map { "${it.id} ${it.name} ${it.zoom.upper}" })
    }

    @Test fun ordersChangeOnlyWhatTheySay() {
        val wish = Wish().with(JSONObject("""{"lens":"0/4","size":[1280,720],"zoom":5.5,"bright":-2,"light":true,"point":[0.25,2]}"""))
        assertEquals(Wish("0/4", Size(1280, 720), 5.5f, -2, true, 0.25f to 1f), wish)
        assertEquals(wish.copy(bright = 1), wish.with(JSONObject("""{"bright":1}""")))
        assertNull(wish.with(JSONObject("""{"point":null}""")).point)
    }

    @Test fun focusGoesWhereTheOwnerPointed() {
        // A place near the top left of the picture as Omni shows it, seen from the sensor that lies on its side.
        val point = 0.1f to 0.2f
        for (turns in 0..3) {
            var (x, y) = back(point, turns)
            repeat(turns) { val old = x; x = 1f - y; y = old }
            assertEquals("$turns", 0.1f, x, 1e-5f)
            assertEquals("$turns", 0.2f, y, 1e-5f)
        }
        // The picture is the middle of a sensor of 4 to 3.
        assertEquals(Triple(1775, 1275, 450), square(0.5f to 0.5f, Size(4000, 3000), Size(1920, 1080)))
        assertEquals(Triple(0, 150, 450), square(0f to 0f, Size(4000, 3000), Size(1920, 1080)))
        assertEquals(Triple(3550, 2400, 450), square(1f to 1f, Size(4000, 3000), Size(1920, 1080)))
    }

    @Test fun omniOffersThePairingThroughThePc() {
        val state = File("../../protocol/fixtures/omni-bridge/state.json").readText()
        val pair = offered(JSONObject("""{"adapters":[],"omni":$state}"""))!!
        assertEquals("DESKTOP: one", Pairing.decode(pair)!!.pc)
        assertNull(offered(JSONObject("""{"adapters":[],"omni":null}""")))
        assertNull(offered(JSONObject("""{"omni":{"batteries":[]}}""")))
        assertNull(offered(JSONObject("""{"omni":{"camera":{"pair":"omnicam:1:AAEC:PC"}}}""")))
    }
}
