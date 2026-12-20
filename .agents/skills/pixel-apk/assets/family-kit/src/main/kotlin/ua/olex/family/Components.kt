@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)

package ua.olex.family

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.foundation.indication
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.selection.toggleable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.lerp
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.paddingFromBaseline
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.Surface
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * The owner's app family (Earbuds, VPN, Music, TV, ...) shares one settings language, taken from
 * Android 17's own Settings: text rows in connected groups, coloured discs only on entries that open
 * a section, the Pixel switch, and choices on a page of their own.
 */

/**
 * The top level of Android Settings marks each entry with a bright disc of a fixed hue and a filled
 * symbol in a deep tone of the same hue (sound pink, connections cyan, storage yellow...). Only the
 * entries that lead somewhere get one; rows inside a page are text only.
 */
enum class Accent(val disc: Long, val ink: Long) {
    SOUND(0xFFFFAFD8, 0xFF5F1145), CONNECTION(0xFF7DD3F7, 0xFF003548), APPS(0xFFA8C7FA, 0xFF0B305F),
    BATTERY(0xFF86D993, 0xFF003916), DISPLAY(0xFFFFB68A, 0xFF552100), STORAGE(0xFFFDC424, 0xFF3F2E00), SYSTEM(0xFFC4C7C5, 0xFF2D3133),
}

@Composable
fun AccentDisc(glyph: Glyph, accent: Accent, size: androidx.compose.ui.unit.Dp = 40.dp) {
    Surface(shape = CircleShape, color = Color(accent.disc), modifier = Modifier.size(size)) {
        Box(contentAlignment = Alignment.Center) { Symbol(glyph, size = size * 0.6f, color = Color(accent.ink), filled = true) }
    }
}

/**
 * An empty page (nothing here yet, a sensor or permission is missing): a cookie shape with a symbol,
 * a title, one line and at most one action, centred. Never a list of reasons.
 */
@Composable
fun EmptyState(glyph: Glyph, title: String, line: String, modifier: Modifier = Modifier, action: String? = null, onAction: (() -> Unit)? = null) {
    val cs = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(96.dp).background(Surfaces.control, androidx.compose.material3.MaterialShapes.Cookie9Sided.toShape()), contentAlignment = Alignment.Center) {
            Symbol(glyph, size = 40.dp, color = cs.onSurfaceVariant)
        }
        Text(title, style = MaterialTheme.typography.titleLarge, color = cs.onSurface, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Text(line, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        if (action != null && onAction != null) FamilyButton(action, onAction)
    }
}

/**
 * Pixel Settings' switch (SettingsLib's expressive MaterialSwitch): the thumb always carries an
 * icon, a check when on and a cross when off; the thumb slides without overshoot and grows while
 * pressed. A null [onCheckedChange] leaves the tap to the row around it.
 */
@Composable
fun PixelSwitch(
    checked: Boolean, modifier: Modifier = Modifier, onCheckedChange: ((Boolean) -> Unit)? = null,
    enabled: Boolean = true, interactionSource: MutableInteractionSource? = null,
) {
    val cs = MaterialTheme.colorScheme
    val inspecting = LocalMotionProbe.current != null
    val source = interactionSource ?: remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val target = if (checked) 1f else 0f
    val position by animateFloatAsState(target,
        if (decorationOff) snap() else tween(FamilyMotion.switchDuration, easing = FamilyMotion.switchCurve(checked)),
        label = "Switch travel")
    val colors = SwitchDefaults.colors(uncheckedThumbColor = cs.outline,
        uncheckedTrackColor = cs.surfaceContainerHighest, uncheckedIconColor = cs.surfaceContainerHighest)
    val track = lerp(if (enabled) colors.uncheckedTrackColor else colors.disabledUncheckedTrackColor,
        if (enabled) colors.checkedTrackColor else colors.disabledCheckedTrackColor, position)
    val thumb = lerp(if (enabled) colors.uncheckedThumbColor else colors.disabledUncheckedThumbColor,
        if (enabled) colors.checkedThumbColor else colors.disabledCheckedThumbColor, position)
    val border = lerp(if (enabled) colors.uncheckedBorderColor else colors.disabledUncheckedBorderColor, track, position)
    val ink = lerp(if (enabled) colors.uncheckedIconColor else colors.disabledUncheckedIconColor,
        if (enabled) cs.primary else colors.disabledCheckedIconColor, position)
    val input = if (onCheckedChange == null) Modifier else Modifier.minimumInteractiveComponentSize()
        .toggleable(value = checked, interactionSource = source, indication = androidx.compose.material3.ripple(),
            enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
    val diameter = if (pressed && enabled) 28.dp else 24.dp
    Box(modifier.then(input).size(52.dp, 32.dp).background(track, CircleShape).border(2.dp, border, CircleShape),
        contentAlignment = Alignment.CenterStart) {
        Box(Modifier.offset(x = 16.dp + 20.dp * position - diameter / 2).size(diameter).background(thumb, CircleShape),
            contentAlignment = Alignment.Center) {
            Symbol(if (checked) Glyph.CHECK else Glyph.CLOSE,
                modifier = if (inspecting) Modifier.testTag("film-switch-thumb") else Modifier,
                size = SwitchDefaults.IconSize, color = ink, pressed = false)
        }
    }
}

/** A section title over a group: primary colour, titleSmall, 16 dp in from the group's edge. */
@Composable
fun GroupTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(start = 16.dp)
            .paddingFromBaseline(top = UiTokens.sectionBaselineFromTop, bottom = UiTokens.sectionBaselineToGroup)
            .semantics { heading() })
}

