package ua.olex.family

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp

/** A Contacts-style search entry. The caller owns the query, filtering, navigation and list position. */
@Composable
fun DirectorySearch(
    hint: String,
    value: String,
    editing: Boolean,
    onValueChange: (String) -> Unit,
    onOpen: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    requestKeyboard: Boolean = false,
    onKeyboardRequested: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val ink = colors.onSurfaceVariant
    val style = MaterialTheme.typography.bodyLarge
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(editing, requestKeyboard) {
        if (editing && requestKeyboard) {
            requester.requestFocus()
            keyboard?.show()
            onKeyboardRequested()
        }
    }
    val surface = modifier.fillMaxWidth().clip(CircleShape).background(colors.surfaceContainerHigh)
    if (!editing) {
        Row(surface.clickable(role = Role.Button, onClick = onOpen)
            .heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Symbol(Glyph.SEARCH, size = 24.dp, color = ink)
            Spacer(Modifier.width(12.dp))
            Text(hint, color = ink, style = style)
        }
        return
    }
    Row(surface.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onClose, modifier = Modifier.semantics { contentDescription = "Close search" }) {
            Symbol(Glyph.ARROW_BACK, color = ink)
        }
        BasicTextField(value, onValueChange, Modifier.weight(1f).focusRequester(requester)
            .semantics { contentDescription = hint }, singleLine = true,
            textStyle = style.copy(color = colors.onSurface), cursorBrush = SolidColor(colors.primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
            decorationBox = { inner ->
                Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) Text(hint, color = ink, style = style)
                    inner()
                }
            })
        if (value.isNotEmpty()) IconButton(onClick = { onValueChange(""); requester.requestFocus(); keyboard?.show() },
            modifier = Modifier.semantics { contentDescription = "Clear search" }) { Symbol(Glyph.CLOSE, color = ink) }
        else Spacer(Modifier.width(16.dp))
    }
}
