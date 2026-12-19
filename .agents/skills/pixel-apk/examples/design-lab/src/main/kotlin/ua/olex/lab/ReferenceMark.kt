package ua.olex.lab

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import ua.olex.family.ActionSymbol
import ua.olex.family.FamilyButton
import ua.olex.family.FamilyReading
import ua.olex.family.FamilySlider

@Composable
internal fun ReferenceMarkDemo() {
    var angle by rememberSaveable { mutableFloatStateOf(32f) }
    var zero by rememberSaveable { mutableIntStateOf(0) }
    var marks by rememberSaveable { mutableIntStateOf(0) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FamilyReading("${angle.roundToInt() - zero}°", if (marks == 0) "Absolute angle" else "Relative to $zero°")
        FamilySlider("Instrument angle", "${angle.roundToInt()}°", angle, { angle = it }, range = -90f..90f)
        FamilyButton("Set zero", {
            zero = angle.roundToInt()
            marks++
        }, leadingIcon = { ReferenceMarkSymbol(marks) })
    }
}

/** A registering punch seats on the ruler, the two witness marks appear, then the punch lifts. */
@Composable
internal fun ReferenceMarkSymbol(event: Int) {
    ActionSymbol(event, modifier = Modifier.testTag("reference-mark-symbol"), size = 20.dp) { phase, ink ->
        fun reach(start: Float, end: Float): Float {
            val u = ((phase - start) / (end - start)).coerceIn(0f, 1f)
            return u * u * (3f - 2f * u)
        }
        val seat = reach(0f, .34f) - reach(.46f, .96f)
        val witness = reach(.28f, .48f) - reach(.64f, 1f)
        val y = 4f * seat
        drawLine(ink, Offset(3f, 19f), Offset(21f, 19f), 1.7f, cap = StrokeCap.Round)
        for (x in listOf(5f, 12f, 19f)) {
            drawLine(ink, Offset(x, 16.6f), Offset(x, 19f), 1.5f, cap = StrokeCap.Round)
        }
        drawLine(ink, Offset(12f, 3f + y), Offset(12f, 10f + y), 3.2f, cap = StrokeCap.Round)
        drawLine(ink, Offset(12f, 10f + y), Offset(12f, 12f + y), 1.4f, cap = StrokeCap.Round)
        if (witness > 0f) {
            val highlight = ink.copy(alpha = ink.alpha * witness)
            for (side in listOf(-1f, 1f)) {
                val start = Offset(12f + 3.5f * side, 13.5f)
                drawLine(highlight, start, start + Offset(side * 2.2f, -1.8f) * witness, 1.3f, cap = StrokeCap.Round)
            }
        }
    }
}
