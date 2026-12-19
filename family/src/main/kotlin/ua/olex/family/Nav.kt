package ua.olex.family

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.ripple
import androidx.compose.ui.draw.clip
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** One destination: a label and the icon that morphs for it (see [MorphIcons]). */
data class NavItem(val label: String, val icon: MorphIcon, val replayOnTap: Boolean = false) {
    constructor(label: String, iconName: String, replayOnTap: Boolean = false) :
        this(label, MorphIcons.of(iconName), replayOnTap)
}

/**
 * The bottom bar, as Google Clock draws it on the owner's Pixel (measured frame by frame, 120 Hz; numbers in references/google-motion.md):
 *  - 64 dp of bar plus the gesture inset; a 56 x 32 dp pill 6 dp from the top; 24 dp Material Symbols Outlined icon; an 11 sp label;
 *  - on the tap the ink of both tabs (icon fill, icon and label colour) changes in one frame; no haptic;
 *  - the new pill first appears about 26 ms after the ink changes, then grows to 56 dp;
 *    the old pill fades in about 40 ms, narrowing only a tenth; pills never slide;
 *  - the platform ripple (with its sparkle) spreads in the full 56 x 32 pill shape, over the pill as it grows; no grey underlay;
 *  - a few icons then make one calm move of their own ([MorphIcons]); interruptible, no jumps when tabs are switched quickly.
 * [floating] draws the same bar as a floating pill instead of a full-width bar.
 */
@Composable
fun FamilyNavBar(items: List<NavItem>, selected: Int, onSelect: (Int) -> Unit, floating: Boolean = false) {
    val cs = MaterialTheme.colorScheme
    val tabs: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().selectableGroup().heightIn(min = 64.dp).height(IntrinsicSize.Min), horizontalArrangement = Arrangement.SpaceEvenly) {
            items.forEachIndexed { i, item -> NavTab(item, selected == i, { onSelect(i) }, Modifier.weight(1f)) }
        }
    }
    if (floating) Surface(shape = RoundedCornerShape(36.dp), color = cs.surfaceContainerHigh, shadowElevation = 4.dp,
        modifier = Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)) { tabs() }
    else Surface(color = cs.surfaceContainer) { Column { tabs(); Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars)) } }
}

