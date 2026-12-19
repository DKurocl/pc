package ua.olex.family

import androidx.compose.foundation.layout.Box
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.snap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * A short message after something happened, shown as a Snackbar above the bottom bar, never as a Toast. [show] may be called from anywhere (an activity,
 * a result callback); the newest message replaces the one on screen. Put one [MessageHost] over the app's pages.
 */
internal data class Message(val text: String, val action: String? = null, val onAction: () -> Unit = {})

class Messages {
    internal val queue = Channel<Message>(Channel.CONFLATED)
    fun show(text: String, action: String, onAction: () -> Unit) { queue.trySend(Message(text, action, onAction)) }
    fun show(text: String) { queue.trySend(Message(text)) }
}

@Composable
fun MessageHost(messages: Messages, above: Dp = 0.dp, modifier: Modifier = Modifier) {
    val state = remember { SnackbarHostState() }
    LocalMotionProbe.current?.observe("message") { mapOf("present" to if (state.currentSnackbarData == null) 0 else 1) }
    LaunchedEffect(messages) {
        messages.queue.receiveAsFlow().collectLatest { message ->
            val result = state.showSnackbar(message.text, message.action, duration = if (message.action == null) SnackbarDuration.Short else SnackbarDuration.Long)
            if (result == SnackbarResult.ActionPerformed) message.onAction()
        }
    }
    Box(modifier) {
        SnackbarHost(state, Modifier.align(Alignment.BottomCenter).padding(bottom = above)) { message ->
            if (LocalFamilyDark.current) {
                val colors = MaterialTheme.colorScheme
                androidx.compose.material3.Snackbar(snackbarData = message,
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
                    containerColor = Surfaces.control, contentColor = colors.onSurface,
                    actionColor = colors.primary)
            } else {
                androidx.compose.material3.Snackbar(snackbarData = message)
            }
        }
    }
}

/** Animate a bounded content resize and retarget the current size on another toggle. */
@Composable
fun Modifier.familyExpand(): Modifier = animateContentSize(
    if (decorationOff) snap() else MaterialTheme.motionScheme.fastSpatialSpec())

/** Use as the scaffold's bottom bar so the FAB and content move above a visible message. */
@Composable
fun MessageBar(messages: Messages, navigation: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().familyExpand()) {
            MessageHost(messages)
        }
        navigation()
    }
}
