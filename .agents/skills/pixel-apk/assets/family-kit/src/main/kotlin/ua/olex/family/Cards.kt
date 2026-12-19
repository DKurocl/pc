package ua.olex.family

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * The one big card at the top of a page: what the page is about right now, in a container tone, corner 28 dp.
 * Everything else on the page is rows and [StatTile]s under it. Never a saturated slab: pass a container colour of the scheme.
 */
@Composable
fun HeroCard(modifier: Modifier = Modifier, container: Color = MaterialTheme.colorScheme.primaryContainer, content: @Composable ColumnScope.() -> Unit) {
    // When the state changes the card changes tone, it does not jump.
    val paper by androidx.compose.animation.animateColorAsState(container, if (decorationOff) androidx.compose.animation.core.snap() else MaterialTheme.motionScheme.defaultEffectsSpec(), label = "Hero tone")
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(UiTokens.outerCorner), color = paper) {
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

/**
 * One measured fact: a small grey label over a value in a card tone. Tiles sit two to a row, 2 dp apart, like rows.
 * [rolling] makes the digits roll when the value changes (a live reading). [alert] turns the tile to the error container (a value to act on, always with words in [value] as well, never colour alone).
 */
@Composable
fun StatTile(label: String, value: String, modifier: Modifier = Modifier, alert: Boolean = false, rolling: Boolean = false, shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(UiTokens.innerCorner)) {
    val cs = MaterialTheme.colorScheme
    Surface(modifier.semantics(mergeDescendants = true) {}, shape = shape, color = if (alert) cs.errorContainer else Surfaces.card) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = if (alert) cs.onErrorContainer else cs.onSurfaceVariant)
            val ink = if (alert) cs.onErrorContainer else cs.onSurface
            if (rolling) RollingNumber(value, MaterialTheme.typography.titleLarge, color = ink, tabular = true)
            else Text(value, style = MaterialTheme.typography.titleLarge, color = ink)
        }
    }
}

/**
 * Labelled readings in a grid of [StatTile]s, two to a row, 2 dp apart like rows: the corners that face the outside of the grid are the group's
 * 28 dp, every corner that faces another tile is 4 dp, and a lone tile in the last row spans the width. Tiles of a row share one height, so a
 * long value at a large font size grows its neighbour instead of leaving a ragged row. [alert] names the label of the one tile to turn to the
 * error container; [rolling] makes every value roll its digits (a live reading).
 */
@Composable
fun StatGrid(facts: List<Pair<String, String>>, modifier: Modifier = Modifier, alert: String? = null, rolling: Boolean = false) {
    if (facts.isEmpty()) return
    val gap = UiTokens.rowGap
    val rows = facts.chunked(2)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
        rows.forEachIndexed { r, pair ->
            val top = if (r == 0) UiTokens.outerCorner else UiTokens.innerCorner
            val bottom = if (r == rows.lastIndex) UiTokens.outerCorner else UiTokens.innerCorner
            Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(gap)) {
                pair.forEachIndexed { c, (label, value) ->
                    val left = c == 0
                    val right = c == 1 || pair.size == 1
                    val shape = RoundedCornerShape(
                        topStart = if (left) top else UiTokens.innerCorner,
                        topEnd = if (right) top else UiTokens.innerCorner,
                        bottomEnd = if (right) bottom else UiTokens.innerCorner,
                        bottomStart = if (left) bottom else UiTokens.innerCorner,
                    )
                    StatTile(label, value, Modifier.weight(1f).fillMaxSize(), alert = label == alert, rolling = rolling, shape = shape)
                }
            }
        }
    }
}

/** The same grid from pairs written inline: `StatGrid("Average" to "42 lx", "Peak" to "380 lx")`. */
@Composable
fun StatGrid(vararg facts: Pair<String, String>, modifier: Modifier = Modifier, alert: String? = null, rolling: Boolean = false) =
    StatGrid(facts.toList(), modifier, alert, rolling)
