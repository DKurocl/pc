package ua.olex.pc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ScenesTest {
    private val every = listOf(
        Step.Wake, Step.SignIn, Step.Power(PowerAction.SLEEP), Step.Power(PowerAction.LOCK), Step.Volume(40), Step.Mute(true),
        Step.Media(MediaAction.NEXT), Step.Screen(false), Step.NightLight(true), Step.Hdr(false), Step.Refresh(144),
        Step.Output("{0.0.0.00000000}.{a1}", "Speakers"), Step.Launch("a1b2c3d4e5f6", "Dota 2"), Step.Wait(30),
    )

    @Test fun scenesRoundTrip() {
        val scenes = listOf(Scene("g1", "Game night", every, at = At(19, 30, setOf(5, 6))),
            Scene("b1", "Bedtime", listOf(Step.Wait(5)), pinned = false, at = At(23, 0, emptySet()), trigger = Trigger.LEAVE),
            Scene("n1", "N", listOf(Step.Wake), trigger = Trigger.ARRIVE))
        assertEquals(scenes, Scenes.decode(Scenes.encode(scenes)))
    }

    @Test fun unknownStepsAreDroppedAndBadTextIsEmpty() {
        val text = """[{"id":"x","name":"X","steps":[{"kind":"teleport"},{"kind":"wake"},{"kind":"volume","value":250}]}]"""
        assertEquals(listOf(Scene("x", "X", listOf(Step.Wake, Step.Volume(100)))), Scenes.decode(text))
        assertEquals(emptyList<Scene>(), Scenes.decode("not json"))
        assertEquals(emptyList<Scene>(), Scenes.decode(null))
    }

    @Test fun nextTimeFollowsTheDays() {
        val zone = java.time.ZoneId.of("Europe/Kyiv")
        // Friday 2026-12-18 20:00.
        val fri = java.time.ZonedDateTime.of(2026, 12, 18, 20, 0, 0, 0, zone)
        assertEquals(java.time.ZonedDateTime.of(2026, 12, 19, 7, 30, 0, 0, zone), At(7, 30, emptySet()).next(fri))
        assertEquals(java.time.ZonedDateTime.of(2026, 12, 21, 7, 30, 0, 0, zone), At(7, 30, (1..5).toSet()).next(fri))
        assertEquals(java.time.ZonedDateTime.of(2026, 12, 18, 21, 0, 0, 0, zone), At(21, 0, setOf(5)).next(fri))
        // The same minute is the next week, not now.
        assertEquals(java.time.ZonedDateTime.of(2026, 12, 25, 20, 0, 0, 0, zone), At(20, 0, setOf(5)).next(fri))
        assertEquals("Weekdays", At(7, 0, (1..5).toSet()).days())
        assertEquals("Mon, Wed", At(7, 0, setOf(3, 1)).days())
        assertEquals("Once", At(7, 0, emptySet()).days())
    }

    @Test fun homeAndAwayFireOnlyOnAChange() {
        val come = Scene("c", "Come", listOf(Step.Wake), trigger = Trigger.ARRIVE)
        val go = Scene("g", "Go", listOf(Step.Power(PowerAction.SLEEP)), trigger = Trigger.LEAVE)
        val empty = Scene("e", "E", emptyList(), trigger = Trigger.ARRIVE)
        val all = listOf(come, go, empty, Scene("n", "N", listOf(Step.Wake)))
        assertEquals(listOf(come), HomeWatch.fire(false, true, all))
        assertEquals(listOf(go), HomeWatch.fire(true, false, all))
        assertEquals(emptyList<Scene>(), HomeWatch.fire(true, true, all))
        assertEquals(emptyList<Scene>(), HomeWatch.fire(null, true, all))
    }

    @Test fun tagsCarryOnlyTheSceneId() {
        assertEquals("pc-scene://run/g1", Tags.message("g1").records[0].toUri().toString())
        assertEquals("ua.olex.pc", String(Tags.message("g1").records[1].payload))
        fun tag(uri: String) = Tags.id(android.content.Intent(android.nfc.NfcAdapter.ACTION_NDEF_DISCOVERED, android.net.Uri.parse(uri)))
        assertEquals("g1", tag("pc-scene://run/g1"))
        assertEquals(null, tag("https://run/g1"))
        assertEquals(null, tag("pc-scene://run/a/b"))
        assertEquals(null, tag("pc-scene://run/a%20b"))
    }

    @Test fun summarySaysTheSteps() {
        assertEquals("No steps yet", Scene("a", "A", emptyList()).summary())
        assertEquals("Wake the PC, sign in", Scene("a", "A", listOf(Step.Wake, Step.SignIn)).summary())
        assertEquals("Wake the PC, sign in and 2 more", Scene("a", "A", listOf(Step.Wake, Step.SignIn, Step.Volume(40), Step.Wait(3))).summary())
    }

    @Test fun searchFindsByEveryWord() {
        val ui = Ui(null, Link.Asleep, atHome = true, scenes = listOf(Scene("g1", "Game night", listOf(Step.Wake))))
        val all = Search.all(ui)
        assertEquals(listOf("Game night", "Night light on", "Night light off"), Search.find("night", all).map { it.title })
        assertEquals(listOf("Night light off"), Search.find("night OFF", all).map { it.title })
        assertEquals(listOf("Mute", "Unmute"), Search.find("silence", all).map { it.title }.take(1) + Search.find("unmute", all).map { it.title })
        assertTrue(Search.find("zzz", all).isEmpty())
        assertEquals(all, Search.find("  ", all))
        assertTrue(Search.find("restart", all).first().go == Go.Run(Step.Power(PowerAction.RESTART), ask = true))
    }
}