/** Where a row sits in its group: the group's outer corners are round, the inner ones tight. */
data class RowPlace(val first: Boolean, val last: Boolean) {
    companion object { val Alone = RowPlace(first = true, last = true) }
}

const val ROW_GAP_DP = 2

/**
 * One row of a settings group, as Android 17 draws it: the group's outer corners round (20 dp), the
 * joins tight (4 dp) with a 2 dp gap. A press is the system ripple and nothing else (the owner's pick:
 * rows never change shape). Text only: a title and at most one grey summary line, never a value on the
 * side; [leading] is only for entries that open a section ([AccentDisc] at the top level, [EntryIcon] one level down).
 */
@Composable
fun FamilyRow(
    place: RowPlace, title: String, summary: String?, modifier: Modifier = Modifier,
    enabled: Boolean = true, danger: Boolean = false, leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null, toggle: Boolean? = null, selected: Boolean? = null,
    interaction: MutableInteractionSource = remember { MutableInteractionSource() },
    /** A long press (for rows that can be selected, such as files). With it the row also reports its [highlighted] state as selected. */
    onLongClick: (() -> Unit)? = null,
    /** The row is part of a selection: it takes the container tone instead of the card tone. */
    highlighted: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val still = decorationOff
    val enter = if (still) snap<Float>() else MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    val exit = if (still) snap<Float>() else MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    val outer = UiTokens.rowOuterCorner; val inner = UiTokens.innerCorner
    val shape = RoundedCornerShape(if (place.first) outer else inner, if (place.first) outer else inner, if (place.last) outer else inner, if (place.last) outer else inner)
    val semantics = Modifier.semantics {
        when {
            toggle != null -> { role = Role.Switch; toggleableState = ToggleableState(toggle) }
            selected != null -> { role = Role.RadioButton; this.selected = selected }
            onLongClick != null -> this.selected = highlighted
        }
    }
    val paper by animateColorAsState(if (highlighted) cs.secondaryContainer else Surfaces.card, if (still) snap() else MaterialTheme.motionScheme.fastEffectsSpec(), label = "Row tone")
    val content: @Composable () -> Unit = {
        val topPadding = if (summary == null) 12.dp else 16.dp
        val bottomPadding = if (summary == null) 12.dp else 14.dp
        Row(Modifier.heightIn(min = UiTokens.rowMinHeight).padding(start = 16.dp, end = 16.dp, top = topPadding, bottom = bottomPadding),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            leading?.invoke()
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 20.sp, letterSpacing = 0.sp, fontWeight = FontWeight.Medium), color = if (danger) cs.error else if (highlighted) cs.onSecondaryContainer else if (!enabled) cs.onSurfaceVariant else cs.onSurface)
                if (summary != null) AnimatedContent(summary, label = "Row summary", transitionSpec = { fadeIn(enter) togetherWith fadeOut(exit) }) {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = if (highlighted) cs.onSecondaryContainer else if (!enabled) cs.outline else cs.onSurfaceVariant)
                }
            }
            trailing?.invoke()
        }
    }
    val ripple = androidx.compose.material3.RippleConfiguration(color = cs.onSurface,
        rippleAlpha = androidx.compose.material.ripple.RippleAlpha(
            draggedAlpha = .16f, focusedAlpha = .1f, hoveredAlpha = .08f,
            pressedAlpha = if (LocalFamilyDark.current) .12f else .21f))
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalRippleConfiguration provides ripple) {
        if (onClick != null && onLongClick != null) Surface(shape = shape, color = paper, modifier = modifier.fillMaxWidth().then(semantics)) {
            Box(Modifier.combinedClickable(enabled = enabled, interactionSource = interaction, indication = androidx.compose.material3.ripple(), onClick = onClick, onLongClick = onLongClick)) { content() }
        }
        else if (onClick != null) Surface(onClick = onClick, enabled = enabled, shape = shape, color = paper, interactionSource = interaction,
            modifier = modifier.fillMaxWidth().then(semantics), content = content)
        else Surface(shape = shape, color = paper, modifier = modifier.fillMaxWidth().then(semantics), content = content)
    }
}

