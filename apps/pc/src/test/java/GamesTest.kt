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
class GamesTest {
    private fun fixture(key: String) = File("../../protocol/fixtures/$key.json").readText()
    private val data get() = SteamLibrary.parse(fixture("games"))

    @Test fun playtimeProgressAndActiveAppTime() {
        val library = data
        assertEquals("22 h 5 min", library.filtered("sky", false).single().playtime)
        val download = library.filtered("", true).single()
        assertNull(download.playtime)
        assertEquals(60, download.percent)
        assertEquals(50, download.copy(downloaded = download.total, staged = download.stageTotal / 2).percent)
        assertEquals(3542L, library.seconds["skyline.exe"])
        assertEquals(JSONObject(fixture("game-time")).toString(), gameTime(true))
    }

    @Test fun completionRequiresAnEarlierObservation() {
        val before = data
        assertTrue(before.completed(JSONObject()).isEmpty())
        assertTrue(before.completed(before.builds()).isEmpty())
        val after = before.copy(games = before.games.map { it.copy(ready = true, build = it.build + 1) })
        assertEquals(listOf("100", "202"), after.completed(before.builds()).map { it.id })
        assertTrue(after.completed(after.builds()).isEmpty())
    }

    @Test fun savesAndAppliesOnlyAvailableProfileChanges() {
        val state = Json.state(fixture("state")).copy(version = GAMES_AGENT)
        assertNotNull(gamesIssue(state.copy(version = "1.16.0")))
        assertNotNull(gamesIssue(state.copy(logon = state.logon.copy(screen = LogonScreen.LOCKED))))
        assertNull(gamesIssue(state))
        val current = GameProfile.current(state)
        assertEquals(current, GameProfile.parse(current.json().toString()))
        assertNull(current.changes(state))
        assertEquals(GameProfile(120, null, null, true), current.copy(hz = 120, micMuted = true).changes(state))
        assertNotNull(current.copy(output = "missing").issue(state))
        assertNotNull(current.copy(hz = 999).issue(state))
        assertEquals(JSONObject(fixture("game-launch")).toString(),
            gameLaunch("100", GameProfile(144, true, "headset", true)))
        assertFalse(JSONObject(gameLaunch("100", null)).has("profile"))
    }
}
