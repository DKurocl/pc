# App decisions

Library: com.google.zxing:core:3.5.4 | Pairing scans the QR code PC Agent shows (SPEC.md section 2) and Android has no QR decoder. The camera is the platform's Camera2; zxing decodes its frames, and R8 keeps only the QR reader.

- 2026-12-19: one root page. Not paired: Pair (scan). Paired: Home, one scrolling page with the PC's state, Wake when
  it is not up, then Power, Timer, Sound and Media; Timer, Output, Settings and Licences open under it through
  PageHost. No bottom bar: there is one destination.
- Restart and Shut down ask once and say that open apps close without saving: the agent forces them (SPEC.md 1.1),
  since nobody is at the PC to answer an app's "Save changes?".
- The phone finds the PC in this order: the address that answered last, the home address from the pairing (both
  only when one of the phone's networks, also the one under a VPN, holds the home address), DNS-SD
  (`_pcagent._tcp`, TXT `fp` matching the paired fingerprint), then the Tailscale address. While the app is open
  and the PC is asleep it looks again every 5 s; nothing runs once the app leaves the screen.
- The certificate is pinned by the SHA-256 of its DER bytes; the host name check also compares that pin, because
  the agent is reached by address and its self-signed certificate names none.
- The token is sealed with an AES-GCM key in the Android Keystore; preferences are excluded from cloud backup and
  device transfer (data_extraction_rules.xml, allowBackup false).
- Volume: while the slider moves, only the newest value is sent, one request at a time; the PC's own changes move
  the slider when the finger is off it.
- Kit additions: `SliderRow` (a number changed in place, in a group's row shape, for a live control such as a
  remote's volume) and `MediaTransport` (Previous and Next plain, a big tonal Play or Pause), in `:family`
  (`Transport.kt`), the skill's family kit and FAMILY-STYLE. They go upstream to `DKurocl/pixel-apk` only with the
  owner's word.
- The Quick Settings tile uses the launcher's own mark, cropped to its bounds (`ic_tile.xml`).

## PC Relay (M6, 2026-12-20)

- PC Relay lives in `relay/`, outside `apps/`: it is not a kit app. It runs on the owner's spare Xiaomi Mi A3
  (Android 11), so its minSdk is 30, the one exception to "newest Android only"; the kit needs 35.
- Its one screen is plain Android views (status lines, the pairing QR, two buttons), not Compose: it is looked at
  once, when pairing, and a 100 KB APK that starts at boot suits a phone that only waits.
- It speaks the agent's API shape (`/v1/pair` for a token, Bearer tokens, JSON errors) so PC's one client serves
  both. Its certificate is made in the Android Keystore and pinned by PC like the agent's.
- It holds a partial wake lock and a Wi-Fi lock for as long as it runs: it lives on a charger, and a relay that
  sleeps through a request is no relay. Lint's BatteryLife and WakelockTimeout are off for that reason only.
- Released as `relay-v<n>` next to `pc-v<n>` (not `--latest`), so each Obtainium entry sees one APK.

## Display (M5, 2026-12-20)

- Display lives in the tray helper (the user's session). The monitor is the one the desktop starts on (the owner has
  one). HDR uses Windows 11 24H2's DisplayConfig HDR calls (types 15 and 16, declared in `win/display.rs`), with no
  older path. The refresh rates are the monitor's own modes at the current resolution and depth.
- Screen off is SC_MONITORPOWER through the helper's own window; Screen on is a one-pixel pointer move there and
  back, since any input wakes a monitor in standby. The console display state notification keeps the switch true.
- Night light: the agent reads and writes only the CloudStore record shape recorded on the owner's PC
  (`protocol/fixtures/nightlight-*.hex`: off, then on and off again as Settings wrote them on 2026-12-20; decoded
  in `agent/src/nightlight.rs`). Any other shape hides the switch.
- The Refresh rate row uses the kit's SPEED symbol: the kit's symbol font has no monitor glyph, and a font change
  belongs upstream.

## Mouse and keyboard (M7, 2026-12-20)

- Input rides one TLS connection per open page: `GET /v1/input` upgraded to `pc-input` (101), then the binary frames
  of `agent/src/input.rs`. The phone writes the request by hand on a pinned SSLSocket, since HttpsURLConnection cannot
  hold a request open for writing. Queued moves and scrolls are joined on both sides, so a slow moment sends fewer,
  larger moves rather than stale ones; a ping every 20 s keeps the agent's 60 s idle limit away.
- Gestures: one finger moves (times the pointer speed, kept on the phone), a tap under 250 ms clicks, two fingers
  scroll the way the content follows them, a two-finger tap is a right click, and a press held 350 ms before moving
  drags with the left button down (a threshold haptic says so). Left and Right click buttons sit under the pad.
- Typing is diffed against the text box: what was deleted goes as Backspace, what was added as Unicode text
  (KEYEVENTF_UNICODE), so autocorrect and any language work without touching the PC's layout. Send presses Enter.
- Kit additions: `TouchpadSurface` (raw touches on a card, the hint in its middle) and `FamilyTextField`, in `:family`
  (`Touch.kt`), the skill's kit and FAMILY-STYLE. They go upstream to `DKurocl/pixel-apk` only with the owner's word.

## Per-app volume and Launch (M8, 2026-12-20)

- Apps come from the default output's audio sessions (IAudioSessionManager2), grouped by program path as the volume
  mixer groups them; the path is the app's id and its version resource's description is its name. Each live session
  is watched (IAudioSessionEvents), and new ones arrive through IAudioSessionNotification, so nothing is polled. A
  change sets every session of that program.
- The Launch list is kept by the service in `launch.json` in its data folder and travels in the state, so every
  phone shows the same buttons and a reset phone gets them back. At most 24. The picker asks the helper, since the
  Start menu and Steam belong to the signed-in user: shortcuts (.lnk, .url) under both Start menu folders, minus
  uninstallers and read-me files, and fully installed Steam games from `libraryfolders.vdf` and the app manifests
  (read by an own KeyValues parser, tested on the owner's recorded files). Steamworks Common Redistributables is not
  a game and is left out.
- Starting is ShellExecute in the helper: a shortcut only from inside a Start menu folder, a game as
  `steam://rungameid/<id>`, a link only as http or https. The service checks a button's shape when it is added and
  the helper checks it again before starting it.
- Glyphs: programs APPS, Steam games PLAY_ARROW (the kit font has no gamepad), links LANGUAGE.

## Monitoring and the tray (M9, 2026-12-20)

- Sensors are read by the service, not the helper, so monitoring also works at the sign-in screen: CPU times,
  memory, fixed disks, the hardware adapters' byte counters (Tailscale and other virtual adapters left out), uptime,
  and the GPU through NVML, NVIDIA's public library that the driver installs in System32. PLAN.md put the GPU in the
  helper; NVML answers in session 0 too, so one place reads everything. Readings run every 2 s only while at least
  one phone holds `/v1/events` open, and stop with the last one: an idle PC pays nothing. The arithmetic is tested on
  two samples recorded on the owner's PC (`sensor-samples.json`, `monitor.json`).
- Device charge comes from the battery level Windows' Bluetooth stack keeps for each device (the value its Bluetooth
  settings show), read every 30 s. That covers Bluetooth headsets, mice and gamepads. Not built: CPU temperature
  (the 7800X3D's sensor is reachable only through a kernel driver, and the board has no ACPI thermal zone), and the
  charge of 2.4 GHz devices that report it only through their maker's own HID protocol (the owner's Razer Barracuda
  X and the mouse on VID 3554); their reports are not public, and guessing them would mean sending unknown feature
  reports to the owner's devices.
- PC info (`GET /v1/info`): CPU from the registry's processor name, GPU from NVML, board from the BIOS key, installed
  memory, and Windows' name built from the build number (the registry's ProductName still says Windows 10).
- The tray's menu is the status: its first lines show the service and helper, port and home address, Wake,
  Tailscale, paired phones, phones watching now, the timer and the relay; then Copy log (short: the last 80 lines of
  each log; full: both logs with their moved-aside parts), which puts the status and the service's and helper's logs
  on the clipboard. No other window is added.
- Relay seen: the agent never talks to the relay, so the phone tells it (`PUT /v1/relay`) when the relay answered a
  pairing or a Wake, once per change, and `DELETE /v1/relay` when the relay is forgotten.
- The tray icon is the launcher's monochrome glyph drawn from its vector by signed distances at the exact tray size:
  the filled monitor with the power symbol cut out of its screen.

## Touchpad that keeps working, and pages that keep their place (2026-12-20)

- The owner saw the touchpad stop mid-session. The helper's log showed no input refused by Windows, so the stream was
  the cause: the app closed it whenever it went to the background (screen off, another app) and did not open it again
  on return, and a stream that died quietly (Wi-Fi asleep, a new address) went unnoticed because the phone only wrote.
  Now the phone asks for answers (`Pc-Input-Acks: 1`): agent 1.5.0 answers every batch it reads with one byte, 00 when
  Windows took it and 01 when Windows refused it (`protocol/fixtures/input-acks.json`). The phone pings every 3 s and
  drops a stream whose answer is 5 s late; a dropped stream is opened again by itself (at once after one that worked,
  then after 0.25 to 4 s, five tries), the stream comes back with the app, and only then does the page show why it
  failed, with Try again. A refusal shows a warning while input still flows. An older agent sends no answers; the
  phone then pings every 20 s as before.
- Coming back to a page could land at its top: Compose clamps a scroll to the content's height, and Home is short for
  a moment while the PC reconnects. The kit's `PageScaffold` now keeps the place the user scrolled to
  (`rememberKeptScroll`, saved with the page) and returns there once the content is tall enough, so every page of every
  app gets it. `NavigationTest` covers Back, the Back gesture, a page that is short for a moment and a scroll by hand.

## Relay through the router, with mutual TLS (2026-12-20)

- The owner wants Wake from away without Tailscale, through the router's public address (Mi Router 4A, a port
  forward to the relay's 47601). That puts the relay on the internet, so it is hardened rather than hidden:
  - Mutual TLS. At pairing PC makes a client key in the Android Keystore (EC P-256, `CN=PC`, never exportable) and
    shows its certificate in the handshake; the relay pins its SHA-256 next to the token's hash. Afterwards the
    relay's TLS trust refuses every other certificate in the handshake, so nothing without the paired phone's key
    reaches HTTP. The bearer token stays as a second factor: Wake needs both.
  - Home only. While the relay's screen shows the code, the handshake also lets in any certificate from the home
    network (RFC 1918, link-local, loopback, IPv6 ULA), which pairing then pins. `/v1/pair` and `/v1/relay` refuse a
    connection from outside; Wake, the awake check and paired control (SPEC 1.31) answer there. A port forward keeps the public source address, which
    is what makes the check hold.
  - Rate limit, in memory: an outside address with 5 failed handshakes or requests is dropped for an hour; home
    addresses are never dropped. At most 8 connections at once, 5 s to finish the handshake and the request.
- QR v2 (`protocol/fixtures/relay-code.txt`): `pcrelay:2?n&l&p&e&t&f&s`, with the relay's home address `l`, the
  public endpoint `e` (`host:port`, percent-encoded, only when the owner typed it on the relay) and Tailscale `t`
  (only when the relay is on it). PC stores the endpoint and lets the owner change it in Settings (Address from
  outside). Neither side asks an outside service for the public address: the owner types it.
- Away from home Wake tries the public endpoint, then Tailscale. Tailscale costs nothing to keep as a second address,
  so it stays as a fallback. At home Wake still sends the magic packet itself.
- A relay paired before this (QR v1, no client certificate) no longer counts and must be paired again; PC says to
  update the relay when it sees a v1 code.
- The relay's tests do real TLS 1.3 handshakes over loopback against its listener with test keys in
  `relay/src/test/resources/tls` (made with keytool, password `testpass`): the paired certificate reaches HTTP, an
  unknown one and none fail the handshake, and a new one gets in only while pairing is open.
- Kit performance no longer holds a release back (the owner, 2026-12-20): its page journey swings between 0.73 and
  1.45 on the same code, and a release waited 40 minutes for a rerun. release.yml still takes the profile that run
  measured for the commit, and warns when the comparison failed.

## Sleep shown at once, and Wake confirmed from away (2026-12-20)

- The owner's first Wake from mobile data woke the PC, but PC said after a minute that it had not: with no Tailscale
  on the PC, PC away from home has no way to the PC at all. The relay, which is at home, now answers
  `POST /v1/up {host, port}` with whether something takes a TCP connection there (1.5 s;
  `protocol/fixtures/relay-up.json`). Like Wake it answers from outside, only for the paired phone's certificate and
  token, and only for an address on the home network, so it opens no door anywhere else. PC asks it on every look
  while away and out of reach, and shows "Awake at home" (`Link.AwayUp`), which also ends a Wake as done.
- After Sleep, PC showed the PC up for 10 to 15 s: the live stream only ends when its connection times out. Agent
  1.6.0 hears Windows' suspend (PBT_APMSUSPEND), closes every stream at once and answers every request 503 `sleeping`
  until it wakes (or for 30 s at most), so the phone looks again, is refused, then finds the PC gone.

## Sign-in and unlock from the phone (M9b, 2026-12-20)

- The credential provider is a second crate (`agent/logon`, `pc_logon.dll`) in a Cargo workspace with the agent, so
  one `cargo build --release` makes both and one `Cargo.lock` pins both. The agent links it too, for the stored
  password's format and the pipe's lines. The release artifact carries the DLL beside `pc-agent.exe`.
- The tile is invisible until the phone asks (no credentials, no default), not a "PC" tile always shown as SPEC.md
  first said: a tile nobody can use at the PC would only confuse, and it cannot be picked by someone at the keyboard.
- The tile reads the DPAPI-sealed password from the data folder itself (it runs as SYSTEM in LogonUI); the service
  only says "go". The pipe is SYSTEM only and the tile checks that the pipe's server is the PCAgent service's
  process, so a program in a locked user's session cannot unlock the PC through it.
- The account is the one Windows signed in last (`LastLoggedOnSAMUser`); the password is checked with `LogonUserW`
  (network logon) before it is stored, so a typo is caught on the phone, not at the next sign-in.
- Signing in with lock: the agent locks the first session whose helper connects within 3 minutes of the go.
- Not checked on the owner's PC yet (the owner was asleep, no UAC): LogonUI loading the tile, the sign-in, the unlock
  and the lock after it. Unit tests cover the store, the pipe lines, the packed logon and the tile's COM object.
- Kit: `FamilyTextField` gained `secret` (dots, password keyboard, no suggestions) for the password page; mirrored
  in the skill's kit copy. The canonical skill (DKurocl/pixel-apk) needs the same change.

## The bottom bar (M10a, 2026-12-20)

- M10 is split in three releases, each complete: M10a the bottom bar and tabs; M10b scenes, schedules, pinned
  actions and search; M10c Quick Settings tiles, widgets and launcher shortcuts.
- Each tab keeps its scroll through `rememberKeptScroll` held by Home, one per tab, given to `PageScaffold` through
  a new `scrollState` parameter (kit change, mirrored in the skill's copy; the canonical skill needs it too). A
  nested `SaveableStateHolder` per tab lost the scroll when a page opened from a tab came back, so it was dropped.
- Home's Back handler (another tab goes Home) is on only while Home is the page on top, so Back from a page opened
  from a tab still closes that page.
- The per-app volume row is now "App volumes", so it is not mistaken for the Apps tab.

## Scenes and search (M10b, 2026-12-20)

- Triggers, schedules and NFC (70-72) moved to M10d: they need work while the app is closed, which M10c's tiles and
  shortcuts start, so M10b stays complete on its own.
- Scenes live on the phone, not the PC: the first step is usually Wake. They run only while the app is open, like
  every other control (no background work yet); leaving the app stops a running scene and says so.
- Pinned favourites (77) are scenes with "Show on Home"; a one-step scene pins any single action, so there is no
  second pinning system.
- A Wake step in a scene that also signs in turns off the automatic "sign in and lock" after Wake, so the scene's own
  sign-in leaves the PC unlocked.
- Search is a fixed list built from the app's own actions plus the scenes and Launch buttons, matched word by word on
  title and a few common words; no index, no network.

## Scenes from outside the app (M10c, 2026-12-20)

- Shortcuts, the widget and the tiles open the app with the scene to run (`ua.olex.pc.RUN_SCENE`), so a scene runs one
  way everywhere and the app keeps its rule of no background work. The cost is that the app comes to the front; a
  background runner (needed anyway for M10d's triggers) can change that later.
- RemoteViews, not Glance, as the skill says; two sizes in a sized map, root `@android:id/background`, colours from
  the wallpaper's system tones with a night set, the static preview is the widget's own layout.
- The scene glyph (`ic_auto_awesome`) is drawn from the kit's Material Symbols font with fontTools, so it matches the
  in-app glyph exactly.
- Two tiles, not one per scene: Android declares tiles in the manifest, so their number is fixed; they follow the
  first two scenes on Home.

## Schedules and NFC tags (M10d, 2026-12-20)

- Home and away triggers (70) are M10e: Android gives no reliable "left home" signal without location, and they
  need their own check on the phone.
- A scheduled scene runs in a `shortService` foreground service started by an exact alarm (an exemption from the
  background start rules), with a headless `Remote`: the same runner as the app, so a step behaves the same. Three
  minutes covers Wake (60 s) plus sign-in and desktop (90 s); `onTimeout` stops the scene.
- `USE_EXACT_ALARM` (granted at install; PC is private, not on Play). Lint knows only `SCHEDULE_EXACT_ALARM`, so the
  one call is suppressed with the reason, behind `canScheduleExactAlarms`.
- A scene set for "once" loses its time when it fires, so it never repeats by surprise.
- NFC: reader mode while the tag page is open; the tag carries only the id, so a lost tag reveals nothing and does
  nothing on another phone.

## Home and away (M10e, 2026-12-20)

- "At home" is the app's own test (an address in the PC's home subnet), not location: no location permission, and it
  is the same test Wake uses.
- Coming home is seen at once through a network callback with a PendingIntent; Android sends no event when a network
  goes, so leaving is seen by a 15-minute periodic job or the next network that comes up. Said in the app.
- The run itself is an expedited job (allowed from the background, unlike a foreground service started by a network
  event), with the same headless `Remote` as schedules.
- The first look only records where the phone is; nothing fires until a real change.

## More power (M11a, 2026-12-20)

- Keep awake is a power request (`PowerCreateRequest`/`PowerSetRequest`), not `SetThreadExecutionState`: it is not
  tied to a thread, and it names PC Agent in `powercfg /requests`. A 30 s loop in the service ends it on time and
  reads the plans again, so a plan changed on the PC shows on the phone.
- Plans through the Power API (`PowerEnumerate`, `PowerReadFriendlyName`), not `powercfg /list`, whose text is in the
  console code page and Windows' language. Checked on the owner's PC: five plans read, the active one found.
- Sign out and Switch user run in the service (`WTSLogoffSession`, `WTSDisconnectSession` on the console session).
- Safe mode and another OS are left out (SPEC.md 1.15 says why). The warning with Cancel lives on the phone: the PC
  already warns on its own screen.
- The phone's warning reaches the PC from a broadcast with `goAsync` (about 10 s), trying the last, home and
  Tailscale addresses with short timeouts.

## Schedule and quiet (M11b, 2026-12-20)

- Both end in the ordinary timer instead of acting themselves, so the PC's warning, the phone's warning with Cancel
  and +15 min, and the cancel itself are one path. A cancelled schedule time is remembered and not set again.
- The schedule lives on the PC, not as phone alarms: it must work with the phone off or away, and the PC is the one
  that acts. Times use Windows' current UTC offset (`GetTimeZoneInformation`; checked on the owner's PC: +2 h).
- "Off when I fall asleep" is "nobody used the PC for N minutes", read by the tray helper with `GetLastInputInfo`
  (checked on the owner's PC). A playing video does not hold it off: that is the case it exists for. Reading the
  phone's own sleep (bedtime mode, sleep tracking) is left out: it needs a sleep app's data on the phone.
- "Finished" needs to have seen busy first, so a watch started on a calm PC does not fire at once; thresholds are in
  SPEC.md 1.16 and `agent/src/quiet.rs`, tested with readings.

## Power history (M11c, 2026-12-20)

- The event log through `EvtQuery`, rendered to XML and read by element and data names, which are the same in every
  language. On the owner's PC Windows logs no Power-Troubleshooter event, so Kernel-Power 107 (resumed) counts as a
  wake too; when both are logged within two minutes they are one wake and keep the troubleshooter's source.
- `powercfg /requests` has no API; its category words are English upper case in every language, entries start with
  `[`, so the parser does not read the localized "None". Tested with Ukrainian text.
- "Block the culprit" is a switch per wake device (`powercfg /devicedisablewake`). Wake timers are not listed:
  `powercfg /waketimers` is free text in Windows' language, and the history already shows when and by what it woke.

## Touchpad and keyboard (M12a, 2026-12-20)

- Pinch is Ctrl plus the wheel, which zooms in browsers, editors and Explorer. Holding Ctrl needed a new frame
  (`07`); a stuck Ctrl after a dropped stream would be worse than no pinch, so the phone lets go as soon as a finger
  lifts and the agent lets go of what is still held when the stream ends.
- Three-finger gestures copy Windows' own touchpad defaults, so nothing new to learn; the tap is a middle click
  rather than Windows' search, as opening links in a new tab is the common use.
- Modifiers are one-shot (held for the next key only), as on Android's sticky keys: a modifier left on by mistake
  would turn later typing into shortcuts.
- Layouts are switched with `WM_INPUTLANGCHANGEREQUEST` to the window in front, which is how the language bar does
  it; the names come from `GetLocaleInfoEx` in English. Lock keys are read with `GetKeyState` in the helper. Checked
  on the owner's PC: two layouts read with their names.

## Shortcuts, deck and macros (M12b, 2026-12-20)

- The panel follows the app in front by its program file name, read every 3 s only while the page is open, so
  nothing polls in the background. Built-in panels cover the owner's apps; anything else gets the common shortcuts
  and whatever the owner adds, rather than a big shipped catalogue nobody checks.
- A macro is a scene. Scenes already run steps in order with waits, show progress and can be stopped, scheduled and
  pinned, so a second "macro" engine would only repeat them. Recording happens on the phone (what the phone sends),
  never by watching the PC's own keyboard: that would be a key logger in the agent.
- Scene keys and text go through `POST /v1/input/once`, not the input stream, as a scene runs without any page
  open; it goes through the same helper call and limits as the stream.
- The deck is a page of large tiles, not a separate grid editor: its buttons are the scenes and shortcuts the owner
  already made, in the order they were made.

## Pointing, voice and slides (M12c, 2026-12-20)

- The gyro pointer uses rates, not the phone's orientation, so it never drifts towards an edge and needs no
  calibration; it only runs while its switch is on and the page is open.
- Voice typing uses Android's own recogniser (no microphone permission for PC, the words arrive as text), so it
  types any language the phone knows.
- Slides turn with Page Down and Page Up, which PowerPoint, Google Slides, Keynote in a browser and PDF viewers all
  take, rather than per-app keys.
- The volume keys are taken only while a page asks for them (Presenter always, Touchpad behind a switch); elsewhere
  they stay the phone's.
- Lock-screen media (16) moved to M12d: it needs a media session that lives outside the app's pages, which is its
  own piece of work.

## Lock-screen media (M12d, 2026-12-20)

- Android shows lock-screen media controls only for a media session with a media notification, which has to live in
  a foreground service of the media playback type; the service follows the PC with the same events stream the app
  uses, so the card is live without polling.
- It starts only when the app leaves while the PC is playing and the owner turned it on, and it ends by itself
  (10 minutes quiet, 2 minutes out of reach), so it never sits in the shade all day. Media notifications need no
  notification permission.
- The icons come from the kit's Material Symbols font (filled), like the scene shortcut icon.

## Microphone, night limit, media sleep and seeking (M13a, 2026-12-20)

- The night limit and the media sleep timer live on the PC, not the phone, so they hold with the phone asleep or
  away. The limit acts on every volume change and every 30 s (so it starts on time); it waits while the sleep
  timer fades, which turns the volume down itself and puts it back after pausing.
- The sleep timer pauses only what plays, with a plain pause, never a toggle, so a paused app does not start.
- Sound profiles are scenes: a scene already holds output, volume and mute, runs with one tap, can be pinned,
  scheduled and put on a tag. "Save the sound as a scene" makes one from the PC's sound now.
- The position is sent as where it was and when, and the phone moves it on while it plays, so the events stream
  carries no tick every second.
- Loudness equalisation (23) is a per-device enhancement with no public API in Windows 11; flipping it means
  writing driver property keys, which differ by driver. Left out.

## On the PC screen, speech, reminders and the alarm (M13b, 2026-12-20)

- Speech uses Windows' own voices (WinRT SpeechSynthesizer) played with PlaySound from memory in the user's
  helper: no extra download, and the voice list is what the owner installs. The owner's PC has only English voices
  now (David, Zira, Mark), so Ukrainian text answers with where to add a voice rather than reading it in English.
- Reminders live on the PC so they fire with the phone away; the service shows them through the helper, so one due
  while nobody is signed in waits for sign-in rather than being lost (12 hours at most).
- The alarm is a scene template, not a new kind of thing: scheduled scenes already wake the PC from the phone's
  exact alarm, and the owner can change every step. Play waits for a media session because an app that starts
  with Windows offers one only some seconds after sign-in; the volume climb runs on the phone, which is awake for
  the scene anyway.

## Listen on the phone (M13c)

- A quiet 524 Hz tone measured on the default 48 kHz stereo output gave the same loopback amplitude before,
  during and after endpoint mute. Other drivers are unverified. The helper keeps the endpoint reference for
  restoration even if another output becomes default.
- Control messages are ordered pipe events. Bounded channels drop frames for a slow listener without holding up
  the helper. Silence keeps the stream alive and makes a disconnected phone detectable even between tracks.
- Only an explicit start opens the mediaPlayback service. A lost stream ends the session without automatic
  reconnection. The notification action and the page both stop listening. With notifications denied the page
  remains available. The service gives up audio focus on exit.

## Physical monitor controls (M14)

- The helper uses Windows' physical monitor API. Each write opens fresh handles, matches the display identity
  and checks the requested setting against current DDC/CI replies. Input needs the monitor's list of port codes.
  Sleep uses only reversible D6 standby or suspend advertised alongside On. It never sends power off.
- The phone sends levels on release of the slider and reads back the hardware. No periodic probes. On the
  owner's monitor the read-only check returned brightness 50/50, contrast 30/50 and DisplayPort 1 active
  with HDMI 1 also offered. No D6 standby advertised. The fixture adds a synthetic second display for standby.


## Night light and display modes (M14)

- PC Agent runs its own clock so it can leave the Windows schedule and its undocumented format alone. Only the existing guarded light switch is written. Manual overrides last until the next transition.
- The helper runs the 20-second preview timer itself. It retains the active desktop configuration and accepts confirmation only for the live preview id. HDR and refresh changes wait until the preview is settled. If a monitor was unplugged and rollback repeatedly fails, Windows gets a request to use its saved layout for the connected monitors. The phone reads settings on entry and refresh, then reloads when the preview expires.
- Resolution and rotation use [ChangeDisplaySettingsExW](https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-changedisplaysettingsexw) with CDS_TEST. Projection and restoration use [SetDisplayConfig](https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-setdisplayconfig). The private [per-source DPI calls](https://github.com/lihas/windows-DPI-scaling-sample) (-3 and -4) are guarded by a known table of scale steps and a matching public GetDpiForMonitor reading. An unexpected range or custom scale hides the control. No registry edits.
- Read on the owner's PC in a separate test build with tray DPI awareness: 2560 x 1440, 165 Hz, 24 resolutions, 125% scale, steps 100% through 225%, one monitor. No actual display changes were made.

## Mirror, screenshots, recording and text (M14)

- The demo asks for a new JPEG 100 ms after the previous reply using the same pinned client, with no frame queue
  on the PC. Live pictures fit within 1280 pixels on the longest edge. Leaving Mirror drops outstanding replies.
  Pictures stay in memory unless Save screenshot or Record video is chosen.
- The helper checks both the active session and its input desktop, including after capture, to refuse locked and
  disconnected sessions and security prompts. The desktop uses GDI. A single window draws through PrintWindow on a
  helper request thread. There is no desktop crop fallback that could reveal another window. Protected content
  may appear black. The GDI+ JPEG must fit the helper pipe's 4 MiB message limit after Base64 encoding.
- Windows reads text with an installed OCR language. The phone encodes the preview with MediaRecorder using a
  hardware canvas, H.264 and no audio. A single pending frame bounds memory. Videos fit a 1280 x 720 landscape or
  720 x 1280 portrait frame without cropping, including if the source changes shape. Only completed files become
  visible through MediaStore. The gallery's note card is synthetic, never a private desktop image.

## Desktop wallpaper (M14)

- Android opens the system document picker for a single local image. ImageDecoder sizes the bitmap before
  decoding. JPEG compression removes the source file metadata. The preview uses the compressed pixels.
- Only PUT /v1/display/wallpaper with image/jpeg has a 2 MiB HTTP limit. This fits the 4 MiB helper pipe
  after base64 encoding. Windows uses its JPEG decoder in memory before changing the picture on all displays
  with IDesktopWallpaper. The helper stages the new file separately to keep the current picture on failure.

## Color and sync (M14)

- Read the current profile scope and the associated profiles from Windows for the main display. The app accepts
  only files already associated with this monitor. An empty list says that no profiles are assigned. Source
  [ColorProfileGetDisplayList](https://learn.microsoft.com/en-us/windows/win32/api/icm/nf-icm-colorprofilegetdisplaylist).
- NVIDIA support is read-only. G-Sync and V-Sync are global driver preferences, VRR is the display's status.
  The public [driver settings](https://github.com/NVIDIA/nvapi/blob/main/NvApiDriverSettings.h) and
  [NVAPI header](https://github.com/NVIDIA/nvapi/blob/main/nvapi.h) checked for item 147 do not provide the
  requested global Digital Vibrance and Low Latency Mode controls. Per-game rendering APIs require cooperation
  from the game. No private driver settings are written.
- On the Odyssey G5, Windows returned an empty profile list. The driver reported windowed and full-screen
  G-Sync, application-controlled V-Sync and active VRR. No display changes were made in the hardware tests.

## Game tools

- Launch Epic games through the [official protocol](https://dev.epicgames.com/docs/epic-games-store/protocol-activation).
  The helper reads installed GOG games from the local registry and opens their main executable without extra arguments.
  Games requiring Galaxy or a custom command line can instead use an owner-created Windows shortcut.
- Use the [Windows Settings URI](https://learn.microsoft.com/windows/apps/develop/launch/launch-settings-app)
  and UI Automation for Game Mode. Only the Settings executable and a recognized switch are accepted.
- Use [PresentMon console](https://github.com/GameTechDev/PresentMon/blob/main/README-ConsoleApplication.md)
  in the user session with its own trace name, a foreground process filter and bounded output. Never elevate it.
  [Microsoft's recovery shortcut](https://support.microsoft.com/en-us/windows/hardware/display-graphics/troubleshooting-blank-screens-in-windows)
  can briefly blank the display. The phone asks before sending it.
- Item 140 remains open. No supported public Win32 standby-list purge operation was found.
  [NtSetSystemInformation](https://learn.microsoft.com/windows/win32/sysinfo/ntsetsysteminformation) does not
  document the standby purge operation. Do not use private class numbers or trim unrelated process working sets.

## Combined Android and agent build

- Use Android Gradle Plugin DEX and JNI compression for the universal APK. This keeps the package within
  the existing pixel-apk size budget without dropping ABIs or changing the kit. Android extracts the code
  at installation. The release workflow checks the packaged ART profile and verifies the signed artifact.
- The network view uses the Windows neighbor cache and short opt-in measurements. The service does not
  retain a browsing history. A speed test sends a fixed download request to Cloudflare from the PC.
- Use the phone's existing scene scheduler for an optional lock on departure. Losing home Wi-Fi can
  trigger a lock even while the owner is at home. Reaching the PC from outside still requires a paired route.
- Watch controls use notification actions. Android Auto has one optional live media item through the
  platform MediaBrowserService, restricted to the installed system Android Auto host. Both stay off until
  enabled by the owner. Imported settings cannot enable either surface.

## The phone's camera for Omni

- The pairing goes through the PC that is paired already. A second QR code would ask the owner to prove the same thing twice.
- Lenses are chosen by zoom on the camera Android puts together from them, not by opening each one by itself: that is the way every
  maker supports, and focus and colour stay the same from lens to lens. The longer lens begins at the next whole number of its reach.
  Measured on the Pixel 10 Pro XL (2026-12-23): 29 to 30 pictures a second from every lens at both sizes; a lens is there after 0.4 to 0.5 s.
- H.264 by the phone's own encoder, 1920x1080 at 30 pictures a second with 10 Mbit/s: what a webcam in a Windows program shows.
