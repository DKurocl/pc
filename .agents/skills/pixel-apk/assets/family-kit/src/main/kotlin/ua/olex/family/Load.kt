package ua.olex.family

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** L1: only an explicit query result can represent Empty. A cached value starts Ready. */
sealed interface Load<out T> {
    data object Loading : Load<Nothing>
    data class Ready<T>(val value: T, val refreshing: Boolean = false) : Load<T>
    data object Empty : Load<Nothing>
    data class Failed(val message: String, val retry: () -> Unit) : Load<Nothing>
}

sealed interface Late<out T> {
    data object Pending : Late<Nothing>
    data class Known<T>(val value: T) : Late<T>
    data object Unavailable : Late<Nothing>
}

private val LocalHasResult = compositionLocalOf { false }

/** L3/L4/L7: show after the requested delay and preserve the minimum visible interval, including on rapid retries. */
@Composable
internal fun timedIndicator(active: Boolean, showAfter: Long): Boolean {
    var visible by remember { mutableStateOf(active && showAfter == 0L) }
    var since by remember { mutableLongStateOf(-1L) }
    LaunchedEffect(active, showAfter) {
        if (active) {
            if (!visible) {
                delay(showAfter)
                visible = true
            }
            if (since < 0L) since = withFrameMillis { it }
        } else if (visible) {
            val now = withFrameMillis { it }
            val elapsed = if (since < 0L) 0L else now - since
            val remaining = (FamilyMotion.minShow - elapsed).coerceAtLeast(0L)
            delay(remaining)
            visible = false
            since = -1L
        }
    }
    return visible
}

@Composable
internal fun BusyIndicator(modifier: Modifier) {
    if (decorationOff) {
        Box(modifier.semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate }, contentAlignment = Alignment.Center) {
            Symbol(Glyph.REFRESH, size = 20.dp)
        }
    } else {
        CircularProgressIndicator(modifier, strokeWidth = 2.dp)
    }
}

/**
 * L2: reserve the final bounded region for both slots. Use the same row geometry for skeleton and content.
 * L3: show an initial skeleton immediately, hold it for minShow, and bypass it for a cached first result.
 * L4: retain content while refreshing. The delayed indicator overlays this region without resizing it.
 * L5: a first-load failure has a Retry action. A refresh failure keeps the previous value and uses [messages].
 * Key the host by request identity when reusing a slot for a different entity.
 */
@Composable
fun <T> LoadHost(
    state: Load<T>,
    messages: Messages,
    modifier: Modifier,
    skeleton: @Composable () -> Unit,
    empty: @Composable () -> Unit,
    content: @Composable (T) -> Unit,
) {
    var retained by remember { mutableStateOf<Load.Ready<T>?>(null) }
    val ready = state as? Load.Ready<T>
    SideEffect {
        if (ready != null) retained = ready
        else if (state == Load.Empty) retained = null
    }
    val data = ready ?: retained
    val loading = state == Load.Loading && data == null
    val skeletonVisible = timedIndicator(loading, 0L)
    val refreshing = data != null && (ready?.refreshing == true || state == Load.Loading)
    val indicator = timedIndicator(refreshing, FamilyMotion.showAfter)
    val failure = state as? Load.Failed
    LaunchedEffect(failure?.message, data != null, messages) {
        if (failure != null && data != null) messages.show(failure.message)
    }
    BoxWithConstraints(modifier) {
        require(constraints.hasBoundedWidth && constraints.hasBoundedHeight) {
            "LoadHost needs the final bounded area. Set the row height when used inside a scrolling column."
        }
        val slot = Modifier.fillMaxSize()
        when {
            loading || skeletonVisible -> Box(slot.testTag("load-skeleton")) { skeleton() }
            state == Load.Empty -> Box(slot.testTag("load-empty")) { empty() }
            data != null -> Box(slot.testTag("load-content")) {
                CompositionLocalProvider(LocalHasResult provides true) { content(data.value) }
                if (indicator) BusyIndicator(Modifier.align(Alignment.TopEnd).padding(8.dp).size(24.dp).testTag("load-refreshing"))
            }
            failure != null -> Box(slot.testTag("load-failed")) {
                EmptyState(Glyph.ERROR, "Could not load", failure.message, Modifier.verticalScroll(rememberScrollState()),
                    action = "Retry", onAction = failure.retry)
            }
        }
    }
}

/** L6: reserve one final text line. Only a reported Unavailable under a resolved LoadHost can display its label. */
@Composable
fun <T> LateText(field: Late<T>, unavailable: String, modifier: Modifier = Modifier, format: (T) -> String) {
    val value = when (field) {
        Late.Pending -> ""
        is Late.Known -> format(field.value)
        Late.Unavailable -> if (LocalHasResult.current) unavailable else ""
    }
    Text(value, modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyMedium,
        minLines = 1, maxLines = 1, overflow = TextOverflow.Ellipsis)
}
