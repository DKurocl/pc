package ua.olex.family

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import kotlinx.coroutines.launch
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ScrollCostTest {
    @get:Rule val ui = createComposeRule()
    @Test fun retainedRowsAndBar() {
        val counts = mutableMapOf<Int,Int>()
        var bars = 0
        lateinit var scroll: () -> Unit
        lateinit var list: LazyListState
        ui.setContent {
            FamilyTheme {
                list = rememberLazyListState()
                val scope = rememberCoroutineScope()
                scroll = { scope.launch { list.scrollBy(12f) } }
                Column {
                    LazyColumn(Modifier.weight(1f),state=list) {
                        items(200,key={ it },contentType={ "row" }) { i ->
                            SideEffect { counts[i] = counts.getOrDefault(i,0)+1 }
                            FamilyRow(RowPlace.Alone,"Entry $i",null)
                        }
                    }
                    CountedBar { bars++ }
                }
            }
        }
        ui.waitForIdle()
        val before = counts.toMap()
        check(before.isNotEmpty())
        val start = bars
        ui.runOnIdle { scroll() }
        ui.waitForIdle()
        ui.runOnIdle {
            check(list.firstVisibleItemScrollOffset > 0)
            val changes = before.map { (i,value) -> counts.getValue(i)-value }.sum()
            println("measured retained row recompositions=$changes bar recompositions=${bars-start}")
            check(changes==0 && bars==start)
        }
    }
    @Composable private fun CountedBar(commit:()->Unit) {
        SideEffect(commit)
        FamilyNavBar(remember { listOf(NavItem("Home","home"),NavItem("Recent","history")) },0,{})
    }
}
