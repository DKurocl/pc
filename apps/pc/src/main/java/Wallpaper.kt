package ua.olex.pc

import android.app.Activity
import android.content.ContentResolver
import android.content.Intent
import android.graphics.Bitmap
import androidx.core.graphics.scale
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import java.io.ByteArrayOutputStream
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ua.olex.family.*

const val WALLPAPER_AGENT = "1.16.0"
internal const val WALLPAPER_MAX = 2 * 1024 * 1024

internal data class WallpaperPhoto(val bytes: ByteArray, val preview: ImageBitmap, val width: Int, val height: Int)

internal fun wallpaperSize(width: Int, height: Int): Pair<Int, Int> {
    require(width > 0 && height > 0)
    val scale = minOf(1.0, 4096.0 / maxOf(width, height), sqrt(9_000_000.0 / width / height))
    return (width * scale).toInt().coerceAtLeast(1) to (height * scale).toInt().coerceAtLeast(1)
}

/** Only pixels are sent. The phone's URI, location and camera metadata stay off the wire. */
internal fun prepareWallpaper(source: ImageDecoder.Source): WallpaperPhoto {
    val original = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val (w, h) = wallpaperSize(info.size.width, info.size.height)
        decoder.setTargetSize(w, h)
    }
    var photo = original
    try {
        for (quality in listOf(92, 80, 65, 55)) {
            if (quality == 55 && maxOf(photo.width, photo.height) > 1024) {
                photo = original.scale((photo.width / 2).coerceAtLeast(1),
                    (photo.height / 2).coerceAtLeast(1), true)
            }
            val out = ByteArrayOutputStream()
            check(photo.compress(Bitmap.CompressFormat.JPEG, quality, out))
            if (out.size() > WALLPAPER_MAX) continue
            val bytes = out.toByteArray()
            val preview = ImageDecoder.decodeBitmap(ImageDecoder.createSource(bytes)) { decoder, info, _ ->
                val scale = minOf(1.0, 960.0 / maxOf(info.size.width, info.size.height))
                decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1),
                    (info.size.height * scale).toInt().coerceAtLeast(1))
            }
            return WallpaperPhoto(bytes, preview.asImageBitmap(), photo.width, photo.height)
        }
        error("Photo too large")
    } finally {
        if (photo !== original) photo.recycle()
        original.recycle()
    }
}

internal fun wallpaperIssue(state: PcState?) = when {
    state == null -> "Connect to the PC"
    !agentAtLeast(state.version, WALLPAPER_AGENT) -> "Update PC Agent to $WALLPAPER_AGENT or later"
    !state.signedIn -> "Sign in on the PC"
    else -> null
}

@Composable
internal fun WallpaperPage(ui: Ui, back: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val link = ui.link as? Link.Online
    val issue = wallpaperIssue(link?.state)
    val fingerprint = ui.paired?.fingerprint
    var uri by rememberSaveable(fingerprint) { mutableStateOf<Uri?>(null) }
    var photo by remember(fingerprint) { mutableStateOf<WallpaperPhoto?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val chosen = result.data?.data
            if (chosen?.scheme == ContentResolver.SCHEME_CONTENT) {
                uri = chosen
            } else message = "Choose a local photo"
        }
    }
    LaunchedEffect(uri) {
        val selected = uri ?: return@LaunchedEffect
        photo = null
        message = null
        busy = true
        try {
            photo = withContext(Dispatchers.IO) {
                prepareWallpaper(ImageDecoder.createSource(context.contentResolver, selected))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            message = "Could not open this photo. Choose another one."
            uri = null
        } finally {
            busy = false
        }
    }
    WallpaperContent(photo, busy, issue ?: message, issue == null, back, choose = {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("image/*").putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        runCatching { picker.launch(intent) }.onFailure { message = "No photo picker available" }
    }, apply = {
        val selected = photo
        if (selected != null && link != null && issue == null && !busy) {
            busy = true
            message = null
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val store = Store(context)
                        val pc = checkNotNull(store.paired())
                        check(pc.fingerprint == fingerprint)
                        Agent(link.address, pc.port, pc.fingerprint, checkNotNull(store.token())).wallpaper(selected.bytes)
                    }
                    message = "Wallpaper changed on the PC"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: AgentError) {
                    message = e.message
                } catch (_: Exception) {
                    message = "Could not confirm the change. Check the PC and try again."
                } finally {
                    busy = false
                }
            }
        }
    })
}

@Composable
internal fun WallpaperContent(photo: WallpaperPhoto?, busy: Boolean, message: String?, available: Boolean,
    back: () -> Unit, choose: () -> Unit, apply: () -> Unit) {
    PageScaffold("Wallpaper", back) {
        if (!available && photo == null) {
            EmptyState(Glyph.IMAGE, "Wallpaper unavailable", message.orEmpty())
            return@PageScaffold
        }
        HeroCard(container = Surfaces.card) {
            if (photo != null) {
                Image(photo.preview, "Selected photo", Modifier.fillMaxWidth().aspectRatio(16f / 9f), contentScale = ContentScale.Fit)
                Text("${photo.width} x ${photo.height}", style = MaterialTheme.typography.titleMedium)
            } else {
                Text("Desktop background", style = MaterialTheme.typography.titleMedium)
            }
            Text(message ?: "Applies to all PC displays. Windows keeps your current picture fit.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        FamilyButton(if (photo == null) "Choose a photo" else "Choose another photo", choose, Modifier.fillMaxWidth(),
            glyph = Glyph.IMAGE, enabled = !busy && available, busy = busy && photo == null)
        if (photo != null) FamilyButton("Set wallpaper", apply, Modifier.fillMaxWidth(), kind = ButtonKind.PRIMARY,
            enabled = !busy && available, busy = busy)
    }
}
