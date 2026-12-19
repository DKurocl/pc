@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package ua.olex.family

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog

/** The caller owns draft values and closes the sheet after saving or deleting. */
@Composable
fun FamilyItemEditor(visible: Boolean, onDismiss: () -> Unit, onDelete: () -> Unit,
    onSave: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    FamilyEditorSheet(visible, onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            content()
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                FamilyButton("Delete", onDelete)
                FamilyButton("Save", onSave, kind = ButtonKind.PRIMARY)
            }
        }
    }
}

@Composable
fun FamilyTimePickerDialog(initialHour: Int, initialMinute: Int, use24Hour: Boolean,
    onDismiss: () -> Unit, onSave: (Int, Int) -> Unit) {
    val state = rememberTimePickerState(initialHour, initialMinute, use24Hour)
    Dialog(onDismissRequest = onDismiss) {
        PixelDialogDim()
        Surface(Modifier.width(304.dp), shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("Select time", modifier = Modifier.align(Alignment.Start), style = MaterialTheme.typography.labelMedium)
                TimePicker(state = state, layoutType = TimePickerLayoutType.Vertical)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    FamilyButton("Cancel", onDismiss, kind = ButtonKind.TEXT)
                    FamilyButton("OK", { onSave(state.hour, state.minute) }, kind = ButtonKind.TEXT)
                }
            }
        }
    }
}

@Composable
internal fun DeleteBackground(fromStart: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize().background(colors.error, RoundedCornerShape(32.dp)).padding(horizontal = 24.dp),
        contentAlignment = if (fromStart) Alignment.CenterStart else Alignment.CenterEnd) { Symbol(Glyph.DELETE, color = colors.onError) }
}

/** Place inside a keyed list item. The caller removes the item and provides undo. */
@Composable
fun FamilySwipeDelete(onDelete: () -> Unit, modifier: Modifier = Modifier, bothDirections: Boolean = false, content: @Composable RowScope.() -> Unit) {
    val state = rememberSwipeToDismissBoxState()
    SwipeToDismissBox(state = state, modifier = modifier, enableDismissFromStartToEnd = bothDirections,
        onDismiss = { if (it != SwipeToDismissBoxValue.Settled) onDelete() },
        backgroundContent = { DeleteBackground(state.dismissDirection == SwipeToDismissBoxValue.StartToEnd) }, content = content)
}