/** The bare light-grey icon of an entry that opens a sub-page one level below the top: no container, no colour. */
@Composable
fun EntryIcon(glyph: Glyph) { Symbol(glyph, size = 24.dp, color = MaterialTheme.colorScheme.onSurfaceVariant) }

/** A setting's on/off: the whole row toggles, the Pixel switch on its vertical centre shows the state. */
@Composable
fun SwitchRow(place: RowPlace, title: String, summary: String?, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    val haptics = rememberHaptics()
    val press = remember { MutableInteractionSource() }
    FamilyRow(place, title, summary, enabled = enabled, toggle = checked, interaction = press,
        trailing = { PixelSwitch(checked, enabled = enabled, interactionSource = press) }) {
        haptics.toggle(!checked); onChange(!checked)
    }
}

/**
 * A choice's own page, as Android Settings opens one (Screen timeout, Dark theme): the options as
 * radio rows in one group; picking one only marks it: the page closes with Back, never by itself.
 */
@Composable
fun ChoicePage(title: String, options: List<String>, selected: Int, onDismiss: () -> Unit, footer: String? = null, onSelect: (Int) -> Unit) {
    val haptics = rememberHaptics()
    // A page like every other (top bar, Back, the page's arrival), not a dialog: Back moves between pages the same way everywhere.
    PageScaffold(title, onBack = onDismiss) {
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(ROW_GAP_DP.dp)) {
            options.forEachIndexed { i, label ->
                FamilyRow(RowPlace(i == 0, i == options.lastIndex), label, null, selected = i == selected,
                    leading = { RadioButton(selected = i == selected, onClick = null) }) {
                    if (i != selected) { haptics.tick(); onSelect(i) }
                }
            }
        }
        if (footer != null) Text(footer, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp))
    }
}

/** Builds a group of rows that know their place in it, for groups whose rows are decided at runtime. */
@Composable
fun FamilyGroup(title: String?, rows: List<@Composable (RowPlace) -> Unit>, modifier: Modifier = Modifier) {
    if (rows.isEmpty()) return
    Column(modifier.fillMaxWidth()) {
        if (title != null) GroupTitle(title)
        Column(verticalArrangement = Arrangement.spacedBy(ROW_GAP_DP.dp)) {
            rows.forEachIndexed { i, row -> row(RowPlace(i == 0, i == rows.lastIndex)) }
        }
    }
}

/**
 * The one top bar of every page in every owner app: left-aligned 22 sp title, as Clock names its tabs and Settings its pages,
 * a round tonal back button (none on a root page), actions in the same tonal circles and an optional
 * [overflow] that may be bare. Same height, sizes and tones everywhere; it never changes size while
 * the page scrolls. System Back works through Predictive Back (the page's own BackHandler).
 */
@Composable
fun FamilyTopBar(title: String, onBack: (() -> Unit)?, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit = {}, overflow: (() -> Unit)? = null, subtitle: String? = null) {
    Row(modifier.fillMaxWidth().padding(start = if (onBack == null) 24.dp else 20.dp, end = UiTokens.pageGutter - 4.dp)
        .heightIn(min = if (onBack == null) 64.dp else 56.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (onBack != null) HeaderAction(Glyph.ARROW_BACK, "Back", onBack)
        Column(Modifier.weight(1f)) {
            Text(title, modifier = Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Normal),
                maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale > 1f) 2 else 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            // A line of context under the title (where and when), as Pixel's Weather names the place under its title.
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, fontFeatureSettings = "tnum"), color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        // The 4 dp inset inside each 48 dp target makes an 8 dp gap between 40 dp discs.
        Row(verticalAlignment = Alignment.CenterVertically) {
            actions()
            if (overflow != null) HeaderAction(Glyph.MORE_VERT, "More options", overflow)
        }
    }
}

