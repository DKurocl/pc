package ua.olex.family

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BriefContractTest {
    @get:Rule val ui = createComposeRule()
    private enum class Topic { FIRST, SECOND, EXCLUDED }

    @Test fun noGeneratedProseOrUnlistedChoice() {
        val choices = listOf(Topic.FIRST, Topic.SECOND)
        assertEquals(Topic.FIRST, checkedTopic(" FIRST\n", choices))
        listOf(null, "first", "EXCLUDED", "FIRST SECOND", "SECOND at 09:00", "").forEach {
            assertNull(checkedTopic(it, choices))
        }
    }

    @Test fun onlyVisibleOptedInRequestsRunOnceAndDisabledClearsSelection() {
        var calls = 0
        val model = object : NanoEngine<Topic> {
            override suspend fun status(context: Context, download: Boolean) = error("No status or download")
            override suspend fun choose(context: Context, prompt: String, choices: Collection<Topic>): Topic {
                calls++
                return if (calls == 1) Topic.SECOND else Topic.EXCLUDED
            }
        }
        val visible = mutableStateOf(false)
        val enabled = mutableStateOf(false)
        val saving = mutableStateOf(false)
        val key = mutableStateOf("today")
        var selected: Topic? = null
        ui.setContent {
            CompositionLocalProvider(LocalPowerSave provides saving.value) {
                selected = rememberBriefTopic(key.value, "Select one", listOf(Topic.FIRST, Topic.SECOND),
                    model, enabled.value, visible.value, false)
            }
        }
        fun expect(count: Int, pick: Topic? = null) = ui.runOnIdle {
            assertEquals(count, calls)
            assertEquals(pick, selected)
        }
        expect(0)
        ui.runOnIdle { enabled.value = true }
        expect(0)
        ui.runOnIdle { saving.value = true; visible.value = true }
        expect(0)
        ui.runOnIdle { saving.value = false }
        expect(1, Topic.SECOND)
        ui.runOnIdle { visible.value = false }
        expect(1, Topic.SECOND)
        ui.runOnIdle { visible.value = true }
        expect(1, Topic.SECOND)
        ui.runOnIdle { enabled.value = false }
        expect(1)
        ui.runOnIdle { enabled.value = true; key.value = "tomorrow" }
        expect(2)
    }
}
