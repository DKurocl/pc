package ua.olex.pc

import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StudioTest {
    private fun fixture(name: String) = File("../../protocol/fixtures/$name.json").readText()

    @Test fun confirmedChangesMatchEachApp() {
        for (app in StudioApp.entries) {
            val data = studioItems(app, fixture("studio-${app.key}"))
            val request = JSONObject(fixture("studio-${app.key}-action"))
            assertEquals(request.toString(), JSONObject(data.first().confirmed()).toString())
        }
    }

    @Test fun ignoresActionsFromOtherAppsAndTheCurrentScene() {
        val discord = studioItems(StudioApp.DISCORD, fixture("studio-obs"))
        assertTrue(discord.all { it.action == null })
        val obs = studioItems(StudioApp.OBS, fixture("studio-obs"))
        val selected = obs.single { it.detail == "Selected" }
        assertTrue(runCatching { selected.confirmed() }.isFailure)
        assertEquals(StudioAction.SCENE, obs.first { it.name == "Desktop" }.action)
        val transfer = studioItems(StudioApp.QBT, fixture("studio-qbt")).first()
        assertTrue(transfer.detail.contains("54%"))
        assertTrue(transfer.detail.contains("/s down"))
    }

    @Test fun versionAndSessionRequired() {
        val pc = Json.state(fixture("state")).copy(version = STUDIO_AGENT)
        assertNull(studioIssue(pc))
        assertNotNull(studioIssue(pc.copy(version = "1.16.0")))
        assertNotNull(studioIssue(pc.copy(signedIn = false)))
        assertNotNull(studioIssue(null))
    }
}
