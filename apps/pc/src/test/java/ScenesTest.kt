package ua.olex.pc

import java.io.File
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
        Step.Keys(Input.CTRL or Input.SHIFT, 0x54), Step.Type("привіт\n"), Step.MicMute(true),
        Step.Message("Dinner is ready"), Step.Say("Вечеря готова"), Step.Rise(40, 120), Step.Media(MediaAction.PLAY),
    )

    @Test fun anAlarmClimbsAndRemindersRead() {
        assertEquals(listOf(5, 7, 40), listOf(riseAt(5, 40, 120, 0), riseAt(5, 40, 120, 8), riseAt(5, 40, 120, 130)))
        assertEquals(60, riseAt(80, 40, 120, 60))
        val alarm = alarmScene()
        assertEquals(At(7, 0, setOf(1, 2, 3, 4, 5)), alarm.at)
        assertEquals(listOf(Step.Wake, Step.SignIn, Step.Volume(5), Step.Media(MediaAction.PLAY), Step.Rise(40, 120)), alarm.steps)
        assertEquals("raise the volume to 40 % over 120 s", Step.Rise(40, 120).label())
        assertEquals("say \"Вечеря готова\"", Step.Say("Вечеря готова").label())
        assertEquals(null, Step.of(org.json.JSONObject("{\"kind\":\"say\",\"text\":\"  \"}")))
        val zone = java.time.ZoneId.systemDefault()
        val evening = java.time.ZonedDateTime.of(2026, 12, 20, 18, 0, 0, 0, zone).toEpochSecond()
        assertEquals(evening + 1800, nextTime(18, 30, evening))
        assertEquals(evening + 86_400 - 3600, nextTime(17, 0, evening))
        assertEquals("Countdown to 18:10, in 10 min", reminderLine(Reminder("a", "Food", evening + 600, true), evening))
        assertEquals("At 20:30, in 2 h 30 min", reminderLine(Reminder("b", "Call", evening + 9000, false), evening))
    }

    @Test fun keysAndTextReadAsTheyPress() {
        assertEquals("press Ctrl+Shift+T", Step.Keys(Input.CTRL or Input.SHIFT, 0x54).label())
        assertEquals("press Alt+F4", Step.Keys(Input.ALT, 0x73).label())
        assertEquals("type \"github.com\"", Step.Type("github.com").label())
        assertEquals(null, Step.of(org.json.JSONObject("{\"kind\":\"keys\",\"mods\":0,\"vk\":0}")))
        val own = mapOf("chrome.exe" to listOf(Hotkey("Bookmarks", Input.CTRL, 0x4f)), Hotkeys.ANY to listOf(Hotkey("Snip", Input.WIN or Input.SHIFT, 0x53)))
        assertEquals(own, Hotkeys.decode(Hotkeys.encode(own)))
        assertEquals("Browser", Hotkeys.builtIn("msedge.exe")?.first)
        assertEquals(null, Hotkeys.builtIn("notepad.exe"))
        assertEquals(File("../../protocol/fixtures/input-once.json").readText().replace(Regex("\\s"), ""),
            Json.inputOnce(listOf(Input.Key(Input.CTRL, 0x4c), Input.Text("github.com\n"))).replace("\\n", "\\n").replace(Regex("\\s"), ""))
    }

    @Test fun recordingTurnsInputIntoSteps() {
        var r = emptyList<Step>()
        for (i in listOf(Input.Key(Input.CTRL, 0x4c), Input.Text("gi"), Input.Text("x"), Input.Key(0, PcKey.BACKSPACE.vk), Input.Text("thub"),
            Input.Move(3, 4), Input.Key(0, PcKey.ENTER.vk))) r = recordInto(r, i)
        assertEquals(listOf(Step.Keys(Input.CTRL, 0x4c), Step.Type("github"), Step.Keys(0, PcKey.ENTER.vk)), r)
        assertEquals(emptyList<Step>(), recordInto(listOf(Step.Type("a")), Input.Key(0, PcKey.BACKSPACE.vk)))
        assertEquals(MAX_RECORDED, (1..MAX_RECORDED + 5).fold(emptyList<Step>()) { acc, _ -> recordInto(acc, Input.Key(0, 0x70)) }.size)
    }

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
        assertEquals(listOf("Game night", "Night volume limit", "Night light schedule", "Night light on", "Night light off"), Search.find("night", all).map { it.title })
        assertEquals(listOf("Night light off"), Search.find("night OFF", all).map { it.title })
        assertEquals(listOf("Mute", "Unmute"), Search.find("silence", all).map { it.title }.take(1) + Search.find("unmute", all).map { it.title })
        assertTrue(Search.find("zzz", all).isEmpty())
        assertEquals(all, Search.find("  ", all))
        assertTrue(Search.find("restart", all).first().go == Go.Run(Step.Power(PowerAction.RESTART), ask = true))
    }
}
