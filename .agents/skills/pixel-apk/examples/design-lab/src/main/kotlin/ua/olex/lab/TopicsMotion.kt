@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package ua.olex.lab

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import ua.olex.family.Glyph
import ua.olex.family.RollingNumber
import ua.olex.family.Surfaces
import ua.olex.family.Symbol
import ua.olex.family.rememberHaptics

/** A block that moves between two places on a spring, so the spring can be felt. */
@Composable
private fun SpringBox(spec: FiniteAnimationSpec<Dp>) {
    var right by remember { mutableStateOf(false) }
    val x by animateDpAsState(if (right) 200.dp else 0.dp, spec, label = "x") // family-allow: MOT-3 The list experiment demonstrates how a resizing parent moves its content.
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.fillMaxWidth().height(56.dp)) { Box(Modifier.offset(x = x).size(56.dp).clip(RoundedCornerShape(16.dp)).let { it }.androidxClipBg(MaterialTheme.colorScheme.primary)) }
        ua.olex.family.FamilyButton("Move", { right = !right }, kind = ua.olex.family.ButtonKind.TONAL)
    }
}

private fun slide(forward: Boolean): ContentTransform {
    val dir = if (forward) 1 else -1
    return (slideInHorizontally(tween(300)) { 30 * dir } + fadeIn(tween(210, 90))) togetherWith (slideOutHorizontally(tween(300)) { -30 * dir } + fadeOut(tween(90))) // family-allow: MOT-1 Design Lab compares alternate motion specifications interactively.
}

@Composable
private fun TransitionDemo(kind: Int) {
    var page by remember { mutableIntStateOf(0) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        AnimatedContent(page, transitionSpec = { // family-allow: MOT-2 This comparator deliberately shows the alternative transition beside the reference.
            when (kind) {
                0 -> slide(targetState > initialState)
                1 -> (fadeIn(tween(210, 90)) + scaleIn(tween(210, 90), initialScale = 0.92f)) togetherWith fadeOut(tween(90)) // family-allow: MOT-1 Design Lab compares alternate motion specifications interactively.
                2 -> fadeIn(tween(200)) togetherWith fadeOut(tween(200)) // family-allow: MOT-1 Design Lab compares alternate motion specifications interactively.
                else -> (fadeIn(spring(stiffness = 500f)) + scaleIn(spring(dampingRatio = 0.6f, stiffness = 400f), initialScale = 0.6f)) togetherWith (fadeOut(spring(stiffness = 800f)) + scaleOut(targetScale = 0.9f)) // family-allow: MOT-1 Design Lab compares alternate motion specifications interactively.
            }
        }, label = "page") { p ->
            Surface(shape = RoundedCornerShape(24.dp), color = listOf(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.secondaryContainer)[p % 3], modifier = Modifier.fillMaxWidth().height(96.dp)) {
                Box(contentAlignment = Alignment.Center) { Text("Page ${p + 1}", style = MaterialTheme.typography.headlineSmall) } }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { ua.olex.family.FamilyButton("Back", { page-- }, kind = ua.olex.family.ButtonKind.TONAL); ua.olex.family.FamilyButton("Forward", { page++ }, kind = ua.olex.family.ButtonKind.PRIMARY) }
    }
}

@Composable
private fun ListDemo(spec: Int) {
    var items by remember { mutableStateOf(listOf(1, 2, 3)) }
    var next by remember { mutableIntStateOf(4) }
    Column(Modifier.animateContentSize(if (spec == 0) spring(dampingRatio = 0.8f, stiffness = 400f) else if (spec == 1) tween(250) else spring(dampingRatio = 1f, stiffness = 1500f)), verticalArrangement = Arrangement.spacedBy(6.dp)) { // family-allow: MOT-1 Design Lab compares alternate motion specifications interactively. // family-allow: MOT-3 The list experiment demonstrates how a resizing parent moves its content.
        items.forEach { n -> Surface(shape = RoundedCornerShape(16.dp), color = Surfaces.card, onClick = { items = items - n }, modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) { Text("Song $n", Modifier.weight(1f)); Symbol(Glyph.CLOSE) } } }
        ua.olex.family.FamilyButton("Add", { items = items + next; next++ }, kind = ua.olex.family.ButtonKind.TONAL)
    }
}

