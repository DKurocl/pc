package ua.olex.pc

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Surface
import android.view.TextureView
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.concurrent.Executor
import ua.olex.family.EmptyState
import ua.olex.family.FamilyTheme
import ua.olex.family.Glyph
import ua.olex.family.PageScaffold

/** Opens the scanner and returns the text of the first QR code it reads, or null when the owner goes back. */
class ScanCode : ActivityResultContract<Unit, String?>() {
    override fun createIntent(context: Context, input: Unit) = Intent(context, ScanActivity::class.java)
    override fun parseResult(resultCode: Int, intent: Intent?): String? =
        intent?.getStringExtra(ScanActivity.CODE)?.takeIf { resultCode == Activity.RESULT_OK }
}

/** The camera's view, closing as soon as it reads a code. The camera permission is asked here, when it is needed. */
class ScanActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            FamilyTheme {
                var allowed by remember { mutableStateOf(checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
                var asked by remember { mutableStateOf(false) }
                val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it; asked = true }
                LaunchedEffect(Unit) { if (!allowed) ask.launch(Manifest.permission.CAMERA) }
                ScanPage(camera = allowed, refused = asked && !allowed, back = ::finish) { code ->
                    setResult(RESULT_OK, Intent().putExtra(CODE, code))
                    finish()
                }
            }
        }
    }

    companion object { const val CODE = "code" }
}

/** The scanner's page; [camera] false draws the frame without the camera (the gallery, or no permission yet). */
@Composable
internal fun ScanPage(camera: Boolean, refused: Boolean, back: () -> Unit, found: (String) -> Unit) {
    PageScaffold("Scan the code", back) {
        if (refused) {
            EmptyState(Glyph.QR_CODE, "Camera not allowed",
                "PC uses the camera only to read the code PC Agent shows on your PC. Allow it in the app's settings.")
            return@PageScaffold
        }
        Box(Modifier.fillMaxWidth().aspectRatio(3f / 4f).clip(RoundedCornerShape(28.dp)).background(Color.Black), contentAlignment = Alignment.Center) {
            if (camera) CameraView(found, Modifier.fillMaxSize())
            Box(Modifier.fillMaxWidth(0.62f).aspectRatio(1f).border(3.dp, Color.White.copy(alpha = 0.9f), RoundedCornerShape(20.dp)))
        }
        Text("On the PC, open PC Agent in the tray, choose Pair a phone, and fit its code in the square.",
            style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp))
    }
}

@Composable
private fun CameraView(found: (String) -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    val scanner = remember { Scanner(context, found) }
    DisposableEffect(scanner) { onDispose { scanner.close() } }
    AndroidView({ TextureView(it).apply { surfaceTextureListener = scanner } }, modifier)
}

/** Camera2: a preview on the TextureView and a 4:3 YUV stream whose brightness plane goes to the QR reader, on one background thread. */
private class Scanner(private val context: Context, private val found: (String) -> Unit) : TextureView.SurfaceTextureListener {
    private val thread = HandlerThread("scan").apply { start() }
    private val handler = Handler(thread.looper)
    private val executor = Executor { handler.post(it) }
    private val main = Handler(context.mainLooper)
    private var device: CameraDevice? = null
    private var images: ImageReader? = null
    @Volatile private var done = false

    @SuppressLint("MissingPermission") // ScanActivity shows the camera only once the permission is granted.
    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        val manager = context.getSystemService(CameraManager::class.java)
        val id = manager.cameraIdList.firstOrNull {
            manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        } ?: return
        val sizes = manager.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(ImageFormat.YUV_420_888).orEmpty()
        val size = sizes.filter { it.width * 3 == it.height * 4 && it.width <= 1600 }.maxByOrNull { it.width } ?: Size(1280, 960)
        texture.setDefaultBufferSize(size.width, size.height)
        val preview = Surface(texture)
        val frames = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2).also { images = it }
        frames.setOnImageAvailableListener({ r -> r.acquireLatestImage()?.use { decode(it) } }, handler)
        manager.openCamera(id, executor, object : CameraDevice.StateCallback() {
            override fun onOpened(camera: CameraDevice) {
                if (done) { camera.close(); return }
                device = camera
                val outputs = listOf(OutputConfiguration(preview), OutputConfiguration(frames.surface))
                camera.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outputs, executor,
                    object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(session: CameraCaptureSession) {
                            val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                addTarget(preview)
                                addTarget(frames.surface)
                                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                            }.build()
                            runCatching { session.setRepeatingRequest(request, null, handler) }
                        }
                        override fun onConfigureFailed(session: CameraCaptureSession) {}
                    }))
            }
            override fun onDisconnected(camera: CameraDevice) = camera.close()
            override fun onError(camera: CameraDevice, error: Int) = camera.close()
        })
    }

    private fun decode(image: android.media.Image) {
        if (done) return
        val plane = image.planes[0]
        val bytes = ByteArray(plane.buffer.remaining()).also { plane.buffer.get(it) }
        val text = readQr(bytes, plane.rowStride, image.width, image.height)
        if (text != null && !done) {
            done = true
            main.post { found(text) }
        }
    }

    fun close() {
        done = true
        handler.post {
            device?.close(); device = null
            images?.close(); images = null
            thread.quitSafely()
        }
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {}
    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean { close(); return true }
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {}
}

/** The text of a QR code in a frame's luminance plane ([stride] bytes a row), or null when it holds none. */
internal fun readQr(luminance: ByteArray, stride: Int, width: Int, height: Int): String? = try {
    QRCodeReader().decode(BinaryBitmap(HybridBinarizer(PlanarYUVLuminanceSource(luminance, stride, height, 0, 0, width, height, false))),
        mapOf(DecodeHintType.TRY_HARDER to true)).text
} catch (_: ReaderException) {
    null
}
