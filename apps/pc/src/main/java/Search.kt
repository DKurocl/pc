package ua.olex.pc

import ua.olex.family.Glyph

/** What a search result does when tapped. */
sealed interface Go {
    /** Runs one step, as a scene of one; [ask] first for what closes apps. */
    data class Run(val step: Step, val ask: Boolean = false) : Go
    data class RunScene(val scene: Scene) : Go
    data class Open(val page: String) : Go
}

/** One thing the app can do, as action search (docs/IDEAS.md 75) lists it. */
data class Found(val title: String, val detail: String?, val glyph: Glyph, val go: Go, val words: String = "")

/** Every action and page, found by words: each word typed must appear in the title, the detail or the extra words. */
object Search {
    fun all(ui: Ui): List<Found> {
        val state = (ui.link as? Link.Online)?.state
        val out = ArrayList<Found>()
        out += Found("Clipboard", "Copy text between the PC and phone", Glyph.CONTENT_PASTE, Go.Open("clipboard"),
            "share history selection read aloud speech paste translate translation")
        for (s in ui.scenes) out += Found(s.name, s.summary(), Glyph.AUTO_AWESOME, Go.RunScene(s), "scene")
        out += Found("Wake the PC", null, Glyph.POWER_SETTINGS_NEW, Go.Run(Step.Wake), "power on start boot")
        out += Found(if (state?.logon?.screen == LogonScreen.LOCKED) "Unlock" else "Sign in", "With the stored Windows password", Glyph.VPN_KEY,
            Go.Run(Step.SignIn), "sign in log in logon unlock windows password")
        out += Found("Sleep", null, Glyph.BEDTIME, Go.Run(Step.Power(PowerAction.SLEEP)), "power suspend")
        out += Found("Restart", null, Glyph.REFRESH, Go.Run(Step.Power(PowerAction.RESTART), ask = true), "power reboot")
        out += Found("Shut down", null, Glyph.POWER_SETTINGS_NEW, Go.Run(Step.Power(PowerAction.SHUTDOWN), ask = true), "power off turn off")
        out += Found("Lock", null, Glyph.LOCK, Go.Run(Step.Power(PowerAction.LOCK)), "power lock screen")
        out += Found("Sign out", null, Glyph.PERSON, Go.Run(Step.Power(PowerAction.SIGN_OUT), ask = true), "log off logout session")
        out += Found("Switch user", null, Glyph.GROUP, Go.Run(Step.Power(PowerAction.SWITCH_USER)), "account session")
        out += Found("Restart into UEFI", "The BIOS settings", Glyph.MEMORY, Go.Run(Step.Power(PowerAction.FIRMWARE), ask = true), "bios firmware setup")
        out += Found("Keep awake", "No sleep for a while", Glyph.SUNNY, Go.Open("power"), "power sleep stay awake caffeine")
        out += Found("Power schedule", "Sleep or shut down at set times", Glyph.SCHEDULE, Go.Open("power-schedule"), "weekly weekday timer bedtime")
        out += Found("When it goes quiet", "After downloads, work or when nobody uses it", Glyph.BEDTIME, Go.Open("power-quiet"),
            "smart off download finished render asleep idle fall asleep")
        out += Found("Shortcuts", "For the app in front", Glyph.ADS_CLICK, Go.Open("hotkeys"), "hotkeys keys panel app macro deck")
        out += Found("Deck", "Scenes and shortcuts as big buttons", Glyph.APPS, Go.Open("deck"), "deck stream grid buttons macro")
        out += Found("Listen on the phone", "Play the PC's audio here", Glyph.HEADPHONES, Go.Open("listen"), "sound audio headphones stream listen")
        out += Found("Microphone", "Mute, level and which one", Glyph.MIC, Go.Open("mic"), "microphone mic mute input")
        out += Found("Night volume limit", "Keep the PC quiet at night", Glyph.BEDTIME, Go.Open("night-limit"), "night volume limit quiet")
        out += Found("On the PC screen", "A message, speech, a reminder or a countdown on the PC", Glyph.TEXT_SNIPPET, Go.Open("pc-screen"),
            "message say speak tts voice remind reminder countdown timer food notify")
        out += Found("Make an alarm", "Wake the PC with music at a time", Glyph.SUNNY, Go.Open("scenes"), "alarm wake up morning music clock")
        out += Found("Media sleep timer", "Pause what plays after a while", Glyph.TIMER, Go.Open("media-sleep"), "sleep timer media pause fall asleep")
        out += Found("Presenter", "Turn slides from the phone", Glyph.ARROW_FORWARD, Go.Open("presenter"), "presenter slides clicker powerpoint show")
        out += Found("Power history", "What woke it, what keeps it awake", Glyph.HISTORY, Go.Open("power-history"),
            "wake reason woke sleep blockers requests event log uptime")
        out += Found("Power plan", state?.power?.let { p -> p.plans.firstOrNull { it.id == p.plan }?.name }, Glyph.SPEED, Go.Open("plan"),
            "power balanced performance saver")
        out += Found("Timer", "Sleep, shut down or restart later", Glyph.TIMER, Go.Open("timer"), "schedule later")
        out += Found("Mute", null, Glyph.VOLUME_OFF, Go.Run(Step.Mute(true)), "sound volume audio silence")
        out += Found("Unmute", null, Glyph.VOLUME_UP, Go.Run(Step.Mute(false)), "sound volume audio")
        out += Found("Play or pause", null, Glyph.PLAY_ARROW, Go.Run(Step.Media(MediaAction.PLAY_PAUSE)), "media music video resume")
        out += Found("Next track", null, Glyph.SKIP_NEXT, Go.Run(Step.Media(MediaAction.NEXT)), "media music skip song")
        out += Found("Previous track", null, Glyph.SKIP_PREVIOUS, Go.Run(Step.Media(MediaAction.PREVIOUS)), "media music back song")
        out += Found("Output", "Speakers or headphones", Glyph.SPEAKER, Go.Open("output"), "sound audio device headphones speakers")
        out += Found("App volumes", "Volume for each app", Glyph.EQUALIZER, Go.Open("apps"), "sound mixer audio")
        out += Found("Monitors", "Brightness, contrast, video input and sleep", Glyph.TV, Go.Open("monitors"),
            "screen display ddc/ci hdmi displayport standby")
        out += Found("Wallpaper", "Choose a photo from this phone", Glyph.IMAGE, Go.Open("wallpaper"),
            "picture desktop background screen display")
        out += Found("Screen off", null, Glyph.TV, Go.Run(Step.Screen(false)), "display monitor standby")
        out += Found("Mirror", "View a screen or window, click and save screenshots", Glyph.TV, Go.Open("mirror"),
            "display monitor screenshot tap picture text read OCR")
        out += Found("Screen on", null, Glyph.TV, Go.Run(Step.Screen(true)), "display monitor wake")
        out += Found("Night light schedule", "Set daily times on the PC", Glyph.SCHEDULE, Go.Open("night-schedule"), "night light schedule blue warm time")
        out += Found("Night light on", null, Glyph.NIGHTLIGHT, Go.Run(Step.NightLight(true)), "display warm blue light")
        out += Found("Night light off", null, Glyph.NIGHTLIGHT, Go.Run(Step.NightLight(false)), "display warm blue light")
        out += Found("HDR on", null, Glyph.HD, Go.Run(Step.Hdr(true)), "display monitor")
        out += Found("HDR off", null, Glyph.HD, Go.Run(Step.Hdr(false)), "display monitor")
        out += Found("Display modes", "Resolution, rotation, scale and projection", Glyph.TV, Go.Open("modes"),
            "monitor resolution rotation orientation portrait landscape scale project duplicate extend")
        out += Found("Color and sync", "Color profiles and NVIDIA settings", Glyph.GRAPHIC_EQ, Go.Open("color"), "display colour profile icc gsync vsync vrr")
        out += Found("Refresh rate", state?.display?.let { "${it.refresh} Hz" }, Glyph.SPEED, Go.Open("refresh"), "display monitor hz fps")
        out += Found("Touchpad", "Move, click and scroll", Glyph.MOUSE, Go.Open("touchpad"), "mouse pointer cursor")
        out += Found("Keyboard", "Type on the PC", Glyph.KEYBOARD, Go.Open("keyboard"), "type text keys")
        for (item in state?.launch.orEmpty()) out += Found("Start ${item.name}", item.kind.label, Glyph.APPS, Go.Run(Step.Launch(item.id, item.name)),
            "launch open run app game")
        out += Found("Open windows", "Switch, snap or move to another display", Glyph.GRID_VIEW, Go.Open("windows"),
            "focus restore minimize maximize close monitor layout")
        for (list in WindowsList.entries) out += Found(list.title, list.summary, list.glyph, Go.Open(list.route), when (list) {
            WindowsList.STARTUP -> "autorun startup login windows boot"
            WindowsList.SERVICES -> "windows start stop service"
            WindowsList.TASKS -> "windows task scheduler on demand"
        })
        for ((id, label) in deskPages) out += Found(label, "Desktop", Glyph.GRID_VIEW, Go.Open(id), "network cursor fans lighting battery couch remote dashboard")
        out += Found("Files", "Drives, downloads, screenshots and videos", Glyph.STORAGE, Go.Open("files"), "recent movies files camera roll webcam photo")
        out += Found("Open on PC", "Link, video, folder or Game Mode", Glyph.LANGUAGE, Go.Open("open-now"),
            "games settings documents downloads music pictures videos desktop links web browser")
        for (app in StudioApp.entries) out += Found(app.title, app.summary, app.glyph, Go.Open("studio-${app.key}"), when (app) {
            StudioApp.DISCORD -> "mute deafen disconnect call"
            StudioApp.OBS -> "record broadcast stream scenes live"
            StudioApp.QBT -> "torrent transfers seeding downloads"
        })
        out += Found("Launch buttons", "Add or remove", Glyph.EDIT, Go.Open("launch"), "launch app game link edit")
        out += Found("Scenes", "Several steps with one tap", Glyph.AUTO_AWESOME, Go.Open("scenes"), "scene routine macro automation")
        out += Found("Processes", "CPU, memory and app priority", Glyph.SPEED, Go.Open("processes"),
            "top task manager end close apps priority hung game frozen unresponsive")
        out += Found("Windows repairs", "Explorer, audio, DNS, disks and updates", Glyph.SETTINGS, Go.Open("repairs"), "network adapter restore point nvidia driver trim chkdsk ssd repair")
        out += Found("PC devices", "Bluetooth, UPS, printers and displays", Glyph.BLUETOOTH, Go.Open("devices"), "audio output microphone power battery shutdown printer queue monitor")
        out += Found("Camera and microphone", "App activity", Glyph.MIC, Go.Open("privacy"), "privacy mic camera webcam recording")
        out += Found("Event log", "Windows and app problems", Glyph.HISTORY, Go.Open("journal"), "system error crash hang blue screen stop code bsod")
        out += Found("Windows Update", "Local catalog and history", Glyph.UPDATE, Go.Open("updates"), "drivers software restart patches")
        out += Found("PC health", "Graphs, sensors, SMART and PC alerts", Glyph.SPEED, Go.Open("health"),
            "history gpu cpu ram vram speed fan power cost temperature thermal uptime drive disk errors restart")
        out += Found("Game tools", "Epic Games, GOG, commands and frame rate", Glyph.SPEED, Go.Open("game-tools"),
            "custom commands shortcuts game mode gaming fps frametime presentmon graphics gpu driver reset")
        out += Found("Games", "Steam, downloads and screen time", Glyph.PLAY_ARROW, Go.Open("games"),
            "library launch profile playtime game update progress notifications")
        for ((key, label) in deskPages) {
            val tags = when (key) {
                "network" -> "ping speed traffic loss ipv4 neighbor devices"
                "away" -> "panic lock leave mute"
                "maintenance" -> "theme pointer focus"
                "omni" -> "lighting fans battery"
                "audit" -> "log history requests"
                else -> "desktop"
            }
            out += Found(label, "Desktop", Glyph.SETTINGS, Go.Open(key), tags)
        }
        out += Found("PC info", "Processor, graphics, memory", Glyph.INFO, Go.Open("info"), "system hardware specs about")
        out += Found("Windows password", "For Sign in and Unlock", Glyph.VPN_KEY, Go.Open("logon-password"), "sign in logon")
        out += Found("Settings", null, Glyph.SETTINGS, Go.Open("settings"), "pair unpair relay")
        return out
    }

    fun find(query: String, all: List<Found>): List<Found> {
        val words = query.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return all
        return all.filter { f ->
            val text = "${f.title} ${f.detail.orEmpty()} ${f.words}".lowercase()
            words.all { text.contains(it) }
        }
    }
}
