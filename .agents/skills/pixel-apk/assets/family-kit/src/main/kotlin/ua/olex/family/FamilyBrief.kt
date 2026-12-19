package ua.olex.family

import android.content.Context
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

enum class NanoStatus { CHECKING, UNAVAILABLE, DOWNLOADABLE, DOWNLOADING, READY, FAILED }

interface NanoEngine<T : Enum<T>> {
    suspend fun status(context: Context, download: Boolean): NanoStatus
    suspend fun choose(context: Context, prompt: String, choices: Collection<T>): T?
}

/** A model may select one offered fact. Never display the raw model response. */
fun <T : Enum<T>> checkedTopic(output: String?, choices: Collection<T>): T? =
    choices.singleOrNull { it.name == output?.trim() }

/** requestKey must only contain stable, non-sensitive identifiers. No prose is saved. */
@Composable
fun <T : Enum<T>> rememberBriefTopic(
    requestKey: String, prompt: String, choices: List<T>, engine: NanoEngine<T>,
    enabled: Boolean, visible: Boolean, pending: Boolean,
): T? {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val request = requestKey + "/" + choices.joinToString { it.name }
    var lastRequest by rememberSaveable { mutableStateOf<String?>(null) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val useModel = enabled && !pending && choices.size > 1 && !LocalPowerSave.current
    LaunchedEffect(request, prompt, useModel, enabled, visible, lifecycle, engine) {
        if (!enabled) {
            lastRequest = null
            selected = null
        }
        if (visible && useModel && lastRequest != request) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (lastRequest != request) {
                selected = engine.choose(context, prompt, choices)?.takeIf { it in choices }?.name
                lastRequest = request
            }
        }
    }
    return choices.singleOrNull { enabled && lastRequest == request && it.name == selected }
}

/** Shared inline surface. Only verified app copy, data keys and actions vary by application. */
@Composable
fun FamilyBrief(
    title: String, text: String, revealKey: String, pending: Boolean, visible: Boolean,
    source: String, modelPicked: Boolean, onNano: () -> Unit, modifier: Modifier = Modifier,
    askLabel: String? = null, onAsk: (() -> Unit)? = null, contextLine: String? = null,
    detailsContent: @Composable ColumnScope.() -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val still = decorationOff
    var shown by rememberSaveable { mutableStateOf<String?>(null) }
    var expanded by rememberSaveable(revealKey) { mutableStateOf(false) }
    LaunchedEffect(revealKey, visible, lifecycle, still) {
        if (visible && shown != revealKey) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (shown != revealKey && !still) delay(FamilyMotion.summaryPass.toLong())
            shown = revealKey
        }
    }
    val loading = !expanded && (pending || shown != revealKey && !still)
    val colors = MaterialTheme.colorScheme
    val haptics = rememberHaptics()
    val shape = RoundedCornerShape(UiTokens.outerCorner)
    val details = updateTransition(expanded, label = "Daily brief details")
    val paper = if (colors.surface.luminance() > .5f) colors.surfaceContainerLowest else Surfaces.card
    Column(modifier.fillMaxWidth().padding(top = 8.dp).summaryReflow(details, animate = visible)) {
        Surface(color = paper, shape = shape, modifier = Modifier.fillMaxWidth()) {
            Column {
                Column(Modifier.fillMaxWidth().semantics {
                    stateDescription = if (expanded) "Expanded" else "Collapsed"
                }.clickable(onClickLabel = if (expanded) "Collapse brief" else "Expand brief") {
                    haptics.tick()
                    expanded = !expanded
                    shown = revealKey
                }.padding(start = 20.dp, end = 20.dp, top = 19.dp, bottom = 15.dp),
                    verticalArrangement = Arrangement.spacedBy(if (loading) 10.dp else 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.size(24.dp)) {
                            Symbol(Glyph.TEXT_SNIPPET, Modifier.align(Alignment.BottomStart), size = 22.dp, filled = true)
                            Surface(Modifier.align(Alignment.TopEnd), color = paper,
                                shape = RoundedCornerShape(50)) {
                                Symbol(Glyph.AUTO_AWESOME, size = 12.dp, filled = true)
                            }
                        }
                        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        if (!loading) Symbol(if (expanded) Glyph.EXPAND_LESS else Glyph.EXPAND_MORE, size = 24.dp)
                    }
                    if (loading) SummaryLines("Preparing ${title.lowercase()}", animate = visible)
                    else Text(text, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge.copy(
                        letterSpacing = 0.sp))
                }
                details.SummaryDetails(animate = visible) {
                    Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!contextLine.isNullOrBlank()) Text(contextLine, style = MaterialTheme.typography.bodyMedium)
                        Text(source + if (modelPicked) " · Highlight picked by Gemini Nano" else "",
                            style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (onAsk != null && askLabel != null) FamilyButton(askLabel, onAsk, glyph = Glyph.SEARCH)
                            FamilyButton("On-device AI", onNano, kind = ButtonKind.TEXT)
                        }
                    }
                }
            }
        }
        details.SummaryDetails(animate = visible) {
            Column(Modifier.padding(top = UiTokens.rowGap), verticalArrangement = Arrangement.spacedBy(UiTokens.rowGap),
                content = detailsContent)
        }
    }
}

