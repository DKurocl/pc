package ua.olex.family

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Every morph icon ends exactly where it began; only the icons with a move of their own move, never on letting go; a film is kept for review. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MorphFilmTest {
    private fun bounds(icon: MorphIcon, fn: PartFn, fill: Float, t: Float): FloatArray {
        val m = FloatArray(icon.contours.size * 6); icon.evaluate(fn, t, m)
        val p = Path(); icon.build(fill, m, p)
        val r = android.graphics.RectF(); p.asAndroidPath().computeBounds(r, true)
        return floatArrayOf(r.left, r.top, r.right, r.bottom)
    }

    @Test fun everyGestureEndsAtRestAndMoves() {
        MorphIcons.names.forEach { name ->
            val icon = MorphIcons.of(name)
            listOf("on" to icon.on, "off" to icon.off).forEach { (label, fn) ->
                val rest = bounds(icon, fn, 1f, 1f); val start = bounds(icon, fn, 1f, 0f)
                for (i in 0..3) assertEquals("$name $label edge $i", start[i], rest[i], 0.5f)
                fun geometry(time: Float): FloatArray {
                    val matrices = FloatArray(icon.contours.size * 6)
                    icon.evaluate(fn, time, matrices)
                    val path = Path()
                    icon.build(1f, matrices, path, if (label == "on") time else 1f)
                    return path.asAndroidPath().approximate(.5f)
                }
                val stable = geometry(1f)
                val moved = (1..19).any { k ->
                    val sample = geometry(k / 20f)
                    sample.size != stable.size || sample.indices.any { kotlin.math.abs(sample[it] - stable[it]) > .5f }
                }
                if (label == "on" && name in MorphIcons.moving) assertTrue("$name $label never moves", moved)
                if (label == "off" || name !in MorphIcons.moving) assertTrue("$name $label moves but should be still", !moved)
            }
        }
    }

    @Test fun rotatingGlobeKeepsItsCircularSilhouette() {
        val icon = MorphIcons.of("language")
        val matrices = FloatArray(icon.contours.size * 6)
        for (frame in 0..24) {
            val phase = frame / 24f
            icon.evaluate(icon.on, phase, matrices)
            val shape = Path()
            icon.build(1f, matrices, shape, phase)
            val rect = android.graphics.RectF()
            shape.asAndroidPath().computeBounds(rect, true)
            assertEquals(800f, rect.width(), 1f)
            assertEquals(800f, rect.height(), 1f)
        }
    }

    @Test fun film() {
        val cell = 64; val steps = 12
        val names = MorphIcons.names
        val bmp = Bitmap.createBitmap(cell * steps * 2 + 40, cell * names.size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp); c.drawColor(0xFFF4F1F8.toInt())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2A3A6E.toInt() }
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF666666.toInt(); textSize = 12f }
        names.forEachIndexed { row, name ->
            val icon = MorphIcons.of(name)
            for (phase in 0..1) for (i in 0 until steps) {
                val t = i / (steps - 1f)
                val fn = if (phase == 0) icon.on else icon.off
                val fill = if (phase == 0) springIn(seg(t, 0f, 0.9f)).coerceIn(0f, 1f) else 1f - seg(t, 0f, 0.9f)
                val m = FloatArray(icon.contours.size * 6); icon.evaluate(fn, t, m)
                val p = Path(); icon.build(fill, m, p, if (phase == 0) t else 1f)
                c.save(); c.translate((phase * steps + i) * cell + (if (phase == 1) 40f else 0f) + 8f, row * cell + 8f); c.scale(48f / 960f, 48f / 960f); c.translate(0f, 960f)
                c.drawPath(p.asAndroidPath(), paint); c.restore()
            }
            c.drawText(name, 2f, row * cell + 14f, label)
        }
        File("build/reports/morph").apply { mkdirs() }.resolve("film.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
