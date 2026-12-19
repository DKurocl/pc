package ua.olex.family

import android.graphics.Path
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** The bed stays still. Only the small mark over its pillow rises and disappears. */
internal object ClockBedtime {
    // Inferred knots from the four thresholded Z-area traces; milliseconds from immediate fill.
    private val ages = floatArrayOf(0f, 174f, 184f, 194f, 234f, 274f, 315f, 357f, 400f, 560f, 610f, 652f, 692f, 725f, 738f, 744f)
    private val areas = floatArrayOf(0f, 0f, 15f, 36f, 75f, 96f, 110f, 118f, 126f, 128f, 116f, 92f, 46f, 8f, 0f, 0f)
    private val z = floatArrayOf(-6f,-6f, 6f,-6f, 6f,-3f, -.7f,2.8f, 6f,2.8f, 6f,6f, -6f,6f, -6f,3f, .7f,-2.8f, -6f,-2.8f)
    fun build(path: Path, fill: Float, phase: Float) {
        path.rewind()
        val cw = Path.Direction.CW
        // Coordinates below are the 72 px icon at the reference density; map into 960 glyph units.
        fun x(v: Float) = v * (960f / 72f)
        fun y(v: Float) = x(v) - 960f
        fun rect(l: Float, t: Float, r: Float, b: Float) = path.addRect(x(l), y(t), x(r), y(b), cw)
        rect(3f,12f,9f,57f)
        rect(8f,43f,69f,49f)
        rect(63f,43f,69f,57f)
        path.addCircle(x(20f),y(30f),x(9f),cw)
        path.moveTo(x(33f),y(18f)); path.lineTo(x(56f),y(18f))
        path.quadTo(x(69f),y(18f),x(69f),y(32f))
        path.lineTo(x(69f),y(44f)); path.lineTo(x(33f),y(44f)); path.close()
        if (fill < .5f) {
            path.addCircle(x(20f),y(30f),x(3f),Path.Direction.CCW)
            path.addRoundRect(x(39f),y(24f),x(63f),y(43f),x(2f),x(2f),Path.Direction.CCW)
            return
        }
        // Phase starts on the Compose animation frame after selection. The reference origin is the ink frame.
        val ms = phase.coerceIn(0f, 1f) * FamilyMotion.bedtimeMarkDuration + FamilyMotion.bedtimePhaseLead
        val i = ages.indexOfFirst { it >= ms }
        if (i <= 0) return
        val f = (ms - ages[i-1]) / (ages[i] - ages[i-1])
        val area = areas[i-1] + (areas[i] - areas[i-1]) * f
        if (area <= 0f) return
        val scale = sqrt(area / 110f)
        val travel = ((ms - 175f) / 390f).coerceIn(0f, 1f)
        val cy = 12.3f - 4.5f * (1f - (1f-travel)*(1f-travel))
        val tilt = .36f * cos(travel * 5f)
        val c = cos(tilt) * scale
        val s = sin(tilt) * scale
        for (j in z.indices step 2) {
            val px = x(24.5f + c*z[j] - s*z[j+1])
            val py = y(cy + s*z[j] + c*z[j+1])
            if (j == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        path.close()
    }
}
