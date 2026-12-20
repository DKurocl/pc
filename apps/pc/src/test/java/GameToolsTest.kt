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
class GameToolsTest {
    private fun fixture(key: String) = File("../../protocol/fixtures/$key.json").readText()

    @Test fun onlyIdsAndExplicitConfirmedCommandsOnWire() {
        val tools = GameTools.parse(fixture("game-tools"))
        assertTrue(tools.presentMon)
        assertEquals("Island Sprint", tools.available(false, "sprint").single().name)
        assertEquals("GOG", tools.available(false, "neon").single().source)
        val command = tools.available(true, "").single()
        assertEquals("Set up my desk", command.name)
        assertEquals(JSONObject(fixture("game-tools-run")).toString(), GameToolAction.Run(command).body())
        assertEquals(JSONObject(fixture("game-tools-reset")).toString(), GameToolAction.Reset.body())
        assertEquals(JSONObject(fixture("game-tools-mode")).toString(), GameToolAction.GameMode(true).body())
        assertTrue(runCatching { GameTools.parse(fixture("game-tools").replace(command.id, "not-an-id")) }.isFailure)
    }

    @Test fun onlyUnlockedOnCurrentAgent() {
        val state = Json.state(fixture("state")).copy(version = GAME_TOOLS_AGENT)
        assertNull(gameToolsIssue(state))
        assertNotNull(gameToolsIssue(state.copy(version = "1.16.0")))
        assertNotNull(gameToolsIssue(state.copy(signedIn = false)))
        assertNotNull(gameToolsIssue(state.copy(logon = state.logon.copy(screen = LogonScreen.LOCKED))))
    }

    @Test fun frameIntervalsAndOptionalGpuTime() {
        val text = fixture("game-tools-frames")
        val data = FrameSample.parse(text)
        assertEquals(FrameSample("island.exe", 4, 100.0, 10.0, 13.0, 6.0), data)
        assertNull(FrameSample.parse(JSONObject(text).put("gpuMs", JSONObject.NULL).toString()).gpu)
    }

    @Test fun discordMuteIsAnOptInProfileStep() {
        val state = Json.state(fixture("state"))
        val unchanged = GameProfile.current(state)
        val saved = unchanged.copy(discordMute = true)
        assertEquals(saved, GameProfile.parse(saved.json().toString()))
        assertFalse(unchanged.json().has("discordMute"))
        assertEquals(JSONObject(fixture("game-launch-discord")).toString(), gameLaunch("100", saved.changes(state)))
    }
}
