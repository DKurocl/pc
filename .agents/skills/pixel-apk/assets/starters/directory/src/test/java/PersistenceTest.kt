package @PACKAGE@

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h850dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PersistenceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun savedNameSurvivesActivityRecreation() {
        compose.onNodeWithText("Desk speaker").performClick()
        compose.onNodeWithText("Rename").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("Studio monitor")
        compose.onNodeWithText("Save").performClick()
        compose.onAllNodesWithText("Studio monitor").assertCountEquals(2)
        val prefs = compose.activity.getSharedPreferences("device-labels", Context.MODE_PRIVATE)
        check(prefs.getString("desk", null) == "Studio monitor")
        compose.activityRule.scenario.recreate()
        compose.onAllNodesWithText("Studio monitor").assertCountEquals(2)
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText("Studio monitor").assertIsDisplayed()
    }
}
