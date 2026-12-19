package ua.olex.family

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h540dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LoadHostTest {
    @get:Rule val compose = createComposeRule()
    private val messages = Messages()
    private var state by mutableStateOf<Load<String>>(Load.Loading)
    private var field by mutableStateOf<Late<String>>(Late.Pending)
    private var busy by mutableStateOf(false)
    private val slots = listOf("load-skeleton", "load-content", "load-empty", "load-failed")

    private fun start() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            FamilyTheme(dark = false) {
                Column {
                    LoadHost(state, messages, Modifier.fillMaxWidth().height(280.dp),
                        skeleton = { LateText(field, "Format unavailable") { it } },
                        empty = { Text("Empty result") }) { value ->
                        Column {
                            Text(value)
                            LateText(field, "Format unavailable") { it }
                            Text("Below field", Modifier.testTag("below-field"))
                        }
                    }
                    FamilyButton("Save", {}, Modifier.testTag("action"), glyph = Glyph.CHECK, busy = busy)
                    MessageHost(messages)
                }
            }
        }
    }

    private fun visible(tag: String) = compose.onAllNodesWithTag(tag, true).fetchSemanticsNodes().isNotEmpty()
    private fun slot() = slots.single { visible(it) }
    private fun bounds(tag: String) = compose.onNodeWithTag(tag, true).fetchSemanticsNode().boundsInRoot
    private fun frame() = compose.mainClock.advanceTimeByFrame()
    private fun hasSpinner() = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo),
        useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun countText(text: String) = compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().size

    @Test fun initialLoadHasOneSlotOnEveryFrame() {
        start()
        val reserved = bounds("load-skeleton")
        repeat(4) {
            assertEquals("load-skeleton", slot())
            assertEquals(reserved, bounds(slot()))
            frame()
        }
        state = Load.Ready("Fresh")
        val origin = compose.mainClock.currentTime
        var firstContent: Long? = null
        repeat(24) {
            frame()
            val tag = slot()
            assertTrue(tag == "load-skeleton" || tag == "load-content")
            assertEquals(reserved, bounds(tag))
            if (tag == "load-content" && firstContent == null) firstContent = compose.mainClock.currentTime
        }
        assertTrue("Skeleton flashed", requireNotNull(firstContent) - origin >= FamilyMotion.minShow - 64)
        assertEquals(1,countText("Fresh"))
    }

    @Test fun cachedFirstFrameSkipsSkeleton() {
        state = Load.Ready("Cached", refreshing = true)
        start()
        repeat(8) {
            assertEquals("load-content",slot())
            assertFalse(visible("load-refreshing"))
            assertEquals(1,countText("Cached"))
            frame()
        }
    }

    @Test fun emptyOnlyAfterExplicitResult() {
        start()
        repeat(18) { assertEquals("load-skeleton",slot()); frame() }
        state = Load.Empty
        repeat(4) { frame(); assertTrue(slot() in listOf("load-skeleton","load-empty")) }
        assertEquals("load-empty",slot())
    }

    @Test fun refreshKeepsContentAndIndicatorDwell() {
        state=Load.Ready("Cached")
        start()
        val box=bounds("load-content")
        state=Load.Ready("Cached", refreshing=true)
        val origin=compose.mainClock.currentTime
        var first:Long?=null
        var end:Long?=null
        repeat(42) {
            frame()
            val now=compose.mainClock.currentTime
            assertEquals("load-content",slot())
            assertEquals(box,bounds(slot()))
            if (visible("load-refreshing") && first==null) {
                assertTrue(now-origin >= FamilyMotion.showAfter)
                first=now
                state=Load.Ready("Updated")
            } else if (!visible("load-refreshing") && first!=null && end==null) end=now
        }
        assertTrue(requireNotNull(end)-requireNotNull(first)>=FamilyMotion.minShow)
        assertEquals(1,countText("Updated"))
    }

    @Test fun retryIsTheOnlyFailedAction() {
        var retries=0
        state=Load.Failed("Offline") { retries++ }
        start()
        assertEquals("load-failed",slot())
        compose.onNodeWithText("Retry").performClick()
        assertEquals(1,retries)
        val actions=compose.onAllNodes(hasAnyAncestor(hasTestTag("load-failed")) and hasClickAction()).fetchSemanticsNodes()
        assertEquals(1,actions.size)
    }

    @Test fun refreshErrorKeepsDataAndShowsMessage() {
        state=Load.Ready("Cached")
        start()
        frame()
        state=Load.Failed("Refresh failed") {}
        repeat(14) { frame(); assertEquals("load-content",slot()); assertEquals(1,countText("Cached")) }
        assertEquals(1,countText("Refresh failed"))
    }

    @Test fun lateFieldNeverMovesItsSibling() {
        field=Late.Unavailable
        start()
        assertEquals("load-skeleton",slot())
        assertEquals(0,countText("Format unavailable"))
        field=Late.Pending
        state=Load.Ready("Track")
        repeat(22) { frame() }
        val below=bounds("below-field")
        for (value in listOf(Late.Known("FLAC"), Late.Unavailable, Late.Pending)) {
            field=value
            frame()
            assertEquals(below,bounds("below-field"))
            assertEquals(if (value==Late.Unavailable) 1 else 0,countText("Format unavailable"))
        }
    }

    @Test fun quickActionKeepsIconAndSize() {
        start()
        val box=bounds("action")
        busy=true
        repeat(5) { frame(); assertFalse(hasSpinner()); assertEquals(box,bounds("action")) }
        busy=false
        repeat(14) { frame(); assertFalse(hasSpinner()); assertEquals(box,bounds("action")) }
    }

    @Test fun slowActionKeepsOneIconSlot() {
        state=Load.Ready("Ready")
        start()
        val box=bounds("action")
        busy=true
        val origin=compose.mainClock.currentTime
        var first:Long?=null
        var end:Long?=null
        repeat(40) {
            frame()
            assertEquals(box,bounds("action"))
            val now=compose.mainClock.currentTime
            if (hasSpinner() && first==null) {
                assertTrue(now-origin>=FamilyMotion.showAfter)
                first=now
                busy=false
            } else if (!hasSpinner() && first!=null && end==null) end=now
        }
        assertTrue(requireNotNull(end)-requireNotNull(first)>=FamilyMotion.minShow)
    }
}
