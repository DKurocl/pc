package ua.olex.pc

import androidx.compose.runtime.Composable

import android.graphics.Bitmap
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import java.io.File
import java.util.TimeZone
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ua.olex.family.*
import ua.olex.pc.camera.CameraRow
import ua.olex.pc.camera.State

/** Every screen and state of SPEC.md section 2, light, dark and at 200 % text, for the design gallery. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w448dp-h950dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GalleryTest {
    @get:Rule val compose = createComposeRule()

    @Before fun zone() { TimeZone.setDefault(TimeZone.getTimeZone("UTC")) }

    private fun fixture(name: String) = Json.state(File("../../protocol/fixtures/$name").readText())
    private val due = 1766180400L
    private val now = due - 25 * 60

    private val relay = RelayPaired("Xiaomi Mi A3", "192.168.31.69", 47601, "203.0.113.7:51234", null, "5c".repeat(32))
    private val paired = Paired("DESKTOP 7800X3D", "192.168.31.166", "100.101.102.103", PORT, "60cf8476588f", "192.168.31.255",
        "ab".repeat(32), "192.168.31.166", "1.0.0")
    private val code = PairCode.parse(File("../../protocol/fixtures/qr.txt").readText())!!

    /** Made-up artwork drawn by the test (two colours), not a real album cover. */
    private val art: ImageBitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).also { b ->
        for (y in 0 until 64) for (x in 0 until 64) b.setPixel(x, y, android.graphics.Color.rgb(40 + x * 3, 60, 120 + y * 2))
    }.asImageBitmap()

    private fun capture(screen: String, variant: String) {
        compose.mainClock.advanceTimeBy(1000)
        compose.waitForIdle()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        val folder = File("build/reports/ui-previews").apply { mkdirs() }
        try {
            folder.resolve("$screen-$variant.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            // Release the native allocation as soon as this capture has its own PNG.
            bitmap.recycle()
        }
    }

    private fun gallery(variant: String, dark: Boolean, scale: Float) {
        val online = fixture("state.json")
        var filesPreview by mutableStateOf<(@Composable () -> Unit)?>(null)
        var ui by mutableStateOf(Ui(null, Link.Checking, atHome = true))
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale)) {
                FamilyTheme(dark = dark) {
                    Surface(Modifier.fillMaxSize(), color = Surfaces.page) { filesPreview?.invoke() ?: PcApp(ui, Actions.None, Messages(), now = { now }) }
                }
            }
        }
        val listing = FileListing.parse(File("../../protocol/fixtures/files.json").readText())
        val downloads = PcFolder("downloads", "Downloads", "newest")
        fun filesShot(name: String, folder: PcFolder, file: PcItem? = null) {
            val shown = if (folder == filesHome) listing.copy(items = listOf(
                listing.items.last().copy(name = "C:\\", modified = 0), listing.items.first())) else listing
            filesPreview = { FilesContent(folder, Fetch.Ready(shown), file, false, null, null, {}, {}) }
            capture(name, variant)
        }
        val roll = FileListing.parse(File("../../protocol/fixtures/files-camera-roll.json").readText())
        filesPreview = { FilesContent(cameraRoll, Fetch.Ready(roll), null, false, null, null, {}, {}) }
        capture("files-camera-roll", variant)
        filesPreview = { FilesContent(cameraRoll, Fetch.Ready(roll), roll.items.single(), false, null, null, {}, {}) }
        capture("files-camera-photo", variant)
        filesShot("files-drives", filesHome)
        filesShot("files-downloads", downloads)
        filesShot("files-open", downloads, listing.items.first())
        filesShot("files-video", downloads, listing.items[1])
        filesPreview = null
        capture("not-paired", variant)
        ui = ui.copy(pending = code)
        capture("pair-confirm", variant)
        ui = ui.copy(pairing = false, pairError = "Open Pair a phone on the PC")
        capture("pair-error", variant)
        ui = Ui(paired, Link.Checking, atHome = true)
        capture("checking", variant)
        ui = ui.copy(link = Link.Asleep)
        capture("asleep-home", variant)
        ui = ui.copy(waking = 12)
        capture("waking", variant)
        ui = ui.copy(waking = null, atHome = false)
        capture("asleep-away", variant)
        ui = ui.copy(relay = relay)
        capture("asleep-away-relay", variant)
        ui = ui.copy(link = Link.AwayUp)
        capture("awake-away", variant)
        ui = ui.copy(link = Link.Online(online, Via.RELAY, relay.away().first().route()), relay = relay.copy(ready = true))
        capture("online-relay", variant)
        ui = ui.copy(link = Link.Asleep, relay = null)
        ui = ui.copy(link = Link.Refused)
        capture("not-paired-any-more", variant)
        // Online: Wake not set up, a timer running, two media sessions with artwork.
        ui = Ui(paired, Link.Online(online, Via.HOME, "192.168.31.166"), atHome = true, art = mapOf("3f2a9c1d" to art))
        capture("online", variant)
        tab("Control")
        capture("control", variant)
        compose.onNodeWithContentDescription("Next").scrolled()
        capture("online-sound-media", variant)
        compose.onNodeWithText("Google Chrome").performClick()
        compose.onNodeWithContentDescription("Next").scrolled()
        capture("online-other-session", variant)
        tab("Screen")
        compose.onNodeWithText("Night light").scrolled()
        capture("online-display", variant)
        ui = ui.copy(link = Link.Online(online.copy(version = WALLPAPER_AGENT), Via.HOME, "192.168.31.166"))
        compose.onNodeWithText("Wallpaper").scrolled().performClick()
        capture("wallpaper", variant)
        ui = ui.copy(link = Link.Online(online.copy(version = "1.15.0"), Via.HOME, "192.168.31.166"))
        capture("wallpaper-update", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        ui = ui.copy(link = Link.Online(online, Via.HOME, "192.168.31.166"))
        val beforeMirror = ui.link
        ui = ui.copy(link = Link.Online(online.copy(version = MIRROR_AGENT), Via.HOME, "192.168.31.166"))
        compose.onNodeWithText("Mirror").scrolled().performClick()
        capture("mirror-loading", variant)
        // A synthetic note card. The gallery never reads or stores a real desktop image.
        val card = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888).also { bitmap ->
            val canvas = android.graphics.Canvas(bitmap)
            val pen = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            canvas.drawColor(0xffdce6fc.toInt())
            pen.color = 0xfffdfcff.toInt()
            canvas.drawRoundRect(76f, 48f, 564f, 312f, 16f, 16f, pen)
            pen.color = 0xff254380.toInt()
            pen.textSize = 36f
            canvas.drawText("Meeting notes", 118f, 148f, pen)
            pen.textSize = 26f
            canvas.drawText("Friday at 14:00", 118f, 205f, pen)
        }.asImageBitmap()
        val windows = MirrorWire.windows(File("../../protocol/fixtures/mirror-windows.json").readText())
        ui = ui.copy(mirror = MirrorView(frame = Fetch.Ready(card), windows = windows))
        capture("mirror", variant)
        ui = ui.copy(mirror = ui.mirror.copy(recording = true))
        capture("mirror-recording", variant)
        ui = ui.copy(mirror = ui.mirror.copy(recording = false))
        compose.onNodeWithText("Notes").scrolled().performClick()
        ui = ui.copy(mirror = ui.mirror.copy(source = windows.first().id))
        capture("mirror-window", variant)
        ui = ui.copy(mirror = ui.mirror.copy(text = Fetch.Ready("Meeting notes\nFriday at 14:00")))
        compose.onNodeWithText("Text from the screenshot").scrolled()
        capture("mirror-ocr", variant)
        ui = ui.copy(mirror = MirrorView(frame = Fetch.Failed("Restore the window on the PC.")))
        compose.onNodeWithText("Mirror paused").scrolled()
        capture("mirror-paused", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        ui = ui.copy(link = beforeMirror, mirror = MirrorView())
        val ddcLink = Link.Online(online.copy(version = MONITOR_AGENT), Via.HOME, "192.168.31.166")
        ui = ui.copy(link = ddcLink)
        compose.onNodeWithText("Monitors").scrolled().performClick()
        capture("monitor-loading", variant)
        ui = ui.copy(monitors = Fetch.Failed("Turn on DDC/CI in the monitor menu."))
        capture("monitor-retry", variant)
        val ddc = monitorsFrom(File("../../protocol/fixtures/monitor-ddc.json").readText())
        ui = ui.copy(monitors = Fetch.Ready(ddc))
        capture("monitors", variant)
        compose.onNodeWithText("Sleep this display").scrolled()
        capture("monitor-sleep", variant)
        compose.onNodeWithText("Video input").scrolled().performClick()
        capture("monitor-input", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        ui = ui.copy(monitors = Fetch.Ready(listOf(ddc.first().copy(brightness = null, contrast = null, input = null, inputs = emptyList()))))
        capture("monitor-limited", variant)
        ui = ui.copy(link = Link.Online(online.copy(version = "1.15.0"), Via.HOME, "192.168.31.166"), monitors = Fetch.Off)
        capture("monitor-update", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        ui = ui.copy(link = Link.Online(online, Via.HOME, "192.168.31.166"))
        ui = ui.copy(link = Link.Online(online.copy(version = NIGHT_AGENT), Via.HOME, "192.168.31.166"))
        compose.onNodeWithText("Night light schedule").scrolled().performClick()
        capture("night-schedule", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        val color = DisplayColor.parse(File("../../protocol/fixtures/display-color.json").readText())
        ui = ui.copy(link = Link.Online(online.copy(version = COLOR_AGENT), Via.HOME, "192.168.31.166"), color = Fetch.Ready(color))
        compose.onNodeWithText("Color and sync").scrolled().performClick()
        capture("color", variant)
        ui = ui.copy(color = Fetch.Ready(color.copy(current = null, profiles = emptyList())))
        capture("color-default", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        ui = ui.copy(color = Fetch.Off)
        val displayModes = DisplayModes.parse(File("../../protocol/fixtures/display-modes.json").readText())
        ui = ui.copy(link = Link.Online(online.copy(version = MODES_AGENT), Via.HOME, "192.168.31.166"), modes = Fetch.Ready(displayModes))
        compose.onNodeWithText("Display modes").scrolled().performClick()
        capture("display-modes", variant)
        compose.onNodeWithText("1920 x 1080").scrolled()
        capture("display-resolutions", variant)
        ui = ui.copy(modes = Fetch.Ready(displayModes.copy(resolution = Resolution(1920, 1080), trial = ModeTrial("a43b78186a006080", 20000))))
        capture("display-preview", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        ui = ui.copy(modes = Fetch.Off, link = Link.Online(online, Via.HOME, "192.168.31.166"))
        // A monitor without HDR, the screen in standby, night light in a format the agent does not know.
        val limited = online.copy(display = online.display!!.copy(screenOn = false, hdr = null, nightLight = null))
        ui = ui.copy(link = Link.Online(limited, Via.HOME, "192.168.31.166"))
        compose.onNodeWithText("Refresh rate").scrolled()
        capture("display-limited", variant)
        compose.onNodeWithText("Refresh rate").performClick()
        capture("refresh-rate", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        ui = ui.copy(link = Link.Online(online, Via.HOME, "192.168.31.166"))
        // Through Tailscale, Wake ready, no timer, nothing playing.
        val quiet = online.copy(wake = online.wake.copy(ready = true, missing = emptyList()), timer = null,
            media = Media(emptyList(), null), addresses = online.addresses.copy(tailscale = "100.101.102.103"))
        ui = ui.copy(link = Link.Online(quiet, Via.TAILSCALE, "100.101.102.103"))
        tab("Home")
        capture("online-tailscale-quiet", variant)
        tab("Control")
        compose.onNodeWithText("Nothing playing").scrolled()
        capture("nothing-playing", variant)
        // At the Windows sign-in screen: no sound or media, Lock needs someone signed in.
        ui = ui.copy(link = Link.Online(fixture("state-asleep-helper.json").copy(timer = null), Via.HOME, "192.168.31.166"))
        tab("Home")
        capture("signed-out", variant)
        tab("Screen")
        capture("screen-signed-out", variant)
        tab("Home")
        // Signing in from the phone (SPEC.md 1.13): the tile shows on the sign-in screen, with and without a password.
        val atSignIn = fixture("state-asleep-helper.json").copy(timer = null)
        ui = ui.copy(link = Link.Online(atSignIn.copy(logon = Logon("dkurocl", LogonScreen.SIGN_IN, false)), Via.HOME, "192.168.31.166"))
        compose.onNodeWithText("Online at home").scrolled()
        capture("sign-in", variant)
        ui = ui.copy(signingIn = true)
        capture("signing-in", variant)
        ui = ui.copy(signingIn = false, link = Link.Online(atSignIn.copy(logon = Logon(null, LogonScreen.SIGN_IN, false)), Via.HOME, "192.168.31.166"))
        compose.onNodeWithText("Online at home").scrolled()
        capture("sign-in-no-password", variant)
        ui = ui.copy(link = Link.Online(online.copy(logon = Logon("dkurocl", LogonScreen.LOCKED, true)), Via.HOME, "192.168.31.166"))
        compose.onNodeWithText("Online at home").scrolled()
        capture("locked", variant)
        // Pages under Home.
        ui = ui.copy(link = Link.Online(quiet, Via.HOME, "192.168.31.166"))
        compose.onNodeWithText("Set a timer").scrolled().performClick()
        capture("timer-minutes", variant)
        compose.onNodeWithText("At a time").performClick()
        capture("timer-time", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        ui = ui.copy(input = InputStatus.Ready)
        tab("Control")
        compose.onNodeWithText("Touchpad").scrolled().performClick()
        capture("touchpad", variant)
        compose.onNodeWithText("Volume keys").scrolled()
        capture("touchpad-more", variant)
        ui = ui.copy(input = InputStatus.Ready, inputRefused = true)
        capture("touchpad-refused", variant)
        ui = ui.copy(input = InputStatus.Reconnecting, inputRefused = false)
        capture("touchpad-reconnecting", variant)
        ui = ui.copy(input = InputStatus.Failed("The PC stopped answering"))
        capture("touchpad-lost", variant)
        ui = ui.copy(input = InputStatus.Failed("Sign in on the PC"))
        capture("touchpad-signed-out", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        ui = ui.copy(input = InputStatus.Ready)
        compose.onNodeWithText("Keyboard").scrolled().performClick()
        capture("keyboard", variant)
        ui = ui.copy(keyboard = Json.keyboard(File("../../protocol/fixtures/keyboard.json").readText()))
        compose.onNodeWithText("Ctrl").performClick()
        compose.onNodeWithText("Layout of the app in front").scrolled()
        capture("keyboard-more", variant)
        ui = ui.copy(recording = listOf(Step.Keys(Input.CTRL, 0x4c), Step.Type("github.com"), Step.Keys(0, 0x0d)))
        compose.onNodeWithText("Save as a scene").scrolled()
        capture("keyboard-recording", variant)
        ui = ui.copy(recording = null)
        ui = ui.copy(keyboard = null)
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Shortcuts").scrolled().performClick()
        capture("hotkeys-looking", variant)
        ui = ui.copy(foreground = Json.foreground(File("../../protocol/fixtures/foreground.json").readText()),
            hotkeys = mapOf("chrome.exe" to listOf(Hotkey("Bookmarks", Input.CTRL or Input.SHIFT, 0x4f)), Hotkeys.ANY to listOf(Hotkey("Task Manager", Input.CTRL or Input.SHIFT, 0x1b))))
        capture("hotkeys", variant)
        compose.onNodeWithText("Add a shortcut").scrolled().performClick()
        capture("hotkey-add", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Remove shortcuts").scrolled().performClick()
        compose.onNodeWithText("Remove Bookmarks").scrolled()
        capture("hotkeys-removing", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Microphone").scrolled().performClick()
        capture("mic", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Night volume limit").scrolled().performClick()
        capture("night-limit", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Media sleep timer").scrolled().performClick()
        capture("media-sleep", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        val beforeListen = ui.link
        compose.onNodeWithText("Listen on the phone").scrolled().performClick()
        capture("listen-update", variant)
        ui = ui.copy(link = Link.Online(online.copy(version = AUDIO_AGENT), Via.HOME, "192.168.31.166"))
        capture("listen", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        ui = ui.copy(link = beforeListen)
        // Messages, speech, reminders and countdowns (docs/IDEAS.md 99, 100, 152, 153) need agent 1.14.0.
        val newer = Link.Online(online.copy(version = PLAY_AGENT), Via.HOME, "192.168.31.166")
        val older = ui.link
        ui = ui.copy(link = newer)
        compose.onNodeWithText("On the PC screen").scrolled().performClick()
        compose.onNode(hasSetTextAction()).performTextInput("Dinner is ready")
        compose.onNodeWithText("Call mum").scrolled()
        capture("pc-screen", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        ui = ui.copy(link = older)
        compose.onNodeWithText("Presenter").scrolled().performClick()
        capture("presenter", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Deck").scrolled().performClick()
        capture("deck", variant)
        ui = ui.copy(foreground = null, hotkeys = emptyMap())
        compose.onNodeWithContentDescription("Back").performClick()
        ui = ui.copy(input = InputStatus.Off)
        compose.onNodeWithText("Output").scrolled().performClick()
        capture("output", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("App volumes").scrolled().performClick()
        capture("apps", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        tab("Apps")
        val beforeStudio = ui
        ui = ui.copy(link = Link.Online(online.copy(version = STUDIO_AGENT), Via.HOME, "192.168.31.166"))
        for (app in StudioApp.entries) {
            val rows = studioItems(app, File("../../protocol/fixtures/studio-${app.key}.json").readText())
            ui = ui.copy(studio = mapOf(app to Fetch.Ready(rows)))
            compose.onNodeWithText(app.title).scrolled().performClick()
            capture("studio-${app.key}", variant)
            compose.onNodeWithText(rows.first().name).scrolled().performClick()
            capture("studio-${app.key}-confirm", variant)
            compose.onNodeWithText("Cancel").performClick()
            if (app == StudioApp.DISCORD) {
                ui = ui.copy(studio = mapOf(app to Fetch.Failed("Show Discord on the PC and refresh.")))
                capture("studio-error", variant)
                ui = ui.copy(link = Link.Online(online.copy(version = "1.16.0"), Via.HOME, "192.168.31.166"))
                capture("studio-update", variant)
                ui = ui.copy(link = Link.Online(online.copy(version = STUDIO_AGENT), Via.HOME, "192.168.31.166"))
            }
            compose.onNodeWithContentDescription("Back").performClick()
        }
        ui = beforeStudio
        val beforeLists = ui.link
        ui = ui.copy(link = Link.Online(online.copy(version = STARTUP_AGENT), Via.HOME, "192.168.31.166"))
        for (list in WindowsList.entries) {
            val rows = windowsItems(File("../../protocol/fixtures/${list.route}.json").readText())
            ui = ui.copy(windowsLists = mapOf(list to Fetch.Ready(rows)))
            compose.onNodeWithText(list.title).scrolled().performClick()
            capture("windows-${list.route}", variant)
            compose.onNodeWithText(rows.first { it.verb != null }.name).scrolled().performClick()
            capture("windows-${list.route}-confirm", variant)
            compose.onNodeWithText("Cancel").performClick()
            if (list == WindowsList.STARTUP) {
                ui = ui.copy(windowsLists = mapOf(list to Fetch.Failed("The PC is not answering")))
                capture("windows-startup-error", variant)
                ui = ui.copy(link = Link.Online(online.copy(version = "1.16.0"), Via.HOME, "192.168.31.166"))
                capture("windows-startup-update", variant)
                ui = ui.copy(link = Link.Online(online.copy(version = STARTUP_AGENT), Via.HOME, "192.168.31.166"))
            }
            compose.onNodeWithContentDescription("Back").performClick()
        }
        ui = ui.copy(link = beforeLists, windowsLists = emptyMap())
        val beforeWindows = ui.link
        ui = ui.copy(link = Link.Online(online.copy(version = OPEN_AGENT), Via.HOME, "192.168.31.166"))
        compose.onNodeWithText("Open on PC").scrolled().performClick()
        capture("open-now", variant)
        compose.onNodeWithText("Downloads").scrolled().performClick()
        capture("open-folder", variant)
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        val desktopList = desktopWindows(File("../../protocol/fixtures/windows.json").readText())
        ui = ui.copy(link = Link.Online(online.copy(version = WINDOWS_AGENT), Via.HOME, "192.168.31.166"),
            windows = Fetch.Ready(desktopList))
        compose.onNodeWithText("Open windows").scrolled().performClick()
        capture("windows", variant)
        compose.onNodeWithText("Meeting notes").scrolled().performClick()
        capture("window", variant)
        compose.onNodeWithText("Close window").scrolled()
        capture("window-layout", variant)
        compose.onNodeWithText("Close window").performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Playlist").scrolled().performClick()
        capture("window-minimized", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        ui = ui.copy(windows = Fetch.Ready(desktopList.copy(windows = emptyList())))
        capture("windows-empty", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        ui = ui.copy(windows = Fetch.Off, link = beforeWindows)
        compose.onNodeWithText("Edit buttons").scrolled()
        capture("online-launch", variant)
        val beforeProcesses = ui
        ui = ui.copy(link = Link.Online(online.copy(version = PROCESSES_AGENT), Via.HOME, "192.168.31.166"),
            processes = Fetch.Ready(Processes.parse(File("../../protocol/fixtures/processes.json").readText())))
        compose.onNodeWithText("Processes").scrolled().performClick()
        capture("processes", variant)
        compose.onNodeWithText("Racing.exe").scrolled().performClick()
        capture("process", variant)
        compose.onNodeWithText("Close other apps").scrolled().performClick()
        capture("process-review", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        ui = beforeProcesses
        compose.onNodeWithText("Edit buttons").scrolled()
        compose.onNodeWithText("Edit buttons").performClick()
        capture("launch-edit", variant)
        ui = ui.copy(choices = Fetch.Ready(Json.launchChoices(File("../../protocol/fixtures/launch-choices.json").readText())))
        compose.onNodeWithText("Add a button").performClick()
        capture("launch-add-program", variant)
        compose.onNodeWithText("Steam game").performClick()
        capture("launch-add-steam", variant)
        compose.onNodeWithText("Link").performClick()
        capture("launch-add-link", variant)
        ui = ui.copy(choices = Fetch.Failed("Sign in on the PC"))
        compose.onNodeWithText("Program").performClick()
        capture("launch-add-failed", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        ui = ui.copy(choices = Fetch.Off, link = Link.Online(quiet.copy(launch = emptyList(), sound = quiet.sound!!.copy(apps = emptyList())), Via.HOME, "192.168.31.166"))
        compose.onNodeWithText("Add a button").scrolled()
        capture("launch-empty", variant)
        tab("Control")
        compose.onNodeWithText("App volumes").scrolled().performClick()
        capture("apps-empty", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        ui = ui.copy(link = Link.Online(quiet, Via.HOME, "192.168.31.166"))
        tab("System")
        compose.onNodeWithText("PC info").scrolled()
        capture("online-monitoring", variant)
        val beforeRepairs = ui
        val repairReport = parseRepairReport(File("../../protocol/fixtures/repairs.json").readText())
        ui = ui.copy(link = Link.Online(online.copy(version = REPAIRS_AGENT), Via.HOME, "192.168.31.166"), repairs = Fetch.Ready(repairReport))
        compose.onNodeWithText("Windows repairs").scrolled().performClick()
        capture("repairs", variant)
        compose.onNodeWithText("Ethernet").scrolled().performClick()
        capture("repairs-adapter", variant)
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("NVIDIA Display 32.0").scrolled()
        capture("repairs-updates", variant)
        compose.onNodeWithText("NVIDIA Display 32.0").performClick()
        capture("repairs-install", variant)
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Refresh").scrolled()
        ui = ui.copy(repairs = Fetch.Ready(repairReport.copy(active = "Check Windows drive")))
        compose.onNodeWithText("In progress on the PC. You can close this page.").scrolled()
        capture("repairs-running", variant)
        ui = ui.copy(repairs = Fetch.Failed("Unlock the PC before running a repair."))
        capture("repairs-error", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        ui = beforeRepairs
        val beforeDevices = ui
        val devices = parseDevices(File("../../protocol/fixtures/devices.json").readText())
        ui = ui.copy(link = Link.Online(online.copy(version = DEVICES_AGENT), Via.HOME, "192.168.31.166"),
            devices = Fetch.Ready(devices))
        compose.onNodeWithText("PC devices").scrolled().performClick()
        capture("devices", variant)
        compose.onNodeWithText("Critical battery action").scrolled().performClick()
        capture("devices-power-confirm", variant)
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Save as PDF").scrolled().performClick()
        capture("devices-printer-confirm", variant)
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Classic Bluetooth").scrolled()
        capture("devices-inventory", variant)
        ui = ui.copy(devices = Fetch.Failed("No answer from the PC"))
        capture("devices-error", variant)
        ui = ui.copy(link = Link.Online(online.copy(version = "1.16.0"), Via.HOME, "192.168.31.166"))
        capture("devices-update", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        ui = beforeDevices
        val beforeStorage = ui
        val desk = org.json.JSONObject(File("../../protocol/fixtures/desk.json").readText())
        for ((route, label) in deskPages) {
            ui = ui.copy(link = Link.Online(online.copy(version = DESK_AGENT), Via.HOME, "192.168.31.166"), desk = Fetch.Ready(desk),
                recap = Fetch.Ready(recentEvents(0, org.json.JSONObject(File("../../protocol/fixtures/journal.json").readText()), listOf(PowerEvent(1799999999, EventKind.WAKE, By.PHONE, null)))),
                network = Fetch.Ready(org.json.JSONObject(File("../../protocol/fixtures/network.json").readText())),
                checks = Fetch.Ready(listOf("Secure connection" to null, "Performance" to null, "Monitor controls" to "No reply")),
                audit = Fetch.Ready(org.json.JSONObject(File("../../protocol/fixtures/audit.json").readText())))
            compose.onNodeWithText(label).scrolled().performClick()
            capture("desktop-$route", variant)
            if (route == "maintenance") {
                for (tool in LocalInputTool.entries) {
                    compose.onNodeWithText(tool.title).scrolled().performClick()
                    capture("input-tool-${tool.id}", variant)
                    compose.onNodeWithText("Cancel").performClick()
                }
                val waiting = org.json.JSONObject(desk.toString()).put("inputTool", "Press F8 in the PC window within 20 seconds. Esc cancels.")
                ui = ui.copy(desk = Fetch.Ready(waiting))
                compose.onNodeWithText("Check result").scrolled()
                capture("input-tools-waiting", variant)
            }
            if (route == "maintenance") {
                ui = ui.copy(desk = Fetch.Ready(org.json.JSONObject(File("../../protocol/fixtures/focus.json").readText())))
                compose.onNodeWithText("Silence notifications").scrolled()
                capture("desktop-focus", variant)
            }
            if (route == "omni") {
                val presets = org.json.JSONObject(File("../../protocol/fixtures/omni-bridge/state.json").readText())
                ui = ui.copy(desk = Fetch.Ready(org.json.JSONObject().put("omni", presets)))
                capture("omni-active", variant)
            }
            compose.onNodeWithContentDescription("Back").performClick()
        }
        ui = beforeStorage
        for ((label, route) in listOf("Storage cleanup" to "cleanup", "Daily backup" to "backup")) {
            ui = ui.copy(link = Link.Online(online.copy(version = STORAGE_AGENT), Via.HOME, "192.168.31.166"),
                storage = Fetch.Ready(org.json.JSONObject(File("../../protocol/fixtures/$route.json").readText())))
            compose.onNodeWithText(label).scrolled().performClick()
            capture(route, variant)
            compose.onNodeWithText(if (route == "backup") "Save schedule" else "Scan large folders").scrolled()
            capture("$route-options", variant)
            compose.onNodeWithContentDescription("Back").performClick()
        }
        ui = beforeStorage
        val beforeClipboard = ui.link
        val sampleClip = ClipText.reply(File("../../protocol/fixtures/clipboard.json").readText())
        ui = ui.copy(link = Link.Online(online.copy(version = CLIPBOARD_AGENT), Via.HOME, "192.168.31.166"),
            clips = ClipView(sampleClip, 1, history = listOf("Weekend plans", "Meeting notes")))
        compose.onNodeWithText("Clipboard").scrolled().performClick()
        capture("clipboard", variant)
        compose.onNodeWithText("Clear history").scrolled()
        capture("clipboard-history", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        ui = ui.copy(link = beforeClipboard, clips = ClipView())
        compose.onNodeWithText("PC info").scrolled()
        ui = ui.copy(info = Fetch.Ready(Json.info(File("../../protocol/fixtures/info.json").readText())))
        compose.onNodeWithText("PC info").performClick()
        capture("pc-info", variant)
        ui = ui.copy(info = Fetch.Failed("The PC is not answering"))
        capture("pc-info-failed", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        ui = ui.copy(info = Fetch.Off, link = Link.Online(quiet.copy(monitor = null), Via.HOME, "192.168.31.166"))
        compose.onNodeWithText("PC info").scrolled()
        capture("monitoring-starting", variant)
        ui = ui.copy(link = Link.Online(quiet, Via.HOME, "192.168.31.166"))
        compose.onNodeWithContentDescription("Settings").performClick()
        capture("settings", variant)
        ui = ui.copy(lockMedia = true)
        compose.onNodeWithText("PC media on the lock screen").scrolled()
        compose.onNodeWithText("Camera for the PC").scrolled()
        capture("settings-camera", variant)
        compose.onNodeWithText("Pixel Watch controls").scrolled()
        capture("settings-watch", variant)
        compose.onNodeWithText("Android Auto audio").scrolled()
        capture("settings-auto", variant)
        compose.onNodeWithText("PC media on the lock screen").scrolled()
        capture("settings-phone", variant)
        compose.onNodeWithText("Transfer settings").scrolled().performClick()
        capture("settings-transfer", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        ui = ui.copy(lockMedia = false)
        ui = ui.copy(relay = relay)
        compose.onNodeWithText("Forget the relay").scrolled()
        capture("settings-relay", variant)
        ui = ui.copy(relay = relay.copy(ready = true))
        capture("settings-relay-ready", variant)
        compose.onNodeWithText("Wake another device").scrolled().performClick()
        capture("wake-other", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Address from outside").scrolled().performClick()
        capture("settings-relay-address", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        ui = ui.copy(relay = null)
        compose.onNodeWithText("Remove the password").scrolled()
        capture("settings-sign-in", variant)
        compose.onNodeWithText("Windows password").scrolled().performClick()
        capture("settings-windows-password", variant)
        ui = ui.copy(logonSave = Fetch.Failed("Windows did not take this password"))
        capture("settings-windows-password-wrong", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        ui = ui.copy(logonSave = Fetch.Off, link = Link.Online(quiet.copy(logon = Logon(null, null, false)), Via.HOME, "192.168.31.166"))
        compose.onNodeWithText("Sign in after a restart or Wake").scrolled()
        capture("settings-sign-in-not-stored", variant)
        ui = ui.copy(link = Link.Online(quiet, Via.HOME, "192.168.31.166"))
        compose.onNodeWithText("Licences").scrolled().performClick()
        compose.onNodeWithText("Google Sans Flex").performClick()
        capture("licences", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Unpair").scrolled().performClick()
        capture("unpair-confirm", variant)
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        // Scenes (docs/IDEAS.md 69, 77) and action search (75).
        val gameNight = Scene("g1", "Game night", listOf(Step.Wake, Step.SignIn, Step.Volume(40), Step.Launch("a1b2c3d4e5f6", "Dota 2")))
        val bed = Scene("b1", "Bedtime", listOf(Step.Media(MediaAction.PLAY_PAUSE), Step.Wait(30), Step.Power(PowerAction.SLEEP)), pinned = false,
            at = At(23, 30, (1..7).toSet()))
        ui = ui.copy(scenes = listOf(gameNight, bed))
        tab("Home")
        compose.onNodeWithText("All scenes").scrolled()
        capture("home-scenes", variant)
        ui = ui.copy(sceneRun = SceneRun("g1", 1))
        capture("home-scene-running", variant)
        ui = ui.copy(sceneRun = null)
        compose.onNodeWithText("All scenes").performClick()
        capture("scenes", variant)
        compose.onNodeWithText("Game night").performClick()
        capture("scene-edit", variant)
        compose.onNodeWithText("Add a step").scrolled().performClick()
        capture("scene-step", variant)
        compose.onNodeWithText("Start Dota 2").scrolled()
        capture("scene-step-launch", variant)
        compose.onNodeWithText("Volume").scrolled().performClick()
        capture("scene-step-volume", variant)
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Press keys").scrolled().performClick()
        compose.onNodeWithText("Shift").performClick()
        compose.onNodeWithContentDescription("A letter or digit").performTextInput("t")
        capture("scene-step-keys", variant)
        // The step list's scaffold stays in the tree under the keys page for a moment; the newest Back is the keys page's.
        compose.onAllNodesWithContentDescription("Back").onLast().performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("3. Volume 40 %").scrolled().performClick()
        capture("scene-step-menu", variant)
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Schedule").scrolled().performClick()
        capture("scene-schedule-off", variant)
        compose.onNodeWithText("Run by itself").performClick()
        capture("scene-schedule", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Home and away").scrolled().performClick()
        capture("scene-when", variant)
        compose.onNodeWithText("When I come home").performClick()
        compose.onNodeWithText("Weekdays at 07:30").scrolled()
        capture("scene-edit-scheduled", variant)
        compose.onNodeWithText("Write to an NFC tag").scrolled().performClick()
        ui = ui.copy(tag = TagWrite.Waiting)
        capture("scene-nfc", variant)
        ui = ui.copy(tag = TagWrite.Written)
        capture("scene-nfc-written", variant)
        ui = ui.copy(tag = TagWrite.Failed("This tag is locked"))
        capture("scene-nfc-failed", variant)
        ui = ui.copy(tag = TagWrite.Off)
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Make a scene").performClick()
        capture("scene-new", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Make an alarm").performClick()
        compose.onNodeWithText("5. Raise the volume to 40 % over 120 s").scrolled()
        capture("scene-alarm", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithContentDescription("Search").performClick()
        capture("search", variant)
        compose.onNode(hasSetTextAction()).performTextInput("night")
        capture("search-night", variant)
        compose.onNode(hasSetTextAction()).performTextInput("zzz")
        capture("search-nothing", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        ui = ui.copy(scenes = emptyList())
        tab("Home")
        compose.onNodeWithText("Shut down").scrolled().performClick()
        capture("shutdown-confirm", variant)
        compose.onNodeWithText("Cancel").performClick()
        // More power (M11a): keep awake, the plan, sign out, UEFI.
        compose.onNodeWithText("Kept awake until 20:33").scrolled()
        capture("online-awake", variant)
        compose.onNodeWithText("More").scrolled().performClick()
        capture("power", variant)
        compose.onNodeWithText("Restart into UEFI").scrolled()
        capture("power-restoration", variant)
        compose.onNodeWithText("Sign out").scrolled().performClick()
        capture("power-sign-out", variant)
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Balanced").scrolled().performClick()
        capture("power-plan", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        // The schedule and the watch for quiet (M11b).
        compose.onNodeWithText("Schedule").scrolled().performClick()
        capture("power-schedule", variant)
        compose.onNodeWithText("Sleep at 23:30").performClick()
        capture("power-rule", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("When it goes quiet").scrolled().performClick()
        capture("power-quiet-watching", variant)
        ui = ui.copy(link = Link.Online(online.copy(power = online.power.copy(quiet = null)), Via.HOME, "192.168.31.166"))
        capture("power-quiet", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        ui = ui.copy(link = Link.Online(online, Via.HOME, "192.168.31.166"))
        // Power history (M11c).
        compose.onNodeWithText("Power history").scrolled().performClick()
        capture("power-history-reading", variant)
        ui = ui.copy(history = Fetch.Ready(Json.history(File("../../protocol/fixtures/power-history.json").readText())))
        capture("power-history", variant)
        compose.onNodeWithText("Devices that can wake it").performClick()
        capture("power-wake", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        tab("Control")
        compose.onNodeWithText("Mute").scrolled().assertIsOff()
    }

    /** Picks a tab in the bottom bar. */
    private fun tab(label: String) {
        compose.onNode(hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick()
        compose.mainClock.advanceTimeBy(1500)
        compose.waitForIdle()
    }

    private fun scan(variant: String, dark: Boolean, scale: Float) {
        var refused by mutableStateOf(false)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale)) {
                FamilyTheme(dark = dark) { ScanPage(camera = false, refused = refused, back = {}) {} }
            }
        }
        capture("scan", variant)
        refused = true
        capture("scan-refused", variant)
    }

    private fun journal(variant: String, dark: Boolean, scale: Float) {
        val events = windowsReport(WindowsReport.JOURNAL, File("../../protocol/fixtures/journal.json").readText())
        val updates = windowsReport(WindowsReport.UPDATES, File("../../protocol/fixtures/updates.json").readText())
        val text = ClipText.reply(File("../../protocol/fixtures/clipboard.json").readText())
        var screen by mutableStateOf("journal")
        val state = fixture("state.json").copy(version = REPORTS_AGENT)
        val ui = Ui(paired, Link.Online(state, Via.HOME, "192.168.31.166"), atHome = true, clips = ClipView(text))
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale)) {
                FamilyTheme(dark = dark) {
                    Surface(Modifier.fillMaxSize(), color = Surfaces.page) {
                        when (screen) {
                            "journal" -> WindowsReportContent(WindowsReport.JOURNAL, Fetch.Ready(events), {}, {})
                            "updates" -> WindowsReportContent(WindowsReport.UPDATES, Fetch.Ready(updates), {}, {})
                            else -> ClipboardPage(ui, Actions.None, {})
                        }
                    }
                }
            }
        }
        capture("event-log", variant)
        compose.onNodeWithText("System").scrolled().performClick()
        compose.onNodeWithText("Windows had to retry a disk operation").scrolled()
        capture("event-log-system", variant)
        screen = "updates"
        compose.onNodeWithText("Restart now").scrolled()
        capture("restart-required", variant)
        compose.onNodeWithText("Restart now").performClick()
        capture("restart-confirm", variant)
        compose.onNodeWithText("Cancel").performClick()
        screen = "clipboard"
        compose.onNodeWithText("Translate with").scrolled()
        capture("translate", variant)
    }

    @Test fun journalLight() = journal("light", false, 1f)
    @Test fun journalDark() = journal("dark", true, 1f)
    @Test fun journalLargeLight() = journal("light-200", false, 2f)
    @Test fun journalLargeDark() = journal("dark-200", true, 2f)


    private fun reports(variant: String, dark: Boolean, scale: Float) {
        val activity = windowsReport(WindowsReport.PRIVACY, File("../../protocol/fixtures/privacy.json").readText())
        val updates = windowsReport(WindowsReport.UPDATES, File("../../protocol/fixtures/updates.json").readText())
        var screen by mutableStateOf(WindowsReport.PRIVACY)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale)) {
                FamilyTheme(dark = dark) {
                    Surface(Modifier.fillMaxSize(), color = Surfaces.page) {
                        val value = if (screen == WindowsReport.PRIVACY) activity else updates
                        WindowsReportContent(screen, Fetch.Ready(value), {}, {})
                    }
                }
            }
        }
        capture("privacy", variant)
        screen = WindowsReport.UPDATES
        capture("windows-updates", variant)
        compose.onNodeWithText("Audio driver").scrolled()
        capture("windows-update-history", variant)
    }

    @Test fun reportsLight() = reports("light", false, 1f)
    @Test fun reportsDark() = reports("dark", true, 1f)
    @Test fun reportsLargeLight() = reports("light-200", false, 2f)
    @Test fun reportsLargeDark() = reports("dark-200", true, 2f)


    private fun health(variant: String, dark: Boolean, scale: Float) {
        val report = healthReport(File("../../protocol/fixtures/health.json").readText())
        val base = fixture("state.json")
        val m = checkNotNull(base.monitor)
        val state = base.copy(version = HEALTH_AGENT, monitor = m.copy(gpu = m.gpu?.copy(fan = 64, milliwatts = 162000, throttled = false)))
        val ui = Ui(paired, Link.Online(state, Via.HOME, "192.168.31.166"), atHome = true, health = Fetch.Ready(report))
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale)) {
                FamilyTheme(dark = dark) {
                    Surface(Modifier.fillMaxSize(), color = Surfaces.page) {
                        HealthPage(ui, Actions.None, {})
                    }
                }
            }
        }
        capture("health", variant)
        compose.onNodeWithText("Last day").scrolled().performClick()
        capture("health-day", variant)
        compose.onNodeWithText("Live sensors").scrolled()
        compose.onNodeWithText("GPU temperature").scrolled()
        capture("health-sensors", variant)
        compose.onNodeWithText("Last shutdown or restart").scrolled()
        capture("health-disks", variant)
    }

    @Test fun healthLight() = health("light", false, 1f)
    @Test fun healthDark() = health("dark", true, 1f)
    @Test fun healthLargeLight() = health("light-200", false, 2f)
    @Test fun healthLargeDark() = health("dark-200", true, 2f)


    private fun camera(variant: String, dark: Boolean, scale: Float) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale)) {
                FamilyTheme(dark = dark) {
                    Surface(Modifier.fillMaxSize(), color = Surfaces.page) {
                        PageScaffold("Settings", {}) {
                            // Every state of the one row, in the order the owner can meet them.
                            FamilyGroup("Phone", listOf(
                                { CameraRow(it, false, true, true, State.Off) {} },
                                { CameraRow(it, true, false, true, State.Off) {} },
                                { CameraRow(it, true, true, true, State.Ready) {} },
                                { CameraRow(it, true, true, true, State.Watched("Telephoto")) {} },
                                { CameraRow(it, true, true, true, State.Failed("The network did not let PC wait for Omni. Switch it off and on.")) {} },
                                { CameraRow(it, true, true, false, State.Off) {} },
                            ))
                        }
                    }
                }
            }
        }
        capture("settings-camera-states", variant)
    }

    @Test fun cameraLight() = camera("light", false, 1f)
    @Test fun cameraDark() = camera("dark", true, 1f)
    @Test fun cameraLargeLight() = camera("light-200", false, 2f)
    @Test fun cameraLargeDark() = camera("dark-200", true, 2f)

    private fun wallpaper(variant: String, dark: Boolean, scale: Float) {
        val photo = WallpaperPhoto(byteArrayOf(), art, 64, 64)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale)) {
                FamilyTheme(dark = dark) {
                    Surface(Modifier.fillMaxSize(), color = Surfaces.page) {
                        WallpaperContent(photo, false, null, true, {}, {}, {})
                    }
                }
            }
        }
        capture("wallpaper-selected", variant)
    }

    @Test fun wallpaperLight() = wallpaper("light", false, 1f)
    @Test fun wallpaperDark() = wallpaper("dark", true, 1f)
    @Test fun wallpaperLargeLight() = wallpaper("light-200", false, 2f)
    @Test fun wallpaperLargeDark() = wallpaper("dark-200", true, 2f)

    private fun games(variant: String, dark: Boolean, scale: Float) {
        val library = SteamLibrary.parse(File("../../protocol/fixtures/games.json").readText())
        val state = fixture("state.json").copy(version = GAMES_AGENT)
        val tools = GameTools.parse(File("../../protocol/fixtures/game-tools.json").readText())
        val sample = FrameSample.parse(File("../../protocol/fixtures/game-tools-frames.json").readText())
        var showTools by mutableStateOf(false)
        var selected by mutableStateOf<String?>(null)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale)) {
                FamilyTheme(dark = dark) {
                    Surface(Modifier.fillMaxSize(), color = Surfaces.page) {
                        if (showTools) GameToolsContent(tools, sample, true, state.monitor?.gpu, false, null, {}, {})
                        else GamesContent(state, library, selected, GameProfile.current(state).copy(hz = 120, micMuted = true, discordMute = true),
                            false, false, null, { selected = null }) { if (it is GamesAction.Pick) selected = it.id }
                    }
                }
            }
        }
        capture("games", variant)
        compose.onNodeWithText("Skyline Rally").scrolled().performClick()
        capture("game-profile", variant)
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Downloads").scrolled().performClick()
        capture("game-downloads", variant)
        compose.onNodeWithText("Time").scrolled().performClick()
        capture("game-time", variant)
        showTools = true
        capture("game-tools", variant)
        compose.onNodeWithText("Commands").scrolled().performClick()
        capture("game-commands", variant)
        compose.onNodeWithText("Set up my desk").scrolled().performClick()
        capture("game-command-confirm", variant)
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Stats").scrolled().performClick()
        capture("game-stats", variant)
        compose.onNodeWithText("Reset graphics driver").scrolled().performClick()
        capture("game-reset-confirm", variant)
    }

    @Test fun gamesLight() = games("light", false, 1f)
    @Test fun gamesDark() = games("dark", true, 1f)
    @Test fun gamesLargeLight() = games("light-200", false, 2f)
    @Test fun gamesLargeDark() = games("dark-200", true, 2f)

    @Test fun light() = gallery("light", false, 1f)
    @Test fun dark() = gallery("dark", true, 1f)
    @Test fun largeLight() = gallery("light-200", false, 2f)
    @Test fun largeDark() = gallery("dark-200", true, 2f)
    @Test fun scanLight() = scan("light", false, 1f)
    @Test fun scanDark() = scan("dark", true, 1f)
    @Test fun scanLargeLight() = scan("light-200", false, 2f)
    @Test fun scanLargeDark() = scan("dark-200", true, 2f)
}

/** Brings a row into view on the scrolling page; a node already on screen in a page that does not scroll is left as it is. */
private fun androidx.compose.ui.test.SemanticsNodeInteraction.scrolled() =
    apply { runCatching { performScrollTo() } }
