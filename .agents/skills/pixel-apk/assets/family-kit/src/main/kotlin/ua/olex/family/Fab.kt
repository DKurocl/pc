package ua.olex.family

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp

/** Whether the page's one main action shows its label. Collapses to the icon while the page scrolls down. */
class FabState {
    var expanded by mutableStateOf(true)
}

@Composable
fun rememberFabState() = remember { FabState() }

/** Put on the scrolling content: scrolling down collapses the FAB, scrolling back up expands it. */
fun Modifier.fabScroll(state: FabState): Modifier = nestedScroll(object : NestedScrollConnection {
    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (available.y < -3f) state.expanded = false else if (available.y > 3f) state.expanded = true
        return Offset.Zero
    }
})

/**
 * The family's one FAB: Material 3 Expressive's extended FAB, an icon and a short word, bottom right
 * above the navigation bar or the mini player; compact while scrolling down. Only on a page with a
 * clear main action, and never over content or other controls; with no main action there is no FAB.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun FamilyFab(label: String, glyph: Glyph, state: FabState, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val haptics = rememberHaptics()
    val probe = LocalMotionProbe.current
    ExtendedFloatingActionButton(text = {
        if (probe == null) Text(label) else {
            val ink = LocalContentColor.current.toArgb()
            val paper = FloatingActionButtonDefaults.containerColor.toArgb()
            probe.observe("fabLabelColors") { mapOf("ink" to ink, "paper" to paper) }
            Text(label, Modifier.testTag("film-fab-label"))
        }
    }, icon = { Symbol(glyph) }, onClick = { haptics.tick(); onClick() }, expanded = state.expanded,
        modifier = modifier.padding(16.dp).then(if (probe == null) Modifier else Modifier.testTag("film-fab")).semantics { contentDescription = label })
}

/** Clock's fixed, icon-only primary action. The expanded text action uses FamilyFab. */
@Composable
fun FamilyIconFab(label: String, glyph: Glyph, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val haptics = rememberHaptics()
    androidx.compose.material3.FloatingActionButton(
        onClick = { haptics.tick(); onClick() },
        modifier = modifier.padding(UiTokens.pageGutter).size(80.dp).semantics { contentDescription = label },
        shape = RoundedCornerShape(24.dp),
        containerColor = androidx.compose.material3.MaterialTheme.colorScheme.primaryContainer,
        contentColor = androidx.compose.material3.MaterialTheme.colorScheme.onPrimaryContainer,
    ) { Symbol(glyph, size = 28.dp) }
}