@Composable
fun NanoSettingsRow(place: RowPlace, enabled: Boolean, onClick: () -> Unit) {
    FamilyRow(place, "On-device AI", if (enabled) "On" else "Off",
        leading = { AccentDisc(Glyph.AUTO_AWESOME, Accent.DISPLAY) }, onClick = onClick)
}

@Composable
fun NanoSettingsPage(
    enabled: Boolean, onChange: (Boolean) -> Unit, back: () -> Unit, visible: Boolean,
    engine: NanoEngine<*>, purpose: String, facts: String, openLink: (String) -> Unit,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var status by remember(enabled) { mutableStateOf(NanoStatus.CHECKING) }
    var retry by remember { mutableIntStateOf(0) }
    var download by remember(enabled) { mutableStateOf(false) }
    LaunchedEffect(enabled, visible, lifecycle, retry) {
        if (visible && enabled) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val requested = download
            download = false
            status = if (requested) NanoStatus.DOWNLOADING else NanoStatus.CHECKING
            status = engine.status(context, requested)
        }
    }
    PageScaffold("On-device AI", back) {
        HeroCard {
            Symbol(Glyph.AUTO_AWESOME, size = 32.dp)
            Text("Gemini Nano", style = MaterialTheme.typography.headlineSmall)
            Text(purpose,
                style = MaterialTheme.typography.bodyLarge)
        }
        FamilyGroup(null, listOf { p ->
            SwitchRow(p, "Use on-device AI", "For ages 18 and up. By turning this on, you confirm you’re 18 or older.",
                enabled, onChange = onChange)
        })
        if (enabled) {
            val message = when (status) {
                NanoStatus.CHECKING -> "Checking this device…"
                NanoStatus.READY -> "Ready on this device"
                NanoStatus.DOWNLOADABLE -> "Download required. Use Wi-Fi to avoid mobile data charges."
                NanoStatus.DOWNLOADING -> "Android is downloading the model. You can leave this page."
                NanoStatus.UNAVAILABLE -> "Unavailable on this device. Android may still be setting up AICore."
                NanoStatus.FAILED -> "Couldn’t reach the model. Try again later."
            }
            Text(message, Modifier.padding(horizontal = 16.dp).semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyLarge)
            if (status != NanoStatus.READY && status != NanoStatus.CHECKING) {
                val install = status == NanoStatus.DOWNLOADABLE
                FamilyButton(if (install) "Download model" else "Check again", {
                    download = install
                    retry++
                }, glyph = if (install) Glyph.CLOUD_DOWNLOAD else Glyph.REFRESH)
            }
        }
        FamilyGroup("How it works", listOf(
            { p -> FamilyRow(p, "Privacy",
                "Processing happens on this phone. Google processes usage and performance metrics.") },
            { p -> FamilyRow(p, "How answers are checked",
                facts + " AI may pick the wrong topic. The brief works without it.") },
            { p -> FamilyRow(p, "Google ML Kit terms", null, trailing = { Symbol(Glyph.OPEN_IN_NEW) },
                onClick = { openLink("https://developers.google.com/ml-kit/genai-terms") }) },
        ))
    }
}
