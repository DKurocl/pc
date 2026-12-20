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
        val scenes = listOf(Scene("g1", "Game night", every), Scene("b1", "Bedtime", listOf(Step.Wait(5)), pinned = false))
        assertEquals(scenes, Scenes.decode(Scenes.encode(scenes)))
    }

    @Test fun unknownStepsAreDroppedAndBadTextIsEmpty() {
        val text = """[{"id":"x","name":"X","steps":[{"kind":"teleport"},{"kind":"wake"},{"kind":"volume","value":250}]}]"""
        assertEquals(listOf(Scene("x", "X", listOf(Step.Wake, Step.Volume(100)))), Scenes.decode(text))
        assertEquals(emptyList<Scene>(), Scenes.decode("not json"))
        assertEquals(emptyList<Scene>(), Scenes.decode(null))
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