/**
 * A page's scroll that stays where the user left it. Compose clamps a scroll to the content's height, so a page that is short for a
 * moment (data reloading after the app was away, the PC reconnecting) would land at the top for good. This keeps the position the
 * user scrolled to (saved with the page) and goes back to it once the content is tall enough again.
 */
@Composable
fun rememberKeptScroll(): androidx.compose.foundation.ScrollState {
    val state = rememberScrollState()
    var wanted by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableIntStateOf(state.value) }
    LaunchedEffect(state) {
        // The flow reads the state when it is collected, so the move back below has finished (not moving) by the next reading.
        androidx.compose.runtime.snapshotFlow { Triple(state.value, state.maxValue, state.isScrollInProgress) }.collect { (value, max, moving) ->
            when {
                moving -> wanted = value
                value < wanted && max > value -> state.scrollTo(minOf(wanted, max))
            }
        }
    }
    return state
}

/** A page: the top bar, then content on the page tone; pass [bottomBar] for the navigation bar and [floatingActionButton] only if the page has one main action. */
@Composable
fun PageScaffold(
    title: String, onBack: (() -> Unit)?, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit = {}, overflow: (() -> Unit)? = null,
    bottomBar: @Composable () -> Unit = {}, floatingActionButton: @Composable () -> Unit = {}, fab: FabState? = null,
    /** False for a page whose content scrolls by itself (a lazy list): the page then gives it the room left and does not scroll. */
    scroll: Boolean = true,
    /** Pull down to refresh, as Google's apps do, instead of a refresh button. [busy] is the work it started still running. */
    onRefresh: (() -> Unit)? = null, busy: Boolean = false,
    /** A line of context under the title; only a root page has one. */
    subtitle: String? = null,
    /** The scroll to use instead of the page's own, for a root page whose tabs each keep theirs ([rememberKeptScroll]). */
    scrollState: androidx.compose.foundation.ScrollState? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (onBack != null && !LocalBackHost.current) androidx.activity.compose.BackHandler(onBack = onBack)
    // How the page arrives, as Google's apps move (measured on Clock and Settings): a tab page is there at once, a page deeper in comes
    // from 48 dp toward the end and fades in with its travel nearly done in 100 ms, and the page you come back to fades in. Read once.
    val asked = LocalPageEnter.current
    val enter = remember { asked ?: if (onBack != null) PageEnter.FORWARD else PageEnter.THROUGH }
    val still = decorationOff
    val arrive = remember { androidx.compose.animation.core.Animatable(if (still || enter == PageEnter.NONE || enter == PageEnter.THROUGH) 1f else 0f) }
    LaunchedEffect(still) {
        if (still) arrive.snapTo(1f)
        else arrive.animateTo(1f, androidx.compose.animation.core.tween(FamilyMotion.pageTravel, easing = FamilyMotion.decelerate))
    }
    val shift = with(androidx.compose.ui.platform.LocalDensity.current) { FamilyMotion.pageOffset.toPx() }
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    // The top bar below applies the status bar inset itself; Scaffold must not also put it in the content padding, or every page gets
    // a status bar high gap above its title.
    val dockAction = fab != null
    androidx.compose.material3.Scaffold(modifier = modifier, containerColor = Surfaces.page, bottomBar = {
        if (dockAction) Column(Modifier.fillMaxWidth().navigationBarsPadding(), horizontalAlignment = Alignment.End) {
            floatingActionButton()
            bottomBar()
        } else bottomBar()
    }, floatingActionButton = { if (!dockAction) floatingActionButton() },
        contentWindowInsets = androidx.compose.material3.ScaffoldDefaults.contentWindowInsets.exclude(WindowInsets.statusBars)) { insets ->
        Column(Modifier.padding(insets).fillMaxSize().graphicsLayer {
            val p = arrive.value
            alpha = (p * 1.6f).coerceIn(0f, 1f)
            if (enter == PageEnter.FORWARD) translationX = (1f - p) * shift * (if (rtl) -1f else 1f)
        }) {
            FamilyTopBar(title, onBack, Modifier.statusBarsPadding(), actions, overflow, subtitle)
            val own = if (scroll && scrollState == null) rememberKeptScroll() else null
            val scrolled = if (scroll) scrollState ?: own else null
            val page: @Composable (Modifier) -> Unit = { m ->
                Column(m.let { if (fab != null) it.fabScroll(fab) else it }.let { if (scrolled != null) it.verticalScroll(scrolled) else it }
                    .padding(horizontal = UiTokens.pageGutter, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
            }
            if (onRefresh == null) page(Modifier.weight(1f))
            else {
                // The indicator shows only for a pull, never for the app's own background checks, and stays at least a moment,
                // so a check that answers at once still reads as done rather than as a flicker.
                var pulled by remember { mutableStateOf(false) }
                val busyNow by rememberUpdatedState(busy)
                val haptics = rememberHaptics()
                LaunchedEffect(pulled) {
                    if (!pulled) return@LaunchedEffect
                    // motion: MM-18 choice none
                    kotlinx.coroutines.delay(FamilyMotion.busyAnnounce.toLong())
                    var waited = 0
                    // motion: MM-18 choice none
                    while (busyNow && waited < FamilyMotion.busyTimeout) { kotlinx.coroutines.delay(FamilyMotion.busyPoll.toLong()); waited += FamilyMotion.busyPoll }
                    pulled = false
                }
                val state = androidx.compose.material3.pulltorefresh.rememberPullToRefreshState()
                androidx.compose.material3.pulltorefresh.PullToRefreshBox(isRefreshing = pulled, onRefresh = { haptics.tick(); pulled = true; onRefresh() }, state = state,
                    modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds(),
                    indicator = { androidx.compose.material3.pulltorefresh.PullToRefreshDefaults.LoadingIndicator(state = state, isRefreshing = pulled, modifier = Modifier.align(Alignment.TopCenter)) },
                ) {
                    // Make room above the reading. Follow the indicator through pull, refresh and release.
                    page(Modifier.fillMaxSize().offset {
                        val threshold = androidx.compose.material3.pulltorefresh.PullToRefreshDefaults.PositionalThreshold
                        androidx.compose.ui.unit.IntOffset(0, (state.distanceFraction * threshold.toPx()).toInt())
                    })
                }
            }
        }
    }
}

/**
 * What a [ConnectedChoice] above it shows, switched as Google's apps switch views: the new view slides in a little from the side
 * of the chosen option and fades in while the old one leaves the other way, and the height follows on a spring.
 */
@Composable
fun ChoiceContent(index: Int, modifier: Modifier = Modifier, content: @Composable ColumnScope.(Int) -> Unit) {
    val still = decorationOff
    val slide = MaterialTheme.motionScheme.defaultSpatialSpec<androidx.compose.ui.unit.IntOffset>()
    val size = MaterialTheme.motionScheme.defaultSpatialSpec<androidx.compose.ui.unit.IntSize>()
    // Material's shared axis timing: the old view is gone in 90 ms, then the new one fades in, so the two never show over each other.
    val fadeIn = FamilyMotion.choiceIn
    val fadeOut = FamilyMotion.choiceOut
    androidx.compose.animation.AnimatedContent(index, modifier, label = "Choice content", transitionSpec = {
        if (still) androidx.compose.animation.EnterTransition.None togetherWith androidx.compose.animation.ExitTransition.None
        else {
            val forward = targetState > initialState
            (androidx.compose.animation.slideInHorizontally(slide) { w -> (if (forward) w else -w) / 8 } + androidx.compose.animation.fadeIn(fadeIn)) togetherWith
                (androidx.compose.animation.slideOutHorizontally(slide) { w -> (if (forward) -w else w) / 8 } + androidx.compose.animation.fadeOut(fadeOut)) using
                androidx.compose.animation.SizeTransform(clip = false) { _, _ -> size }
        }
    }) { shown -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { content(shown) } }
}

/** How a [PageScaffold] arrives: at once (a tab, THROUGH kept for old callers), from the end (deeper), fading in (back), or at once. */
enum class PageEnter { THROUGH, FORWARD, BACK, NONE }

/** Set by an app's navigation for the page it is about to show; without it a page with a back arrow comes from the end, any other fades through. */
/** True when the app itself handles Back for its pages (with the predictive animation), so a page registers no handler of its own. */
val LocalBackHost = androidx.compose.runtime.staticCompositionLocalOf { false }

val LocalPageEnter = androidx.compose.runtime.staticCompositionLocalOf<PageEnter?> { null }

/** A fixed 48 dp target around a 40 dp disc. Press only changes the disc, never the hit area. */
@Composable
fun HeaderAction(glyph: Glyph, description: String, onClick: () -> Unit, filled: Boolean = false) {
    val haptics = rememberHaptics()
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val corner by animateDpAsState(if (pressed) 12.dp else 20.dp,
        if (decorationOff) snap() else MaterialTheme.motionScheme.fastEffectsSpec(), label = "Header press")
    Box(Modifier.size(48.dp)
        .clickable(interactionSource = source, indication = null, role = Role.Button,
            onClickLabel = if (glyph == Glyph.ARROW_BACK) "Go back" else null) { haptics.tick(); onClick() }
        .semantics { contentDescription = description }, contentAlignment = Alignment.Center) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(corner)).background(Surfaces.control)
            .indication(source, androidx.compose.material3.ripple(color = MaterialTheme.colorScheme.onSurface)),
            contentAlignment = Alignment.Center) {
            Symbol(glyph, filled = filled, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A number whose digits roll when they change, each on its own, on the fast spatial spring. */
@Composable
fun RollingNumber(text: String, style: TextStyle, modifier: Modifier = Modifier, color: Color = Color.Unspecified, spacing: Float = -0.02f, tabular: Boolean = false) {
    val spatial = MaterialTheme.motionScheme.fastSpatialSpec<IntOffset>()
    val effects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    val still = decorationOff
    val base = style.copy(letterSpacing = (spacing * (if (style.fontSize.isSp) style.fontSize.value else 16f)).sp, fontFeatureSettings = if (tabular) "tnum" else null, color = if (color != Color.Unspecified) color else style.color)
    Row(modifier.semantics(mergeDescendants = true) { contentDescription = text }) {
        text.forEachIndexed { i, ch ->
            key(text.length - i) {
                AnimatedContent(ch, label = "Digit", transitionSpec = {
                    val up = targetState > initialState
                    if (still) androidx.compose.animation.EnterTransition.None togetherWith androidx.compose.animation.ExitTransition.None
                    else if (!initialState.isDigit() || !targetState.isDigit()) fadeIn(effects) togetherWith fadeOut(effects)
                    else (slideInVertically(spatial) { h -> if (up) h else -h } + fadeIn(effects)) togetherWith
                        (slideOutVertically(spatial) { h -> if (up) -h else h } + fadeOut(effects)) using SizeTransform(clip = true)
                }) { c ->
                    val density = androidx.compose.ui.platform.LocalDensity.current.density
                    LocalMotionProbe.current?.observe("digit:$i:$c") { transition.layerValues(density) }
                    Text(c.toString(), style = base, maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

/**
 * A choice chip (a mood, a filter): a pill at rest that squares its corners when chosen and more
 * under the finger, tonal colours that cross-fade, and an optional [MotionGlyph] that plays its own
 * gesture as the chip is chosen.
 */
@Composable
fun FamilyChip(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, glyph: Glyph? = null, motion: MotionGlyph? = null) {
    val cs = MaterialTheme.colorScheme
    val still = decorationOff
    val haptics = rememberHaptics()
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val spec = MaterialTheme.motionScheme.fastSpatialSpec<Dp>()
    val corner by animateDpAsState(when { pressed && selected -> 8.dp; pressed -> 12.dp; selected -> 14.dp; else -> 20.dp }, if (still) snap() else spec, label = "Chip corner")
    val paper by animateColorAsState(if (selected) cs.primary else cs.surfaceContainerHighest, if (still) snap() else MaterialTheme.motionScheme.fastEffectsSpec(), label = "Chip surface")
    val ink by animateColorAsState(if (selected) cs.onPrimary else cs.onSurfaceVariant, if (still) snap() else MaterialTheme.motionScheme.fastEffectsSpec(), label = "Chip ink")
    Surface(selected = selected, onClick = { if (!selected) { haptics.tick(); onClick() } }, shape = RoundedCornerShape(corner), color = paper, contentColor = ink,
        interactionSource = interaction, modifier = modifier.minimumInteractiveComponentSize()) {
        Row(Modifier.padding(start = if (glyph != null || motion != null) 12.dp else 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (motion != null) MotionSymbol(motion, selected, size = 20.dp, color = ink, pressed = pressed)
            else if (glyph != null) Symbol(glyph, size = 20.dp, color = ink, filled = selected, pressed = pressed)
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

/** Android's main switch: the one on/off a whole page depends on, a tall pill in the primary container above the other settings. */
@Composable
fun MainSwitchBar(title: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val haptics = rememberHaptics()
    val press = remember { MutableInteractionSource() }
    Surface(
        onClick = { haptics.toggle(!checked); onChange(!checked) },
        enabled = enabled, shape = RoundedCornerShape(36.dp), color = cs.primaryContainer, contentColor = cs.onPrimaryContainer, interactionSource = press,
        modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp).semantics { role = Role.Switch; toggleableState = ToggleableState(checked) },
    ) {
        Row(Modifier.padding(start = 28.dp, end = 20.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp), modifier = Modifier.weight(1f))
            PixelSwitch(checked, enabled = enabled, interactionSource = press)
        }
    }
}


/**
 * A card or tile under the finger: it dips in fast and comes back with one soft, small overshoot
 * (the owner found a harder rebound abrupt). Read in the draw phase; no recomposition while pressed.
 */
@Composable
fun Modifier.cardPress(depth: Float = 0.96f): Modifier {
    if (decorationOff) return this
    var down by remember { mutableStateOf(false) }
    val scale by androidx.compose.animation.core.animateFloatAsState(if (down) depth else 1f,
        if (down) FamilyMotion.cardDown else FamilyMotion.cardUp, label = "card press")
    return this.pointerInput(Unit) {
        awaitEachGesture { awaitFirstDown(requireUnconsumed = false); down = true; try { waitForUpOrCancellation() } finally { down = false } }
    }.graphicsLayer { scaleX = scale; scaleY = scale }
}


/**
 * 2 to 4 short options for the mode of the content being viewed (Today, Week, Month) as one connected button group; the chosen one fills and rounds fully.
 * The options not chosen sit on the control tone ([Surfaces.control]), because Material's own unchosen tone is the page's tone in the light theme
 * and the group would vanish there.
 */
@Composable
fun ConnectedChoice(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val haptics = rememberHaptics()
    val colors = androidx.compose.material3.ToggleButtonDefaults.colors(containerColor = Surfaces.control)
    val spacing = androidx.compose.material3.ButtonGroupDefaults.ConnectedSpaceBetween
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val style = MaterialTheme.typography.labelLarge
    LocalMotionProbe.current?.observe("choice") { mapOf("selected" to selected) }
    val option: @Composable (Int, String, Modifier) -> Unit = { i, text, segment ->
        androidx.compose.material3.ToggleButton(checked = i == selected, onCheckedChange = { if (i != selected) { haptics.tick(); onSelect(i) } },
            colors = colors, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp),
            shapes = when (i) {
                0 -> androidx.compose.material3.ButtonGroupDefaults.connectedLeadingButtonShapes()
                options.lastIndex -> androidx.compose.material3.ButtonGroupDefaults.connectedTrailingButtonShapes()
                else -> androidx.compose.material3.ButtonGroupDefaults.connectedMiddleButtonShapes()
            }, modifier = segment.semantics { role = Role.RadioButton; this.selected = i == selected }) {
            Text(text, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
    androidx.compose.foundation.layout.BoxWithConstraints(modifier.selectableGroup()) {
        val cellWidth = (maxWidth - spacing * (options.size - 1).coerceAtLeast(0)) / options.size.coerceAtLeast(1)
        val padding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp)
        val direction = androidx.compose.ui.platform.LocalLayoutDirection.current
        val textWidth = with(androidx.compose.ui.platform.LocalDensity.current) {
            (cellWidth - padding.calculateLeftPadding(direction) - padding.calculateRightPadding(direction)).roundToPx()
        }
        val stack = options.any { label -> measurer.measure(label, style, softWrap = false).size.width > textWidth }
        if (stack) FamilyGroup(null, options.mapIndexed { i, label ->
            { place -> FamilyRow(place, label, null, selected = i == selected, highlighted = i == selected,
                leading = { RadioButton(selected = i == selected, onClick = null) }) {
                if (i != selected) { haptics.tick(); onSelect(i) }
            } }
        }) else Row(horizontalArrangement = Arrangement.spacedBy(spacing)) {
            options.forEachIndexed { i, label -> option(i, label, Modifier.weight(1f)) }
        }
    }
}
