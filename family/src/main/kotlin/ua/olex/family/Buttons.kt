@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package ua.olex.family

import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** How loud a button is: one [PRIMARY] per page at most, then tonal for the usual action, outlined for the third, plain text for the quiet one. */
enum class ButtonKind { PRIMARY, TONAL, OUTLINED, TEXT }

/**
 * The family's one button: Material 3 Expressive (round, squaring a little while pressed), a tick on press, and an optional
 * leading symbol. A button with a symbol is 52 dp tall (the owner's pick in the Design Lab); one without keeps Material's height.
 * L7: pass busy (including false at rest) to reserve a permanent icon slot. Short work never shows an indicator.
 * Never write a button with `Button(...)` in a screen: this is the one, so the press, the shape and the haptic are the same everywhere.
 */
@Composable
fun FamilyButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, kind: ButtonKind = ButtonKind.TONAL, glyph: Glyph? = null, enabled: Boolean = true, busy: Boolean? = null,
    leadingIcon: (@Composable () -> Unit)? = null) {
    val haptics = rememberHaptics()
    val shapes = ButtonDefaults.shapes()
    val hasSlot = leadingIcon != null || glyph != null || busy != null
    val working = if (busy != null) timedIndicator(busy, FamilyMotion.showAfter) else false
    val sized = if (hasSlot) modifier.heightIn(min = 52.dp) else modifier
    val click = { haptics.tick(); onClick() }
    val content: @Composable RowScope.() -> Unit = {
        if (hasSlot) {
            Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                if (working) BusyIndicator(Modifier.size(20.dp))
                else if (leadingIcon != null) leadingIcon()
                else Symbol(glyph ?: Glyph.CHECK, size = 20.dp, filled = kind == ButtonKind.PRIMARY)
            }
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        }
        Text(label)
    }
    when (kind) {
        ButtonKind.PRIMARY -> Button(onClick = click, modifier = sized, enabled = enabled && busy != true, shapes = shapes, content = content)
        ButtonKind.TONAL -> FilledTonalButton(onClick = click, modifier = sized, enabled = enabled && busy != true, shapes = shapes, content = content)
        ButtonKind.OUTLINED -> OutlinedButton(onClick = click, modifier = sized, enabled = enabled && busy != true, shapes = shapes, content = content)
        ButtonKind.TEXT -> TextButton(onClick = click, modifier = sized, enabled = enabled && busy != true, shapes = shapes, content = content)
    }
}
