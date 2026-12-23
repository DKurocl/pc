package ua.olex.pc.camera

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import org.json.JSONObject
import ua.olex.family.RowPlace
import ua.olex.family.SwitchRow
import ua.olex.pc.Store

/** The pairing Omni offers in the paired PC's answer to GET /v1/desk, or null when it is closed or too old for that. */
internal fun offered(desk: JSONObject): String? =
    desk.optJSONObject("omni")?.optJSONObject("camera")?.optString("pair")?.takeIf { Pairing.decode(it) != null }

/** The one place where the owner meets it: everything else is on the PC. */
@Composable
internal fun CameraSetting(place: RowPlace) {
    val state = CameraService.state
    val context = LocalContext.current
    val store = remember(context) { Store(context) }
    // Android's own settings and the notification can change both while the app is away.
    val seen = LocalWindowInfo.current.isWindowFocused
    var on by remember(seen, state) { mutableStateOf(store.cameraOn()) }
    val known = remember(seen, state) { store.camera() != null }
    var allowed by remember(seen) { mutableStateOf(CameraService.allowed(context)) }
    fun change(to: Boolean) { on = to; store.cameraOn(to); CameraService.follow(context) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it; change(it) }
    CameraRow(place, known, allowed, on, state) { if (it && !allowed) ask.launch(Manifest.permission.CAMERA) else change(it) }
}

@Composable
internal fun CameraRow(place: RowPlace, known: Boolean, allowed: Boolean, on: Boolean, state: State, change: (Boolean) -> Unit) =
    SwitchRow(place, "Camera for the PC", when {
        !known -> "Open Omni on the PC once while this app is connected at home"
        !allowed -> "Allow PC the camera in Android settings"
        !on -> "Omni on the PC cannot use this phone's camera"
        state is State.Watched -> "Omni sees it now: ${state.lens}"
        state is State.Failed -> state.why
        else -> "Every lens of this phone is in Omni, on the home network only. The camera is off until Omni opens it."
    }, on && known && allowed, enabled = known, onChange = change)
