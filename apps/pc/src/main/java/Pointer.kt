package ua.olex.pc

import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import ua.olex.family.*

/**
 * Pointing with the phone (docs/IDEAS.md 10): the gyroscope's turn rates, in radians a second, move the pointer.
 * Turning left or right moves it sideways, tilting the top away or towards you moves it up or down. Small rates
 * are hand tremor and are dropped; parts of a pixel carry over to the next reading.
 */
class Gyro(var speed: Float) {
    private var restX = 0f
    private var restY = 0f

    /** A move for rates [yaw] (about the screen's normal) and [pitch] (about its width) over [seconds], or null. */
    fun step(yaw: Float, pitch: Float, seconds: Float): Input.Move? {
        fun calm(r: Float) = if (abs(r) < DEAD) 0f else r
        restX += -calm(yaw) * PIXELS * speed * seconds
        restY += -calm(pitch) * PIXELS * speed * seconds
        val dx = restX.toInt(); val dy = restY.toInt()
        restX -= dx; restY -= dy
        return if (dx == 0 && dy == 0) null else Input.Move(dx, dy)
    }

    companion object {
        /** Below this (about 1.7 degrees a second) the phone is held still. */
        const val DEAD = 0.03f
        /** Pixels for a turn of one radian at speed 1: a quarter turn crosses a 1080p screen. */
        const val PIXELS = 1200f
    }
}

/** The phone's volume keys while a page wants them (docs/IDEAS.md 17); MainActivity asks this before Android does. */
object VolumeKeys {
    @Volatile var handler: ((up: Boolean) -> Unit)? = null
}

/** Hands the volume keys to [onKey] while this page is on screen. */
@Composable
internal fun TakeVolumeKeys(on: Boolean, onKey: (up: Boolean) -> Unit) {
    val current by rememberUpdatedState(onKey)
    DisposableEffect(on) {
        if (on) VolumeKeys.handler = { up -> current(up) }
        onDispose { if (on) VolumeKeys.handler = null }
    }
}

/** Moves the pointer with the gyroscope while [on]. */
@Composable
internal fun GyroPointer(on: Boolean, speed: Float, send: (Input) -> Unit) {
    val context = LocalContext.current
    val gyro = remember { Gyro(speed) }
    gyro.speed = speed
    val sendNow by rememberUpdatedState(send)
    DisposableEffect(on) {
        val sensors = context.getSystemService(SensorManager::class.java)
        val sensor = sensors?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        var last = 0L
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                val dt = if (last == 0L) 0f else (e.timestamp - last) / 1e9f
                last = e.timestamp
                if (dt in 0f..0.2f) gyro.step(e.values[2], e.values[0], dt)?.let(sendNow)
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        if (on && sensor != null) sensors.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)
        onDispose { sensors?.unregisterListener(listener) }
    }
}

/** Whether this phone has a gyroscope. */
@Composable
internal fun hasGyro(): Boolean {
    val context = LocalContext.current
    return remember { context.getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null }
}

/** A button that listens through Android's speech recogniser and types what was said on the PC (docs/IDEAS.md 13). */
@Composable
internal fun SpeakButton(enabled: Boolean, type: (String) -> Unit) {
    val listen = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let(type)
    }
    FamilyButton("Speak to type", {
        listen.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak; it is typed on the PC"))
    }, Modifier.fillMaxWidth(), kind = ButtonKind.TONAL, glyph = Glyph.MIC, enabled = enabled)
}

/** "12:05" for a show that has run [seconds]. */
fun showClock(seconds: Long): String = if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
    else "%d:%02d".format(seconds / 60, seconds % 60)

/** A slide clicker (docs/IDEAS.md 15): big Next and Previous, the volume keys turn slides, and the screen stays on. */
@Composable
internal fun PresenterPage(ui: Ui, actions: Actions, back: () -> Unit) {
    DisposableEffect(Unit) { actions.openInput(); onDispose { actions.closeInput() } }
    val view = LocalView.current
    DisposableEffect(Unit) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
    val ready = ui.input == InputStatus.Ready
    val key = { mods: Int, vk: Int -> if (ready) actions.input(Input.Key(mods, vk)) }
    val haptics = rememberHaptics()
    TakeVolumeKeys(true) { up -> haptics.tick(); key(0, if (up) PcKey.PAGE_UP.vk else PcKey.PAGE_DOWN.vk) }
    var started by rememberSaveable { mutableLongStateOf(0L) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    if (started != 0L) LaunchedEffect(started) {
        while (true) { now = System.currentTimeMillis(); kotlinx.coroutines.delay(1000) }
    }
    PageScaffold("Presenter", back) {
        if (!ready || ui.inputRefused) InputStatusCard(ui, actions)
        HeroCard(container = Surfaces.card) {
            Text(if (started == 0L) "Not started" else showClock((now - started).coerceAtLeast(0) / 1000), style = MaterialTheme.typography.displaySmall)
            Text("The volume keys turn slides too. The screen stays on while this page is open.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        FamilyButton("Next", { key(0, PcKey.PAGE_DOWN.vk) }, Modifier.fillMaxWidth().height(160.dp), kind = ButtonKind.PRIMARY,
            glyph = Glyph.ARROW_FORWARD, enabled = ready)
        FamilyButton("Previous", { key(0, PcKey.PAGE_UP.vk) }, Modifier.fillMaxWidth().height(88.dp), kind = ButtonKind.TONAL,
            glyph = Glyph.ARROW_BACK, enabled = ready)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FamilyButton(if (started == 0L) "Start the show" else "Restart the clock", {
                if (started == 0L) key(0, 0x74)
                started = System.currentTimeMillis(); now = started
            }, Modifier.weight(1f), kind = ButtonKind.TONAL, enabled = ready)
            FamilyButton("End", { key(0, PcKey.ESC.vk); started = 0L }, Modifier.weight(1f), kind = ButtonKind.TONAL, enabled = ready)
        }
        FamilyGroup(null, listOf(
            { place -> FamilyRow(place, "From this slide", "Shift+F5", leading = { EntryIcon(Glyph.PLAY_ARROW) }, enabled = ready) { key(Input.SHIFT, 0x74) } },
            { place -> FamilyRow(place, "Black screen", "Press again to come back", leading = { EntryIcon(Glyph.DARK_MODE) }, enabled = ready) { key(0, 0x42) } },
            { place -> FamilyRow(place, "White screen", "Press again to come back", leading = { EntryIcon(Glyph.LIGHT_MODE) }, enabled = ready) { key(0, 0x57) } },
        ))
    }
}