fun motionTopics(): List<Topic> = listOf(
    Topic("spring.spatial", "Motion", "How does something move to a new place?", listOf(
        Variant("Expressive fast spatial") { _ -> val m = MaterialTheme.motionScheme; SpringBox(m.fastSpatialSpec()) },
        Variant("Expressive default spatial") { _ -> val m = MaterialTheme.motionScheme; SpringBox(m.defaultSpatialSpec()) },
        Variant("Standard (no overshoot)") { _ -> SpringBox(spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 700f)) }, // family-allow: MOT-1 Design Lab compares alternate motion specifications interactively.
        Variant("Tuned spring", listOf(Tune("Damping", 0.2f, 1f, 0.6f, ""), Tune("Stiffness", 100f, 2000f, 500f, ""))) { v -> SpringBox(spring(v["Damping"], v["Stiffness"])) }, // family-allow: MOT-1 Design Lab compares alternate motion specifications interactively.
        Variant("Timed 300 ms ease") { _ -> SpringBox(tween(300)) }, // family-allow: MOT-1 Design Lab compares alternate motion specifications interactively.
    )),
    Topic("transition", "Motion", "Moving between two pages", listOf(
        Variant("Shared axis (slide 30 + fade)") { _ -> TransitionDemo(0) },
        Variant("Fade through with scale") { _ -> TransitionDemo(1) },
        Variant("Plain cross-fade") { _ -> TransitionDemo(2) },
        Variant("Springy pop") { _ -> TransitionDemo(3) },
    )),
    Topic("list.motion", "Motion", "Adding and removing items in a list", listOf(
        Variant("Soft spring") { _ -> ListDemo(0) }, Variant("Timed 250 ms") { _ -> ListDemo(1) }, Variant("Stiff, instant-feeling") { _ -> ListDemo(2) },
    )),
    Topic("press.release", "Motion", "Press and release of a card", listOf(
        Variant("In fast, out with one small overshoot") { _ -> PressDemo(0.9f, 1400f, 0.48f, 520f) },
        Variant("Flat both ways") { _ -> PressDemo(1f, 800f, 1f, 800f) },
        Variant("Deep and bouncy", listOf(Tune("Pressed scale %", 85f, 99f, 94f, "%"))) { v -> PressDemo(0.9f, 1400f, 0.3f, 400f, v["Pressed scale %"] / 100f) },
    )),
    Topic("numbers", "Motion", "Numbers that change", listOf(
        Variant("Digits roll") { _ -> var n by remember { mutableIntStateOf(1280) }; Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            RollingNumber("$n", MaterialTheme.typography.displaySmall); ua.olex.family.FamilyButton("+37", { n += 37 }, kind = ua.olex.family.ButtonKind.TONAL); ua.olex.family.FamilyButton("-411", { n -= 411 }, kind = ua.olex.family.ButtonKind.TONAL) } },
        Variant("Cross-fade") { _ -> var n by remember { mutableIntStateOf(1280) }; Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AnimatedContent(n, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "n") { Text("$it", style = MaterialTheme.typography.displaySmall) }; ua.olex.family.FamilyButton("+37", { n += 37 }, kind = ua.olex.family.ButtonKind.TONAL) } }, // family-allow: MOT-2 This comparator deliberately shows the alternative transition beside the reference.
        Variant("Jumps") { _ -> var n by remember { mutableIntStateOf(1280) }; Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("$n", style = MaterialTheme.typography.displaySmall); ua.olex.family.FamilyButton("+37", { n += 37 }, kind = ua.olex.family.ButtonKind.TONAL) } },
    )),
    Topic("press.icon", "Motion", "Icon presses (try each)", listOf(
        Variant("Press in, fill, weight") { _ ->
            var on by remember { mutableStateOf(false) }
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) { listOf(Glyph.FAVORITE_BORDER, Glyph.BOOKMARK, Glyph.STAR, Glyph.NOTIFICATIONS).forEach { g ->
                Surface(onClick = { on = !on }, shape = CircleShape, color = Surfaces.control) { Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { Symbol(g, filled = on, bold = on) } } } }
        },
        Variant("Colour change only") { _ ->
            var on by remember { mutableStateOf(false) }
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) { listOf(Glyph.FAVORITE_BORDER, Glyph.BOOKMARK, Glyph.STAR, Glyph.NOTIFICATIONS).forEach { g ->
                Surface(onClick = { on = !on }, shape = CircleShape, color = Surfaces.control) { Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { Symbol(g, color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant) } } } }
        },
    )),
)

@Composable
private fun PressDemo(pressedScale: Float, inStiff: Float, outDamping: Float, outStiff: Float, depth: Float = 0.94f) {
    var down by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (down) depth else 1f, if (down) spring(pressedScale.coerceIn(0.3f, 1f), inStiff) else spring(outDamping, outStiff), label = "p") // family-allow: MOT-1 Design Lab compares alternate motion specifications interactively.
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth().height(96.dp).androidxScale(scale).pointerDown { down = it }) {
        Box(contentAlignment = Alignment.Center) { Text("Press and hold, then let go") } }
}
