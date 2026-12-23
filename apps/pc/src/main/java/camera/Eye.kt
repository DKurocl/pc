package ua.olex.pc.camera

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES
import android.hardware.camera2.CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES
import android.hardware.camera2.CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import java.nio.ByteBuffer

/**
 * A camera that is on, from the lens through the phone's own H.264 encoder to [frame], which gets the bytes, whether the picture stands by
 * itself, and how it is held. While [frame] is busy the encoder waits and the camera leaves pictures out: nothing piles up. [through] gets
 * the lens inside the camera that really sees, whenever it changes: near by or in the dark a phone may take another than the zoom says.
 */
class Eye(context: Context, @Volatile private var lens: Lens, private var wish: Wish, private val frame: (ByteBuffer, Boolean, Int) -> Unit,
    private val through: (String) -> Unit, private val ended: (String) -> Unit) : AutoCloseable {
    private val manager = context.getSystemService(CameraManager::class.java)
    private val thread = HandlerThread("eye").apply { start() }
    private val handler = Handler(thread.looper)
    private val output = HandlerThread("pictures").apply { start() }
    private val encoder: MediaCodec
    private val surface: Surface
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    @Volatile private var over = false
    @Volatile private var held = 0
    private var sees: String? = null
    private val told = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            val now = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID) ?: return
            if (now != sees && !over) { sees = now; through(now) }
        }
    }
    private val level = object : OrientationEventListener(context) {
        // Lying flat it says nothing, and the picture stays as it was.
        override fun onOrientationChanged(degrees: Int) { if (degrees != ORIENTATION_UNKNOWN) held = degrees }
    }

    init {
        val size = wish.size
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, size.width, size.height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, if (size.width > 1280) 10_000_000 else 6_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, RATE)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            setInteger(MediaFormat.KEY_PREPEND_HEADER_TO_SYNC_FRAMES, 1)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            setInteger(MediaFormat.KEY_LATENCY, 1)
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
            setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        }
        encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        encoder.setCallback(object : MediaCodec.Callback() {
            override fun onInputBufferAvailable(codec: MediaCodec, index: Int) {}
            override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {}
            override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) = end("The phone could not press the video together.")
            override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                if (over) return
                val bytes = codec.getOutputBuffer(index)
                // The headers come once more in front of every whole picture.
                if (bytes != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    bytes.position(info.offset).limit(info.offset + info.size)
                    frame(bytes, info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0, upright(lens, held))
                }
                // Closed meanwhile by the other thread, it is no longer there to take it back.
                try { codec.releaseOutputBuffer(index, false) } catch (_: IllegalStateException) {}
            }
        }, Handler(output.looper))
        surface = try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.createInputSurface().also { encoder.start() }
        } catch (e: RuntimeException) {
            // This phone's encoder does not take it: nothing may stay behind.
            encoder.release()
            output.quitSafely()
            thread.quitSafely()
            throw IllegalStateException("encoder", e)
        }
        if (level.canDetectOrientation()) level.enable()
        handler.post(::open)
    }

    @SuppressLint("MissingPermission") // The service runs only with the permission.
    private fun open() {
        if (over) return
        try {
            manager.openCamera(lens.camera, handler::post, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    device = camera
                    if (over) return camera.close()
                    start(camera)
                }
                override fun onDisconnected(camera: CameraDevice) { camera.close(); end("Another app on the phone took the camera.") }
                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    end(if (error == ERROR_CAMERA_IN_USE || error == ERROR_MAX_CAMERAS_IN_USE) "Another app on the phone has the camera."
                        else if (error == ERROR_CAMERA_DISABLED) "The phone keeps its camera from the app. Open PC there once." else "The phone's camera failed.")
                }
            })
        } catch (e: CameraAccessException) {
            end(if (e.reason == CameraAccessException.CAMERA_DISABLED) "The phone keeps its camera from the app. Open PC there once." else "The phone's camera did not start.")
        } catch (_: SecurityException) {
            end("PC on the phone may not use the camera. Open it there once.")
        }
    }

    private fun start(camera: CameraDevice) = guarded {
        camera.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, listOf(OutputConfiguration(surface)), handler::post,
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) { session = s; look() }
                override fun onConfigureFailed(s: CameraCaptureSession) = end("The phone's camera did not start.")
            }))
    }

    private fun look() = guarded {
        val (camera, session) = (device ?: return@guarded) to (session ?: return@guarded)
        val c = manager.getCameraCharacteristics(lens.camera)
        val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
            addTarget(surface)
            val auto = CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
            if (c.get(CONTROL_AF_AVAILABLE_MODES)?.contains(auto) == true) set(CaptureRequest.CONTROL_AF_MODE, auto)
            // The same rate in the dark: a picture that stutters is worse than one with more noise.
            c.get(CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.filter { it.upper == RATE }?.maxByOrNull { it.lower }
                ?.let { set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
            set(CaptureRequest.CONTROL_ZOOM_RATIO, lens.zoom.clamp(wish.zoom))
            set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, lens.brighter.clamp(wish.bright))
            set(CaptureRequest.FLASH_MODE, if (wish.light && lens.light) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
            // Focus and light follow what is at that place, and go on doing so.
            val sensor = c.get(SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            wish.point?.takeIf { sensor != null && lens.aims }?.let { point ->
                val (left, top, side) = square(back(point, upright(lens, held)), Size(sensor!!.width(), sensor.height()), wish.size)
                val there = arrayOf(MeteringRectangle(left, top, side, side, MeteringRectangle.METERING_WEIGHT_MAX))
                set(CaptureRequest.CONTROL_AF_REGIONS, there)
                if ((c.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0) > 0) set(CaptureRequest.CONTROL_AE_REGIONS, there)
            }
        }.build()
        session.setRepeatingRequest(request, told, handler)
    }

    /** Zoom, brightness, light and focus, or another lens of the same camera, while it goes on. */
    fun set(lens: Lens, wish: Wish) { handler.post { this.lens = lens; this.wish = wish; look() } }

    /** The camera may be taken away between any two calls. */
    private fun guarded(work: () -> Unit) {
        if (over) return
        try { work() } catch (e: Exception) {
            if (e !is CameraAccessException && e !is IllegalStateException && e !is IllegalArgumentException) throw e
            Log.w(CameraService.TAG, e)
            end("The phone's camera ended.")
        }
    }

    private fun end(why: String) { if (!over) { over = true; ended(why) } }

    /** Returns once the camera is off. */
    override fun close() {
        over = true
        level.disable()
        handler.post {
            device?.close()
            // After the camera, which writes into its surface.
            try { encoder.stop() } catch (_: IllegalStateException) {}
            encoder.release()
            surface.release()
            output.quitSafely()
            thread.quitSafely()
        }
        thread.join(3000)
    }

    private companion object { const val RATE = 30 }
}
