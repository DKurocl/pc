package ua.olex.family

import android.graphics.Paint
import android.graphics.Path
import kotlin.math.PI
import kotlin.math.sin

/** The Material language symbol's 800-unit outline and latitude bands stay fixed.
 * Project three meridians onto its visible hemisphere. New lines enter behind the rim. */
internal class ClockGlobe {
    private val radius = 358.5f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 83f
    }
    private val fixedInk = Path().also { ink ->
        val grid = Path().apply {
            addCircle(0f, 0f, radius, Path.Direction.CW)
            for (y in listOf(-126f, 126f)) {
                val chord = kotlin.math.sqrt(radius * radius - y * y)
                moveTo(-chord, y)
                lineTo(chord, y)
            }
        }
        paint.getFillPath(grid, ink)
    }
    private val meridians = Path()
    private val movingInk = Path()

    fun build(out: Path, phase: Float, fill: Float) {
        val fraction = FamilyMotion.clockProgress(phase)
        val turn = fraction * 60f
        paint.strokeWidth = 79f + 4f * fill + 3f * sin(PI * fraction).toFloat()
        val movingRadius = 400f - paint.strokeWidth / 2f
        meridians.reset()
        for (i in 0..2) {
            val longitude = ((i * 60f + 60f + turn) % 180f - 90f) * PI / 180.0
            // The front grid is narrower near the centre and meets the rim at the limb.
            val bulge = (movingRadius * sin(longitude) / (1.0 + .4 * kotlin.math.cos(longitude))).toFloat()
            val quarter = .55228475f
            meridians.moveTo(0f, -movingRadius)
            meridians.cubicTo(quarter * bulge, -movingRadius, bulge, -quarter * movingRadius, bulge, 0f)
            meridians.cubicTo(bulge, quarter * movingRadius, quarter * bulge, movingRadius, 0f, movingRadius)
        }
        paint.getFillPath(meridians, movingInk)
        // Keep the stroked subpaths. Boolean operations on coincident rim edges
        // can fill a polar opening for a single frame as a meridian crosses the limb.
        out.set(fixedInk)
        out.addPath(movingInk)
        out.offset(480f, -480f)
    }
}
