package ua.olex.family

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** One finger's raw touch on a [TouchpadSurface]: where, when (uptime ms) and whether it went down, moved or up. */
data class Touch(val id: Long, val x: Float, val y: Float, val time: Long, val kind: Kind) {
    enum class Kind { DOWN, MOVE, UP }
}

/**
 * A large card that reports every finger as it is, for a remote touchpad: the caller turns touches into pointer
 * moves, clicks and scrolls. The hint sits in the middle while nothing touches it.
 */
@Composable
fun TouchpadSurface(hint: String, onTouch: (Touch) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val colors = MaterialTheme.colorScheme
    var touching by remember { mutableStateOf(false) }
    Box(modifier.fillMaxWidth().clip(RoundedCornerShape(UiTokens.outerCorner)).background(Surfaces.card)
        .semantics { contentDescription = hint }
        .then(if (!enabled) Modifier else Modifier.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent()
                    for (c in event.changes) {
                        val kind = when {
                            c.pressed && !c.previousPressed -> Touch.Kind.DOWN
                            !c.pressed && c.previousPressed -> Touch.Kind.UP
                            c.pressed && c.position != c.previousPosition -> Touch.Kind.MOVE
                            else -> null
                        } ?: continue
                        onTouch(Touch(c.id.value, c.position.x, c.position.y, c.uptimeMillis, kind))
                        c.consume()
                    }
                    touching = event.changes.any { it.pressed }
                }
            }
        }), contentAlignment = Alignment.Center) {
        if (!touching) Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(24.dp)) {
            Symbol(Glyph.TOUCH_APP, size = 32.dp, color = colors.onSurfaceVariant)
            Text(hint, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        }
    }
}

/**
 * A text entry in the family's filled shape. [onValueChange] gets the whole new value with its cursor, so a caller
 * that forwards typing (a remote keyboard) can tell what was added or deleted. A [secret] field (a password) shows
 * dots, asks for the password keyboard and never corrects or suggests.
 */
@Composable
fun FamilyTextField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    hint: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = false,
    imeAction: ImeAction = ImeAction.Default,
    onImeAction: () -> Unit = {},
    autoCorrect: Boolean = true,
    secret: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.bodyLarge
    BasicTextField(value, onValueChange, modifier.fillMaxWidth().semantics { contentDescription = hint },
        singleLine = singleLine, textStyle = style.copy(color = colors.onSurface), cursorBrush = SolidColor(colors.primary),
        keyboardOptions = if (secret) KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = imeAction)
            else KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, autoCorrectEnabled = autoCorrect, imeAction = imeAction),
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardActions = KeyboardActions(onAny = { onImeAction() }),
        decorationBox = { inner ->
            Box(Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(UiTokens.innerCorner))
                .background(colors.surfaceContainerHigh).padding(horizontal = 16.dp, vertical = 14.dp),
                contentAlignment = Alignment.CenterStart) {
                if (value.text.isEmpty()) Text(hint, color = colors.onSurfaceVariant, style = style)
                inner()
            }
        })
}

/** A value with the cursor at its end, for a [FamilyTextField] whose text the caller replaced. */
fun TextFieldValue.atEnd(text: String) = TextFieldValue(text, TextRange(text.length))