@Composable
private fun NavTab(item: NavItem, selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val cs = MaterialTheme.colorScheme
    // No haptic on a tab change: Google's bars give none.
    val clickNow by rememberUpdatedState(onClick)
    val still = decorationOff
    val press = remember { MutableInteractionSource() }
    var reselect by remember(item.icon) { androidx.compose.runtime.mutableIntStateOf(0) }
    // The pill's width (0 = the icon's own width, 1 = 56 dp) and its opacity, each on its own clock.
    val width = remember { Animatable(if (selected) 1f else 0f) }
    val alpha = remember { Animatable(if (selected) 1f else 0f) }
    var widthVelocity by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    var previous by remember { mutableStateOf(selected) }
    LaunchedEffect(selected, still) {
        val changed = previous != selected
        previous = selected
        if (still) { width.snapTo(if (selected) 1f else 0f); alpha.snapTo(if (selected) 1f else 0f); return@LaunchedEffect }
        if (!changed) return@LaunchedEffect
        if (selected) {
            // Clock section 8: select the ink immediately, then reveal the new capsule.
            val fresh = alpha.value <= 0f
            if (fresh) {
                widthVelocity = 0f
                width.snapTo(0f)
            }
            launch { alpha.animateTo(1f, FamilyMotion.pillReveal(fresh)) }
            if (fresh) delay(FamilyMotion.pillEnterDelay)
            width.animateTo(1f, FamilyMotion.pillSpring, initialVelocity = widthVelocity) { widthVelocity = velocity }
        } else {
            // The old pill keeps its width for about 20 ms (6 ms here plus the effect's own frame), then fades in about 40 ms, narrowing only a tenth.
            if (width.value < 1f && widthVelocity != 0f) launch {
                width.animateTo(width.value * .9f, FamilyMotion.pillSpring, initialVelocity = widthVelocity) { widthVelocity = velocity }
            }
            delay(FamilyMotion.pillExitDelay)
            alpha.animateTo(0f, tween(FamilyMotion.pillFade, easing = LinearEasing))
            width.snapTo(0f)
        }
    }
    LocalMotionProbe.current?.observe("tab:" + item.label) {
        val a = alpha.value
        mapOf("selected" to if (selected) 1 else 0, "opacity" to a, "springVelocity" to widthVelocity,
            "widthDp" to pillWidth(56f, width.value, a, selected))
    }
    // The ink of the chosen tab changes in the first frame; only the pill and the icon take time.
    val ink = if (selected) cs.onSecondaryContainer else cs.onSurfaceVariant
    Column(modifier.fillMaxHeight().semantics { this.selected = selected }
        .clickable(interactionSource = press, indication = null, role = Role.Tab) {
            if (selected && item.replayOnTap) reselect++
            clickNow()
        }.padding(top = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Top) {
        // The platform's own ripple (with its sparkle on Android 12 and later), clipped to the full 56 x 32 pill even while the pill is still
        // growing, as on Clock; there is no grey underlay before the choice.
        Box(Modifier.size(width = 56.dp, height = 32.dp).clip(RoundedCornerShape(16.dp)).indication(press, if (still) null else ripple(color = cs.onSurface)),
            contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(width = 56.dp, height = 32.dp)) {
                val a = alpha.value
                if (a > 0.001f) {
                    val w = pillWidth(size.width, width.value, a, selected)
                    // Clock scales the full pill along X. Its intermediate corner radii are elliptical.
                    val ry = size.height / 2f
                    val rx = ry * (w / size.width)
                    drawRoundRect(cs.secondaryContainer.copy(alpha = a),
                        topLeft = Offset((size.width - w) / 2f, 0f), size = Size(w, size.height),
                        cornerRadius = CornerRadius(rx, ry))
                }
            }
            // The icon fills at once; a few then make one calm move of their own (see MorphIcons).
            MorphSymbol(item.icon, selected, size = 24.dp, color = ink, replay = reselect)
        }
        // Measured on Clock: the pill 6 dp from the bar's top, the label's baseline 52.3 dp from it.
        Spacer(Modifier.height(2.7.dp))
        Text(item.label, style = navLabel(), color = ink, maxLines = 2,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
}

/*
 * The bar's label, fitted to Clock's five labels in the owner's recording (3 px per dp): Google Sans Flex at 11 sp, weight about 450,
 * optical size 11, a hair of tracking (0.17 sp). Material's labelMedium (12 sp, 0.5 sp tracking) drew every label about 13 % wider.
 */
private val navLabelFamily by lazy {
    androidx.compose.ui.text.font.FontFamily(androidx.compose.ui.text.font.Font(R.font.google_sans_flex, weight = androidx.compose.ui.text.font.FontWeight(450),
        variationSettings = androidx.compose.ui.text.font.FontVariation.Settings(androidx.compose.ui.text.font.FontVariation.weight(450),
            androidx.compose.ui.text.font.FontVariation.Setting("opsz", 11f), androidx.compose.ui.text.font.FontVariation.Setting("ROND", 0f))))
}

@Composable
private fun navLabel() = MaterialTheme.typography.labelMedium.copy(fontFamily = navLabelFamily, fontWeight = androidx.compose.ui.text.font.FontWeight(450),
    fontSize = androidx.compose.ui.unit.TextUnit(11f, androidx.compose.ui.unit.TextUnitType.Sp), letterSpacing = androidx.compose.ui.unit.TextUnit(0.17f, androidx.compose.ui.unit.TextUnitType.Sp))

private fun pillWidth(canvasWidth: Float, progress: Float, alpha: Float, selected: Boolean): Float {
    val open = canvasWidth * (0.22f + 0.78f * progress.coerceIn(0f, 1.05f))
    return if (selected) open else open * (0.9f + 0.1f * alpha)
}
