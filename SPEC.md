# PC: what to build

The owner's remote for their Windows PC: a fast multitool on the phone that wakes the PC, puts it to sleep or turns
it off now or later, and controls its sound and media, at home and, through Tailscale, away from home. No cloud, no
account.

Two parts, one repository (DKurocl/pc):

| Part | Device | What it is |
|---|---|---|
| **PC** | Pixel 10 Pro XL, newest Android | The remote. Pairs with one PC by QR. Released through Obtainium. |
| **PC Agent** | Windows 11 x64 (the owner's PC) | A Windows service and a tray helper, in Rust. Built and installed by hand. |

Library (DKurocl/library) is a separate app; nothing of it is here, and nothing of this goes there.

App UI is English. The phone app follows `docs/FAMILY-STYLE.md` and is built from the `:family` kit.

The owner's PC as found on 2026-12-19: Ryzen 7 7800X3D, RTX 3070 Ti, one Samsung Odyssey G5 (2560x1440, 165 Hz),
sound outputs Odyssey G5 (NVIDIA HDMI/DP), Razer Barracuda X (2.4 GHz headset) and Realtek USB digital output,
wired Intel I226-V Ethernet (192.168.31.0/24), sleep S3 available, no hibernation, no Tailscale yet. The I226-V has
Wake on Magic Packet off.

## 1. What the phone controls

Decided with the owner on 2026-12-19. Sections 1.1 to 1.4 are the first release; 1.5 follows it.

### 1.1 Power

- **Wake** (Wake-on-LAN): when the PC does not answer, the main action is Wake. The phone sends the magic packet
  (6 x 0xFF, then the MAC 16 times, UDP port 9) to the home network's broadcast address and to the PC's last
  address, then waits for the agent to answer (up to 60 s, with progress) and says when the PC is up.
  Works from sleep and from shut down, at home only: away from home the PC is not on the tailnet while it sleeps,
  so Wake is shown as "Only at home".
- **Sleep, Restart, Shut down, Lock.** Restart and Shut down ask once ("Shut down the PC?"), Sleep and Lock do not.
  Lock needs someone signed in on the PC; the others work at the Windows sign-in screen too.
- What the PC needs for Wake, set by the agent's installer and checked by the agent: Wake on Magic Packet on, Wake
  On Magic Packet From S5 on, the adapter allowed to wake the PC. What the owner sets once in the BIOS: Wake on LAN
  (Power On By PCI-E) on and ErP off. The phone shows "Wake is not set up on the PC" with what is missing when the
  agent reports it.

### 1.2 Timers

- One timer at a time: **Sleep, Shut down or Restart**, in N minutes (15, 30, 60, 90 as chips, or any number) or at
  a time of day (the kit's time picker).
- The timer lives in the agent's service: it survives the phone leaving, the phone app closing and the tray helper
  restarting; it is kept on disk, so a timer whose time passed while the PC was off or asleep is dropped, not
  run late.
- The phone shows the action and the time left, with Cancel and +15 min. The PC shows a small window 60 s before
  the action, with Cancel and +15 min, so someone at the PC can stop it.

### 1.3 Sound

- **Output**: the list of the PC's playback devices (by their Windows names), the default one marked; choosing one
  makes it the default for everything (console, multimedia and communications roles).
- **Volume** of the default output as a slider, and **Mute** as a switch. Changes on the PC (keyboard, headset
  wheel, another app) show on the phone while it is open.

### 1.4 Media

- What plays now on the PC, from Windows' media sessions (the same list as the volume flyout): title, artist, app,
  and the artwork; Play/Pause, Previous, Next. When several apps have sessions, the current one is shown and the
  others can be chosen.
- Nothing playing: the card says "Nothing playing".

### 1.5 Display (after the first release)

- **Screen off** (the monitor goes to standby; the PC keeps running) and **Screen on**.
- **HDR** on or off, and the **refresh rate** chosen from the modes the monitor offers at its current resolution.
- **Night light** on or off. Windows has no public interface for it; the agent writes the same setting the Settings
  app writes. If a Windows update changes that format, the agent says so and the switch is hidden, rather than
  writing something wrong.

### 1.6 Mouse and keyboard (owner's pick, 2026-12-20)

- A **touchpad** page: one finger moves the pointer, a tap clicks, two fingers scroll, a two-finger tap is a right
  click, a press and drag drags. Pointer speed has one slider.
- A **keyboard**: text typed on the phone goes to the PC as Unicode (any language, without switching the PC's
  layout), plus a row of keys the phone keyboard lacks: Esc, Tab, Win, Alt+Tab, arrows, Ctrl+C, Ctrl+V, Ctrl+Z,
  Delete, Enter.
- Input goes to the signed-in session through the helper (SendInput). At the sign-in screen it does not work and the
  page says so. Moves are sent over a separate low-latency path (one TLS stream kept open while the page is open), not one HTTPS request per move.

### 1.7 Per-app volume (owner's pick)

- Under Sound, **Apps**: each app that plays sound now (the Windows volume mixer's list) with its icon name, a volume
  slider and mute. Changes made on the PC show up on the phone.

### 1.8 Launch (owner's pick)

- A **Launch** group of buttons the owner sets up from the phone: a program from the PC's Start menu, a Steam game
  (from the installed list), or a link (opened in the default browser). Pressing one starts it in the signed-in
  session. The list is kept on the PC, so it is the same after the phone is reset.

### 1.9 Wake away from home (owner's pick)

- A spare Android phone stays at home on charge: **PC Relay**, a small app of this repository for that phone (the
  owner's Xiaomi Mi A3, Android 11). Away from home, Wake asks the relay through the home router's public address and
  a port the owner forwards to the relay (Tailscale, when the relay has it, is tried after), and the relay sends the
  magic packet on the home network. The relay requires the paired phone's client certificate in the TLS handshake,
  pairs only from the home network and drops an outside address that keeps failing.
- The relay is paired by its own QR code (shown on the relay's screen), pinned like the agent, and can also
  check the PC and carry its encrypted traffic (1.31). It starts at boot, keeps a foreground
  service, and is exempt from battery optimisation.
- The phone shows Wake away from home only when a relay is paired, and says when the relay does not answer.

### 1.10 Monitoring (owner's pick, 2026-12-20)

- The phone shows the PC's state, the PC shows nothing: CPU and GPU load and temperature, memory and VRAM in use,
  disk space, network speed, uptime, and the charge of devices that report it (the wireless headset, a mouse or a
  gamepad), plus a PC info page (CPU, GPU, board, RAM, Windows build, agent version). Read by the agent only while
  the phone looks, so an idle PC pays nothing.

### 1.11 PC Agent's tray

- PC Agent has no windows of its own beyond its tray icon: a click shows the state of everything (service, helper,
  port, Wake, Tailscale, paired phones, timer, relay seen), and two items copy the log, short or full, ready to paste
  to a coding agent. The icon is PC's own: a monitor with a power symbol on its screen, the same as the phone's
  launcher and tile.

### 1.12 Omni bridge: lighting, fans, peripheral battery

- Lighting (RGB), fan curves and the battery of wireless peripherals live in Omni, the owner's Windows multitool in
  DKurocl/library, because they need vendor protocols and a desktop interface. PC never talks to that hardware.
- PC Agent asks Omni over a local named pipe (`\\.\pipe\omni-bridge`, JSON lines, same-user only) what it offers:
  a list of capabilities, each with its current state and the changes it accepts (for example a lighting profile
  list, a fan preset list, devices with a battery percent). PC shows and changes exactly what Omni reports.
- With Omni not installed or not running, the phone shows one honest card per group, "Needs Omni on the PC",
  and no controls: nothing fake. The day Omni ships a capability, it appears on the phone without a PC release.
- The pipe protocol is shared: its fixtures live in `protocol/fixtures/omni-bridge/` here and are copied to
  DKurocl/library when Omni implements it.

### 1.13 Signed in after every boot, unlocked from the phone

- After Wake or a restart the PC sits at the sign-in screen, where the helper does not run, so input, media, sound
  per app, launch and the tray cannot work. The owner wants the PC usable from the phone right after it boots.
- Sign-in from the phone: a Windows credential provider (`pc_logon.dll`, a COM DLL beside `pc-agent.exe`, copied and
  registered by `pc-agent install`, removed by `uninstall`) sits on the sign-in and lock screens. It shows no tile of
  its own until the phone asks, so nobody at the PC sees or can pick it; then it offers one tile, which LogonUI signs
  in with at once. The owner stores their Windows password once, from the phone,
  encrypted with DPAPI for the machine and readable only by the PCAgent service. When the paired phone asks
  ("Sign in" or "Unlock"), the service tells the provider over a local pipe and Windows signs in as usual.
  Works for a Microsoft account password; Windows Hello PIN cannot be used this way, and the owner is told so.
- Optional, off by default: sign in automatically after a boot that the phone or a schedule started, then lock at
  once, so the session runs locked and the helper is up while the screen still asks for a password.
- The tile talks to the service over `\\.\pipe\pc-agent-logon` (SYSTEM only), and takes orders only from the
  process that runs the PCAgent service. The password crosses no pipe: the tile reads the sealed file itself.
- API: `PUT /v1/logon {password}` (the agent checks it with Windows first: 403 `wrong_password`), `DELETE /v1/logon`,
  `PUT /v1/logon/auto {on}`, `POST /v1/logon/go {lock}` (204 once Windows signed in; 409 `no_password` or `no_screen`,
  403 `wrong_password`, 504 `no_answer`). State: `logon {account, screen: signIn|locked|null, afterRestart}`.
  Fixtures: `logon-password.json`, `logon-go.json`, `state.json`.
- "After a boot the phone started": a restart from the phone (now or by its timer) leaves a mark the next agent reads;
  a Wake from the phone is known to the phone, which asks for the sign-in itself when the PC shows up.
- Lock is always one tap. Every sign-in and unlock is logged with which phone asked; a phone that is forgotten
  loses the ability at once; nothing works unless the request comes over the pinned, paired channel.

### 1.14 Scenes and action search (M10b)

- A scene is a named list of up to 20 steps the phone runs in order with one tap: Wake (skipped when the PC is up),
  Sign in or Unlock (with the stored password; skipped when signed in), Sleep, Restart, Shut down, Lock, a pause,
  volume to a level, mute or unmute, play or pause, next or previous track, an output, screen on or off, night light,
  HDR, a refresh rate, a Launch button. Each step is a call the app already makes; nothing new on the PC.
- Scenes are kept on the phone (they start with Wake, which the PC cannot do) and run while the app is open. A step
  that needs the signed-in user waits up to 90 s for the desktop, and retries while the helper starts. A step that
  fails stops the scene with why; a tap on the running scene stops it.
- Scenes marked "Show on Home" sit on Home under Scenes (pinned favourites: a one-step scene pins any action).
- Search (Home's header): every action and page by name and common words; a tap runs or opens it. Restart and Shut
  down ask first, as on Home.
- From outside the app (M10c): the first four scenes on Home are the app's launcher shortcuts (long-press the icon),
  the "PC scenes" widget (one row of three, or the PC's name over four) and two Quick Settings tiles, "PC scene 1"
  and "PC scene 2". A scene can also be added to the home screen as its own shortcut. Each opens the app, which
  runs the scene. A deleted scene's pinned shortcut is disabled.
- Schedule (M10d): a scene can run by itself at a time on chosen days, or once. An exact alarm starts a short
  foreground service (Android's three minutes at most) that runs the scene the way the app does, with a notification
  while it runs and one that says how it ended. Alarms are set again after a restart, an update or a time change.
- NFC tag (M10d): a saved scene can be written to a writable tag (`pc-scene://run/<id>` plus PC's application
  record). Touching the tag opens PC and runs the scene; the tag holds only the scene's id.
- Home and away (M10e): a scene can run as the phone comes home (joins the PC's home network) or leaves it. While a
  scene has a trigger, Android reports each new network and a job looks every 15 minutes; a change runs the scenes
  for it in an expedited job and a notification says how it ended. Leaving shows within about 15 minutes.

### 1.15 More power (M11a)

- Keep awake 1, 3 or 8 hours (up to 24): a Windows power request named "PC Agent: kept awake from the phone", so
  `powercfg /requests` shows who holds it; it ends by itself, and Home shows "Kept awake until" with a tap to stop.
  `PUT /v1/power/awake {minutes}` (0 stops), fixture `power-awake.json`.
- The power plan: Windows' own plans by Windows' names, `PUT /v1/power/plan {id}`, fixture `power-plan.json`; the
  state carries `power: {awakeUntil, plans, plan}` (`state.json`).
- Sign out and Switch user (`POST /v1/power` `signout`, `switchuser`; 503 when nobody is signed in), Restart into
  UEFI (`firmware`, `shutdown /r /fw`). Sign out and UEFI ask first.
- The timer's warning on the phone: a minute before the timer fires, a notification with Cancel and +15 min, which
  reach the PC directly; set whenever the app sees the timer, so it works with PC closed.
- Not built: safe mode (a flag left set keeps Windows in safe mode, where PC Agent does not run, so the phone could
  not undo it) and another OS (only if the owner has one; Windows' boot list is read differently per language).

### 1.16 The PC's own schedule and "when it goes quiet" (M11b)

- A weekly schedule (up to 14 times, each: sleep, shut down or restart at a time on chosen days), kept by PC Agent in
  `schedule.json` and worked with the phone away. Ten minutes before a time it sets the ordinary timer, so the PC and
  the phone warn a minute ahead and Cancel skips that one time. Times are by the PC's clock and time zone.
  `PUT /v1/power/schedule {rules}`, fixture `power-schedule.json`; the state's `power.schedule`.
- When it goes quiet: sleep or shut down once downloads finish (more than 1 MB/s received, then under 256 KB/s for 3
  minutes), work finishes (processor over 40 %, then under 15 % for 3 minutes) and nobody has used the PC for 15 to
  90 minutes (no mouse or keyboard; a video playing does not count, as falling asleep in front of one is the case).
  Each chosen one must hold. It then sets the timer 90 s ahead and the watch ends. `PUT` and `DELETE
  /v1/power/quiet`, fixture `power-quiet.json`; the state's `power.quiet`. The watch is not kept over a restart of
  PC Agent.

### 1.17 Power history, wake reasons and what keeps it awake (M11c)

- `GET /v1/power/history` (fixture `power-history.json`): the last week's starts, shutdowns, sleeps, wakes and
  power losses from Windows' System log (Kernel-General 12/13, Kernel-Power 41/42/107, Power-Troubleshooter 1 with
  what woke it), newest first. A sleep or shutdown PC Agent caused says who asked: the phone, the timer, the
  schedule or the watch for quiet (PC Agent keeps its last 100 actions in `power-log.json`).
- What keeps it awake now, from `powercfg /requests`: the app, driver or service, whether it holds the screen or
  the PC, and the reason it gave.
- The devices armed to wake the PC (`powercfg /devicequery wake_armed`), each with a switch
  (`PUT /v1/power/wake-device {name, armed}`); the wired adapter Wake from the phone uses cannot be turned off (409).
  A device turned off from the phone stays listed (`wake-off.json`) so it can be turned on again.

### 1.18 More of the touchpad and keyboard (M12a)

- Touchpad: two fingers pinching zoom (Ctrl held with the wheel, input frame `07` hold and let go of a key; the agent
  lets go of every key still held when the stream ends). Three fingers as on a Windows touchpad: up shows Task
  view, down shows the desktop, sideways switches apps; a three-finger tap is a middle click.
- Keyboard: Ctrl, Alt, Shift and Win held for the next key (a letter or digit typed then is that shortcut), the
  editing keys, arrows, F1 to F12 and shortcuts (Win, Alt+Tab, Ctrl+C, Ctrl+V, Ctrl+Z, Ctrl+Shift+Esc); paste the
  phone's clipboard as typing.
- On the PC: Caps Lock and Num Lock shown and switched, and the keyboard layout of the app in front picked from the
  user's layouts (`GET /v1/keyboard`, `PUT /v1/keyboard/layout {id}`, fixtures `keyboard.json`,
  `keyboard-layout.json`), read every 3 s while the page is open.

### 1.19 Shortcuts, deck and macros (M12b)

- Shortcuts: a panel for the app in front on the PC (`GET /v1/foreground` gives its program file name, name and
  window title; fixture `foreground.json`, read every 3 s while the page is open). Browsers, Explorer, Visual Studio
  Code, players, PowerPoint, Word and Excel, Discord and Steam have panels built in; every app gets the common ones;
  the owner adds their own for this app or any app (kept on the phone) and removes them again.
- Deck: scenes and the owner's shortcuts as big buttons, two to a row.
- Macros: scenes gain two steps, Press keys (a shortcut) and Type text (`POST /v1/input/once {inputs}`, fixture
  `input-once.json`, at most 64 inputs; a key left held is let go). Recording on the Keyboard page turns what is
  pressed there and on Shortcuts into a new scene (typing runs into one step; Backspace takes back a character).

### 1.20 Pointing, voice and slides (M12c)

- Touchpad: Point with the phone moves the pointer with the gyroscope (turn sideways for left and right, tilt for
  up and down; tremor is dropped); Volume keys sends the PC's own volume keys while the page is open.
- Keyboard: Speak to type uses Android's speech recogniser and types the words on the PC.
- Presenter: big Next and Previous (Page Down and Page Up, which every slide app takes), Start the show (F5), From
  this slide (Shift+F5), End, black and white screen, and a clock from the start; the volume keys turn slides and the
  phone's screen stays on while the page is open.

### 1.21 The PC's media on the lock screen (M12d)

- Settings, Phone: PC media on the lock screen (off by default). When PC goes to the background while the PC plays,
  a media card shows what plays on the PC (title, artist, app, cover) with previous, play or pause and next, on the
  lock screen and in the shade. It follows the PC's live state and goes away when the app opens, when the card is
  swiped away, after 10 minutes with nothing playing, or after 2 minutes without reaching the PC.

### 1.22 Microphone, night limit, media sleep timer and seeking (M13a)

- Microphone: the default recording device's mute and level, and which device is the default
  (`PUT /v1/sound/mic {volume?, muted?}`, `PUT /v1/sound/mic/input {id}`; `sound.mic` in the state). Scenes gain
  Mute and Unmute the microphone.
- Sound profiles: Save the sound as a scene keeps the output, volume, mute and microphone mute as a scene.
- Night volume limit: from a time to a time (the window may cross midnight) the PC keeps its volume at or below a
  level, turning it down whenever it goes above (`PUT`/`DELETE /v1/sound/night-limit {from, to, max}` in minutes
  after midnight; `nightLimit` in the state; kept by the service in `night-limit.json`).
- Media sleep timer: after 15 to 120 minutes (the agent takes 1 to 240) the PC fades the volume over 30 seconds,
  pauses what plays and puts the volume back (`PUT /v1/media/sleep {minutes}`, `DELETE`; `mediaSleep` in the state).
- Seeking: a media session that tells its timeline shows where it is and a slider to seek
  (`positionMs`, `durationMs`, `updatedMs`, `canSeek`; `POST /v1/media {action: "seek", positionMs}`).
- Fixtures: `state.json` (mic, timeline, nightLimit, mediaSleep), `mic-request.json`, `media-seek.json`,
  `night-limit.json`, `media-sleep.json`.

### 1.23 On the PC screen, speech, reminders and the alarm (M13b)

- Message: text up to 300 characters shows in a window in the corner of the PC's screen, above the timer's place,
  until Close; several queue with "N more" (`POST /v1/message {text}`; 503 when nobody is signed in).
- Speech: the PC reads text aloud through its default output in an installed Windows voice for the text's language
  (Ukrainian letters ask for a Ukrainian voice, other Cyrillic for Ukrainian or Russian, the rest any voice);
  without one it answers 409 with where to add it (`POST /v1/say {text}` returns `{voice}`).
- Reminders and countdowns: up to 20, at most 7 days ahead, kept by the service in `reminders.json`
  (`POST /v1/reminders {text, atUnix, countdown}` returns `{id}`; `DELETE /v1/reminders?id=`; `reminders` in the
  state). A countdown shows at once and counts down, chiming at zero; a reminder shows at its time. One due while
  nobody is signed in waits for sign-in, and is dropped when 12 hours late.
- Scenes gain Show a message, Say aloud, Play (only plays, waiting up to 30 s for an app to offer media) and Raise
  the volume slowly (from where it is to a level over two minutes, every 2 s).
- Alarm: Make an alarm opens a new scene at 7:00 on weekdays: wake the PC, sign in, volume 5 %, play, raise to
  40 %. The phone's exact alarm runs it, so the PC wakes by Wake on LAN as for any scheduled scene.
- The phone's page On the PC screen (Control, Sound group, and search) holds the text field, Show on the PC, Say
  aloud, one-tap countdowns (1 to 60 minutes), Remind me at a time and the waiting list (a tap removes one). These
  need agent 1.14.0; with an older one the page says so.
- Fixtures: `state.json` (reminders), `message.json`, `reminder.json`.

### 1.24 Listen on the phone (M13c)

- Control, Sound, Listen on the phone starts playback of the default Windows output on the phone. The phone
  remembers the optional "Mute the PC while listening" setting, off initially. Stop from this page or the
  notification. Audio focus loss, unpairing, sleep, a lost connection or logging out also ends playback.
- Agent 1.15.0: paired GET /v1/audio (add ?mute=1 for temporary mute). HTTP 200, no content length. Each frame
  is a little-endian u32 sample rate, u32 byte length and 20 ms of signed 16-bit little-endian stereo PCM.
  Fixture: audio.hex. The rate can change between frames when the PC changes output.
- The helper uses WASAPI shared loopback only while requested. First listener starts capture, last stops it.
  Only endpoints muted by capture are unmuted on release. No audio is stored.

### 1.25 Night light schedule (M14, item 32)

- Schedule on the Screen tab. Agent 1.16.0 keeps two different minutes after local midnight. Applies the current
  setting at setup and after sign-in, then switches at each boundary on the 30-second power tick. A manual
  override lasts until the next boundary. Turning off the schedule leaves the current light unchanged.
- PUT or DELETE /v1/display/night-schedule. State nightSchedule, fixtures night-schedule.json and state.json.

### 1.26 Physical monitors (M14, items 29, 30 and 124)

- Screen, Monitors reads each connected display through DDC/CI when opened, on Refresh and after a change.
  Brightness and contrast use the monitor's own ranges. Video input lists the reported ports. Sleep applies
  only to that display and requires reversible standby or suspend. The Screen switch still affects all displays.
- Agent 1.16.0, signed-in session. GET /v1/monitors lists physical displays. PUT /v1/monitors takes id, control
  (brightness, contrast, input or sleep) and value (native level, port code, 1 to sleep or 0 to wake).
  Fixtures are monitor-ddc.json and monitor-ddc-set.json. An unsupported control is omitted from the page.
  A switched or sleeping display may need its physical buttons to return.

### 1.27 Display modes (M14, items 31 and 34)

- Display modes on Screen changes resolution, rotation and display scale on the main Windows display. Projection offers PC screen only, Duplicate, Extend and Second screen only when a second display is connected. Windows tests a mode before applying it. Keep changes confirms a preview within 20 seconds. Revert, a timeout or disconnection of the tray helper restores the previous configuration.
- `GET /v1/display/modes` returns current settings, resolutions, available scale steps, projection and any active preview. `POST /v1/display/modes` returns the same state after one change. Actions are `resolution {width,height}`, `rotation {degrees}`, `scale {percent}`, `projection {mode}` or `confirm {id,keep}`. Fixtures are `display-modes.json`, `display-modes-change.json` and `display-modes-confirm.json`. Requires agent 1.16.0.

### 1.28 Mirror, screenshots, recording and text (M14, items 26, 28, 35 and 125)

- Screen > Mirror shows the main display or one visible, unminimized window. The paired phone requests one JPEG
  at a time, only while the page is visible. Tap to click starts off and turns off on changing the source.
  A tap outside the picture or on a covered part of the selected window sends no click.
- Save screenshot takes a fresh full-size JPEG for Pictures/PC. Read text runs Windows OCR on a fresh full-size
  image and shows selectable text. Record video saves the live preview without audio as an MP4 in Movies/PC.
  Stop, leaving the page or app, or a lost connection ends recording. The phone never resumes it automatically.
- Agent 1.16.0 requires an active, unlocked session. POST /v1/mirror accepts actions windows (IDs and titles),
  frame (window, full, returns image/jpeg), tap (window and x, y in 0 to 65535 inclusive, returns 204) and ocr
  (window, returns text). An empty window ID selects the primary display. Fixtures are mirror-windows.json,
  mirror-frame.json, mirror-tap.json and mirror-ocr.json.

### 1.29 Desktop wallpaper (M14, item 36)

- Screen, Wallpaper picks a local photo on the phone. A preview precedes Set wallpaper, which applies it to all
  PC displays using Windows' current fit. A signed-in helper and agent 1.16.0 or newer are required.
- PUT /v1/display/wallpaper accepts image/jpeg bytes up to 2 MiB, 4096 pixels per side and 9 million pixels.
  The phone resizes before upload and sends only a recompressed image. The helper checks the JPEG, stores it
  under its own local app folder and changes the desktop picture. The protocol fixture wallpaper.b64 contains
  a base64-encoded 16 by 9 test JPEG. No file name, path or URL is accepted.

### 1.30 Color and sync (M14, item 146)

- Screen, Color and sync shows the main display's active SDR or HDR profile and lists its assigned ICC profiles.
  A tap selects one. Refresh reads it again. NVIDIA G-Sync and V-Sync preferences and variable refresh status
  appear when the installed driver provides them.
- Agent 1.16.0. GET /v1/display/color, PUT with monitor, hdr and profile. Fixtures display-color.json and
  display-color-change.json. The helper checks monitor name, HDR state and the live profile list before applying.

### 1.31 Control away from home with PC Relay

- Pair both devices at home. With both apps updated, open PC on home Wi-Fi with the computer awake. Settings >
  Away from home shows the result. A relay without control support still handles Wake and the awake check.
- After reading the paired Windows state directly, the phone sends PUT /v1/control/target to the relay on the LAN
  (relay-target.json). Only the paired phone can set a private numeric IPv4 address, port 47600 and a PC fingerprint.
  Refresh the binding at home after a DHCP change. Forgetting or replacing the phone drops live sessions and the binding.
- On an outside connection the relay requires the paired client certificate and a separate relay bearer token.
  GET /v1/control with Upgrade pc-control and Pc-Fingerprint opens the bound target. A 101 switches to a byte stream.
  No target address is accepted from outside. The phone checks the Windows certificate again inside the stream and
  only sends Windows credentials inside this TLS session. The same path carries events, input, audio and ordinary calls.
- Use the existing router forward to PC Relay. Windows keeps its current firewall rule and needs no new API.
  An awake PC may still be unreachable if the relay loses power or Wi-Fi, or the public address changes.

### 1.32 Open windows and snap layouts (M15, items 38 and 39)

- Apps > Open windows lists titled windows on the active desktop, including minimized ones. Open a row to
  focus, minimize, maximize, restore or close it. Close asks once, then sends a normal close request. The app
  on the PC can still prompt for unsaved work. Windows can refuse focus or changes to elevated windows.
- Resizable windows can take either half or any quarter of the display's work area. On an extended desktop,
  Move to centers the window on another display. Windows still enforces each app's minimum size.
- Agent 1.17.0 requires an active, unlocked session. GET /v1/windows lists windows and displays. POST /v1/windows
  takes id, action and a monitor ID for move, then returns a fresh list. The phone refreshes every three seconds
  while either page is open. Fixtures are windows.json, windows-snap.json, windows-move.json and windows-close.json.

### 1.33 Processes and priorities (M15b, items 40, 56, 90 and 139)

- Apps, Processes and System, Top processes open a snapshot of processes belonging to the unlocked Windows user.
  Refresh samples CPU across all logical processors for 350 ms and reads working set size. Sort by CPU or memory,
  show just windowed apps with unresponsive ones first, or search by executable name or PID.
- The priority choices are low, below normal, normal and above normal. A confirmed close asks the app's visible
  windows to close. Only a process with a window Windows still flags as unresponsive may be forcibly ended,
  after separate confirmation. To keep a game open, select it, review which other apps to close and confirm.
  Only selected processes from that snapshot receive a close request. The game and same-named processes stay.
- Agent 1.17.0. GET /v1/processes, POST with priority, close, endHung or closeOthers. Fixtures processes.json,
  process-priority.json, process-close.json, process-hung.json and process-others.json. The helper checks session,
  token owner, elevation, process creation time and critical status. It excludes Windows and PC Agent itself.

### 1.34 Startup apps, services and scheduled tasks (M15c, items 41, 42 and 151)

- Apps, Windows lists this user's Run entries and Startup folder, the local Windows services and the user's
  visible scheduled tasks. Search matches a name or state. Every change asks for confirmation, then reads again.
- Startup uses Explorer's per-user approval setting for existing entries. A format the helper does not know
  stays read-only. The service list allows Start and Stop where the signed-in user has access and the service
  accepts it. PC Agent itself is read-only. The task list uses interactive tasks for the signed-in account
  without elevation. Only ready tasks that allow on-demand execution can run, with no extra arguments.
- GET /v1/startup, /v1/services and /v1/tasks list items with id, name, detail, state and an optional action.
  POST to the same route with id, action and confirmed=true to request the action. The user session helper checks
  current availability again. Requires PC Agent 1.17.0. Fixtures are startup.json, services.json, tasks.json,
  startup-action.json, service-action.json and task-action.json.

### 1.35 Open on PC (M15d, items 37, 43, 44 and 45)

- Apps > Open on PC opens a web or video link once. Six profile folders and the Windows Game Mode
  [settings page](https://learn.microsoft.com/en-us/windows/apps/develop/launch/launch-settings) can also be
  saved as buttons. The owner changes Game Mode on that page. Launch > Program accepts Start menu shortcuts
  for games including Epic and GOG, and commands the owner has already defined on Windows.
- POST /v1/launch/open accepts a web link or one of the seven listed places. The helper resolves folders in
  the user's profile. Agent 1.17.0. Fixtures launch-open.json and launch-place.json.

### 1.36 Clipboard and selected text (M16a, items 46, 47, 154 and 155)
- System > Clipboard previews plain text in a temporary editor. The owner explicitly reads either clipboard,
  takes the selection in the focused PC app, or shares text from Android. Sharing text/plain opens a draft.
  Copy to PC and Copy to phone are separate actions. Links and file references are never opened.
- Save text adds a distinct entry to local history, newest first, with a limit of ten. The phone seals history
  with the Android Keystore key. Show history, Hide history and Clear history control it. Forgetting the PC
  clears it too. Leaving the page or app clears the draft and stops speech. Read aloud uses a matching
  installed offline voice on the phone. Stop reading interrupts it.
- Paired POST /v1/clipboard needs agent 1.17.0 and a signed-in, unlocked desktop. Actions read and selection
  return 200 with text. Action write takes text and returns 204. Use 1 to 8192 UTF-16 code units, no NUL.
  The helper uses Unicode clipboard text and UI Automation text selection, rejecting password fields and
  unsupported controls. Taking a selection sends no keystrokes and leaves both clipboards intact.
  No background collection or automatic copying. No clipboard text in state, events or agent files.
  Fixtures: clipboard.json, clipboard-selection.json and clipboard-write.json.

### 1.37 Files on the PC (M16b, items 48, 50, 51, 126, 142, 143 and 158)

- System > Files lists fixed local drives, the last download, Downloads, Recent files, Screenshots and Videos.
  Open a file with an Android viewer through a temporary read-only URI, or save it to Downloads/PC.
  Screenshots can be saved to Pictures/PC. Viewing and playback require a compatible Android app.
- Agent 1.17.0 requires an unlocked user session. POST /v1/files accepts list, read and recycle. The helper
  issues temporary IDs scoped to one phone. List pages contain at most 60 items. A read transfers up to
  256 KiB starting at the requested offset. Viewing large videos over the relay depends on network latency.
  Only individual files directly in Downloads offer recycling, after confirmation. Hidden, offline, system
  and reparse entries are excluded. See files.json, files-list.json, files-read.json and files-recycle.json.

### 1.38 Storage cleanup and daily backup (M16c)

- System > Storage cleanup can check the Recycle Bin, recycle visible .tmp files at least seven days old
  directly in the user's Temp folder, or scan the largest direct subfolders of the standard profile folders.
  The scan stops after 150000 entries. The helper rechecks the selection before recycling. Emptying the
  Recycle Bin is permanent and includes all drives. Every destructive action requires confirmation.
- Daily backup copies one local profile folder to a different local volume at the chosen PC time while
  signed in. Full copies accumulate. A failed copy keeps its .partial directory. The phone can run now,
  change the schedule, see the result or stop future copies. The helper never overwrites a previous copy.
- GET and POST /v1/cleanup and /v1/backup require an unlocked user desktop and agent 1.17.0. Fixtures
  cleanup.json, backup.json, cleanup-action.json and backup-action.json.

### 1.39 PC health (M17)
- The System tab links to PC health from agent 1.17.0. Live monitoring gains optional NVIDIA fan target
  (percent), board power (milliwatts) and hardware or software thermal slowdown. A daily and 30-day cost
  estimate in UAH uses the owner's tariff and assumes the current GPU draw stays constant. Only the GPU
  is measured. Live uptime, load, memory, network and volume space follow the existing monitor stream.
- The service keeps the latest 1440 UTC minute averages in memory, only sampling while a phone listens.
  Paired GET /v1/health returns the graph snapshot, physical drives and the latest Windows System error
  and shutdown request or unexpected restart. Open or refresh the page to update them. The hour graph
  bins each minute, the day graph each 24 minutes. Missing readings leave gaps. Restart clears the series.
- Windows storage queries report SMART failure predictions or NVMe critical warnings. Temperature, endurance
  used and powered-on hours appear only when reported. Unsupported SMART status stays unknown.
- Optional Android notifications while connected cover GPU heat from 85 °C, thermal slowdown, less than 5 %
  free on a volume and file saves on the phone. While the app is open, alerts also report a connection loss
  or return. A failed connection alone cannot determine a sleep or wake reason. No new background polling.
- Protocol examples are health.json and gpu-sensors.json. The older monitor.json stays valid.

### 1.40 Games (M18, items 83, 84, 88, 89 and the Windows settings in 135)

- Apps, Games lists local Steam games and pending downloads across library folders. The active Steam account's
  local playtime and last played date appear when available. Progress reflects the latest Steam manifest,
  including the installation stage. The open page refreshes every 15 seconds during downloads or time tracking.
- Downloads offers opt-in phone notifications. Android schedules checks at 15 minute intervals, which it can
  defer. The PC must be reachable and unlocked. A pending game becoming ready or a changed installed build
  triggers a notification. The first snapshot is the baseline.
- Time counts the foreground executable every five seconds only after opting in. Lock or five idle minutes
  pauses sampling. The helper keeps totals only in memory until disabled, the last phone is unpaired or the session ends.
- Save current settings per game on this phone. Play with profile applies the saved refresh rate, HDR,
  sound output and microphone mute state, where available, then launches the installed Steam game.
  Settings persist after play. A failure stops the sequence and earlier changes may remain.
- Agent 1.17.0. GET /v1/games returns games.json. POST accepts game-launch.json or game-time.json.
  Only an unlocked helper may read the library or launch a ready game by its numeric ID.

### 1.41 PC devices (M19a, items 102, 103, 105 and 107)

- System, PC devices reads the signed-in session's active displays, audio inputs and outputs, default routes,
  saved classic Bluetooth devices and local printer queues. Printers show status and job count. The owner
  can change the default printer. No print data or Bluetooth addresses go to the phone.
- Bluetooth audio outputs with a driver that reports support for the one-shot connection properties offer
  Connect or Disconnect. The driver acknowledges a request. Refresh checks the resulting device state.
  Other devices stay read-only. No pairing, radio changes or device removal.
- On systems reporting a UPS, Windows supplies system battery charge and estimated runtime where available.
  The active plan's critical battery action can be set to shut down or, where supported, hibernate. Editing
  requires mains power. The setting affects all batteries in that power plan. Windows carries out the action
  at its existing critical threshold even if the phone disconnects.
- GET /v1/devices returns audio, bluetooth, ups, printers and displays. A null section means it could not
  be read. POST /v1/devices requires id, action and confirmed=true. The helper resolves the current item
  and feature again. Requires PC Agent 1.17.0. Fixtures are devices.json and devices-action.json.

### 1.42 Desktop and Windows tools (M20 and M21)

- System > Connection check shows the paired agent, desktop, Wake, PC Relay configuration, Tailscale,
  audio and display status. The helper reports IPv4 interfaces. Center pointer moves the cursor to the
  center of the primary monitor. Windows tools chooses light or dark for the user and opens selected
  [Windows Settings pages](https://learn.microsoft.com/en-us/windows/apps/develop/launch/launch-settings).
  Do not disturb and the automatic gaming rule read and toggle a matching visible control in Windows
  Settings via UI Automation. Expand the automatic rules on the PC first. An unavailable control, a
  different foreground window or an unrecognized name prevents the change. See focus.json and 1.48.
- GET /v1/audit shows the last 100 authenticated change requests in memory for this service session,
  including failed changes, without request bodies or query strings. Pairing and live streams are excluded.
  Settings > Wake another device sends a magic packet through the paired relay for a unicast MAC address.
  GET /v1/desk reads current adapters and Omni. POST selects an advertised preset, centers the cursor,
  sets a theme or opens one of the fixed Windows Settings pages. Agent 1.17.0 requires an unlocked desktop
  for /v1/desk. Fixtures are desk.json, audit.json and omni-bridge.
- The helper checks the Omni pipe server's Windows user, elevation and session before writing one JSON
  line per connection. Send action state for the current report. An advertised change uses action set,
  group and value, expects ok true and reads a fresh report. Each reply is limited to 64 KiB. Omni must
  implement this protocol before the controls appear. Offline, each group shows Needs Omni on the PC.
- Dashboard keeps the screen on with live measurements and pinned scenes. Couch remote controls media
  and volume. Away mode shows the connection route and offers lock, screen off and speaker mute.
  Lock and mute requests a lock even if muting fails. Lock when I leave uses a scene triggered by leaving
  home Wi-Fi. Android can defer detection, and the phone needs an available route to the PC.
- Settings > Transfer settings exports plain JSON for scenes, shortcuts, pointer speed and two sound
  preferences, health alerts, Steam profiles and Steam alerts. Watch and Auto require fresh opt-in.
  Files may contain private scene text. They exclude pairings and clipboard history. Review
  before replacing. Imported scenes receive new IDs and their schedules and automatic triggers stay off.

### 1.43 Streaming and transfers (M19b, items 92, 93 and 127)

- Apps, Streaming and transfers offers Discord voice, OBS Studio and qBittorrent. The PC must be unlocked.
  Each change requires confirmation. Refresh reads current controls from the app.
- Discord shows the microphone, deafen and leave-call controls that Windows can access. OBS offers recording,
  live streaming and scene selection. Keep the app window and relevant docks visible. Recognized labels are
  English and Ukrainian. In Studio Mode, scene selection changes the preview. OBS prompts stay on the PC.
- qBittorrent 5 shows the latest 100 transfers with progress, download and upload rates. Start and Stop
  operate only on listed transfers. The existing local Web UI must allow requests on 127.0.0.1 port 8080.
  The helper does not sign in, change permissions, follow redirects, add torrents or delete files.
- GET /v1/studio/discord, /v1/studio/obs and /v1/studio/qbt return items. POST to the same path with id,
  action and confirmed=true. The helper checks the current controls or transfer again. Requires PC Agent
  1.17.0. Fixtures are studio-discord.json, studio-obs.json and studio-qbt.json and their action requests.

### 1.44 App activity and Windows Update (M17, items 138 and 60)
- System > Camera and microphone reads the signed-in user's Windows capability activity records only when
  the page opens or is refreshed. Paired GET /v1/privacy requires an unlocked desktop. The helper checks
  camera and microphone records for a start since boot with a zero stop time. Reports can lag, miss apps
  or remain open after a crash. These records do not prove whether a sensor is physically active.
  Only the app name and start time are shown, with up to 50 apps per device. A missing list means unknown.
  No media capture, permission changes, background polling, file paths or history storage.
- System > Windows Update reads the PC's local update catalog, reboot requirement and ten most recent
  results on request. Paired GET /v1/updates uses an offline Windows Update Agent search with automatic
  agent upgrades disabled. It lists up to 40 visible pending software and driver updates and the total.
  The cache can be stale. The report distinguishes unavailable data from an empty list and performs
  no online search, download or installation. Both pages require agent 1.17.0.
  Protocol fixtures are privacy.json and updates.json.

### 1.45 Power restoration (M19, item 104)

- Power, More describes the firmware's optional startup after mains power returns. The owner sets it in UEFI.
  The app cannot read the board's setting. Restart into UEFI keeps the existing confirmation.
- With PC alerts enabled and the app open, PC health reports a Windows change to battery power and the
  return to mains. A loss of connectivity alone cannot prove a power cut. The optional monitor.mains
  boolean is included when Windows knows the source. Requires PC Agent 1.17.0. Fixture is mains.json.

### 1.46 Game tools and custom commands (items 37, 43, 45, 87, 91 and 135)

- Apps, Game tools lists games from complete Epic manifests and GOG registrations with a local executable
  under the install directory. GOG launches directly. Commands lists trusted Windows .lnk files the owner
  places in %LOCALAPPDATA%\PC Agent\Commands. Each launch needs confirmation. A fresh lookup checks the
  identifier, including shortcut file contents. No executable path or command arguments arrive from the phone.
- Game Mode opens the Windows Settings page. A visible, enabled, unambiguous Game Mode switch in the Settings
  process can be read and changed while that page stays in front. The helper checks the resulting toggle state.
- Stats takes a two-second sample of the current user's foreground app with the optional PresentMon 2.x
  console executable in Program Files\PresentMon or Program Files\PC Agent. FPS, mean frame interval and
  P99 use the busiest swap chain. GPU frame time appears when reported. Windows trace permissions are required.
  After confirmation, Reset graphics driver sends the Windows keyboard shortcut and reports input acceptance.
- A saved Steam launch profile can mute Discord first. This needs one visible accessible microphone control
  in Discord. A missing or ambiguous control stops launch. A muted microphone stays muted.
- Agent 1.17.0. GET /v1/game-tools returns game-tools.json. POST accepts game-tools-run.json,
  game-tools-reset.json, game-tools-mode.json or a single action of settings or frames. The latter returns
  game-tools-frames.json. Steam profiles use POST /v1/games as in game-launch-discord.json.

### 1.47 Crash reports, event log, translation and update restarts (items 86, 116, 156 and 172)
- System > Event log reads paired GET /v1/journal on entry and refresh. The agent summarizes the most recent
  Windows System and Application warnings and errors (up to 24 per log), five app crashes or hangs and up to
  five stop codes from the latest 16 restart or bug check records. Reports include time, source, event ID and,
  where available, app and module names and the recorded code. No raw XML, dump files, arguments or paths.
  A restart without a stop code is never labeled a blue screen. Records describe reported symptoms and
  do not establish root cause. The service keeps no journal of its own.
- Clipboard > Selected text on PC opens the editable draft. Translate with opens the Android text processor
  chooser with a read-only copy of that draft. The owner chooses an installed translation app. Translation
  availability and processing, including any network use, depend on that app.
- While monitoring is active the PC checks the Windows Update restart flag every 30 seconds. It never runs a
  catalog search in that loop. When true the phone shows a Home reminder, also available on Windows Update.
  Later hides the Home reminder for one hour on the phone and leaves Windows scheduling alone. Restart now
  needs confirmation and uses the existing paired restart action. A missing flag means unknown.
- New PC requests and flags require agent 1.17.0. Fixtures are journal.json, updates.json and update-restart.json.

### 1.48 Windows repairs (M20, items 64 and 108 through 114)

- System, Windows repairs shows one job at a time and its last result. Requests require a paired phone, an
  unlocked session and confirmation. Explorer restarts in that session only. The service can restart Windows
  Audio, flush the DNS resolver cache, request and verify a System Restore point, scan the system NTFS volume
  online or retrim that volume. The tools have fixed arguments and use Windows system paths.
- Only physical Ethernet and Wi-Fi interfaces are offered. Enable an interface or switch one off for five
  seconds. Before a cycle starts, a separate recovery process must confirm it is ready to enable the same
  interface after twelve seconds. Both paths retry. A missing or unsupported device may require local help.
- Check for updates asks Windows Update Agent to search online. Up to 500 results are inspected. Only
  software and NVIDIA display drivers without new license prompts or required interaction are offered.
  Confirm a single listed title to download and install that exact revision. No forced restart or policy
  changes. Pause and schedule remain in Windows Settings.
- GET /v1/repairs reads active, last, drive, adapters and eligible updates. POST /v1/repairs takes action,
  confirmed=true and an opaque listed id only for install, cycle or enable. Jobs continue after disconnect.
  Requires PC Agent 1.17.0. Fixtures are repairs.json, repairs-dns.json and repairs-install.json.

### 1.49 Network tests, recap and self-test (items 58, 82, 136, 137, 160 and 163)

- Paired POST /v1/network accepts one action per call. PC Agent 1.17.0 runs a single check at a time.
  The local action reports up to 96 private IPv4 neighbors with hardware addresses. Reachable and cached
  entries are separate. No network scan occurs. An example response is in network.json.
- The traffic action samples up to 256 established non-loopback IPv4 TCP connections for a second. Windows
  extended statistics are enabled for the sample on connections that need them, then disabled again.
  The phone reports sampled and eligible counts plus the 24 busiest PIDs in bytes per second. UDP, IPv6,
  local loopback and connections that disappear during sampling are outside the measurement.
- Ping takes one public IPv4 address in ip. The PC sends five ICMP echoes and returns sent and an array
  of successful round-trip times in ms. A missing reply can indicate filtering. Speed makes one 8 MiB
  HTTPS download from speed.cloudflare.com with redirects, cookies and authentication disabled. The
  measured time includes connection setup. Each test starts only on a tap. Starts are at least 5 seconds apart.
- While you were away combines Windows errors, crashes and power history since the last successful check
  for this pairing, up to 32 recent events. The first check covers a day. Source logs can be incomplete.
- Self-test makes read-only API calls for the service and desktop capabilities and checks the JSON responses.
  It reports individual errors without issuing power, repair, input or launch requests. Hardware operation
  and external services still need a real device test.

### 1.50 Pixel Watch controls (item 78)
- Settings > Phone > Pixel Watch controls is off by default. After the owner enables it and allows notifications,
  Android posts a dismissible notification on the phone. Wear OS can mirror it to paired watches when the
  companion app allows notifications from PC. No separate watch app, background polling or automatic enable.
- Three explicit authenticated notification actions ask the paired phone to Wake, Lock or Mute. Wake uses the
  existing local magic packet or the paired relay without automatic sign-in. Lock and Mute use the phone's
  existing pinned PC connection. No credentials, addresses or PC name are included in the notification.
- Dismissing the notification or turning off the switch revokes its actions. Forgetting or replacing the PC
  invalidates old buttons. The phone must be reachable, and Android can require an unlock for actions.

### 1.51 Camera Roll (item 106)

- Files, Camera Roll lists local photos newest first. Ask to open Camera sends a request to the unlocked
  PC. The default answer is No. If accepted on the PC, Windows opens its visible Camera app. The user
  takes the photo there. PC Agent never operates the shutter or changes camera permissions.
- Refresh Camera Roll, select a photo, then open it or save to the phone gallery. Camera Roll uses the same
  local file checks, per-phone IDs and bounded reads as 1.37. It offers no recycling or automatic download.
- Agent 1.17.0. POST /v1/files with files-camera.json acknowledges a request with 204. Listing with
  files-camera-list.json returns files-camera-roll.json. Taking a photo is a separate action in Windows.

### 1.52 Android Auto audio (item 79)
- Settings > Phone > Android Auto audio is off by default. When enabled, the phone exposes one live PC audio
  item through the platform media browser. The browser checks the Android Auto package, caller UID and
  system installation on browse and playback requests. It offers no PC controls other than live audio.
- Connecting and browsing never start playback. Play starts the existing foreground audio stream, including
  the owner's mute preference. Pause and Stop close it. Disabling access, unpairing or destroying the browser
  stops a stream it started. Car playback needs a paired, unlocked PC, a default output and agent 1.15.0.
- All output goes to the car, including private audio. Visibility depends on Android Auto's app eligibility
  and installation rules. No separate car APK or new server route is needed.

### 1.53 Local input tools (M20, items 121 and 122)

- Windows tools can request a cleaning pause or a short pointer demonstration. Confirm on the phone,
  then press F8 on the PC keyboard in the foreground notice within 20 seconds. Esc or closing cancels.
  A physical keyboard input event is required. There is no remote approval command or elevated fallback.
- Where Windows allows BlockInput, cleaning releases after nine seconds. Ctrl+Alt+Del releases immediately.
  A visible notice stays on the PC. The pointer demo makes one short horizontal pass, stops on manual
  movement or loss of focus, never clicks and cannot run continuously.
- POST /v1/desk requires cleanInput or pointerDemo and confirmed=true. No other fields are accepted for these
  requests. The optional inputTool field reports the latest local status on refresh. Requires PC Agent
  1.17.0. Fixtures are clean-input.json and pointer-demo.json.

### 1.54 The phone's camera for Omni (owner, 2026-12-23)

- Every lens of the phone (ultrawide, main, telephoto, front) is a camera in Omni on the paired PC, and through Omni one for every
  Windows program. The owner pairs nothing for it: Omni puts a pairing (`camera.pair`, a 256-bit key and the PC's name) into its
  bridge state (1.12), the phone reads it with GET /v1/desk over the pinned connection each time the app comes to the front at home,
  and keeps it sealed like the token. An older Omni, or none, changes nothing on the phone.
- The app has no page for it. Settings > Phone > Camera for the PC says how it stands and turns it off. Everything else is in Omni:
  lens, size, zoom, brightness, light and where to focus.
- The camera is on only while Omni watches. A foreground service waits meanwhile, with the app closed and the screen off, on TCP and
  UDP port 47650, and answers only a caller that proves the key. It holds no wake lock while it waits; on a charger it also listens
  for Omni's search with the screen off. Everything on the line is sealed with AES-256-GCM. It never leaves the home network.
- Android lets only a service that began while the app was in front have the camera. So after a restart of the phone or an update of
  the app the owner opens the app once; a quiet notification says so. This cannot be avoided by an app from outside the system.
- A camera of several lenses is opened as one and shared out by zoom, as Android and the makers do it. Another lens begins the camera
  anew, about half a second: with the zoom alone the owner's Pixel went on seeing through the main one. The middle of a sensor, which
  phones list as a camera of its own, is no lens. Near by or in the dark a phone may take the main lens for the telephoto one; the phone tells Omni which
  lens really sees. Focus is always automatic; a place chosen in Omni's picture is what it then keeps sharp.
- No agent change: any agent from 1.17.0 passes Omni's state on as it is. Fixture: omni-bridge/state.json.

### Later, at the owner's word

The remaining multitool features follow PLAN.md. The virtual display driver needs the owner to approve the demo. Anything with a desktop interface (peripherals,
lighting, fans, overlay) belongs to Omni in DKurocl/library, not here.

## 2. The phone app

- **Pair** (first start, and from Settings): Scan the QR code shown by the PC (camera, as Library scans its QR),
  then "Pair with <PC name>?". One PC is paired at a time.
- **Bottom bar** (M10a): Home, Control, Screen, Apps, System, each its own scrolling page that keeps its scroll
  while the others show and when a page opened from it comes back; Back on another tab goes to Home first.
- **Home**: the PC's name and state ("Online at home", "Online through Tailscale", "Asleep or off", "Checking",
  "Locked", "At the sign-in screen"), Wake when it is not up, Sign in or Unlock when the tile shows; then Power and
  Timer. **Control**: Media, Sound (volume, mute, output, app volumes), Touchpad and Keyboard. **Screen**: the
  display. **Apps**: Launch. **System**: monitoring and PC info. Another tab shows the status card only when it
  stops that tab working (the PC is not up, or nobody is signed in).
  When the PC is not up, the groups it cannot serve are not shown (no stale values shown as current).
- **Timer**: action, then in N minutes or at a time, then Start.
- **Sound output**: a choice page of the outputs.
- **Settings**: the paired PC (name, home address, Tailscale address, MAC), the agent's version, Unpair, licences.
- **Quick Settings tile "PC"**: shows Online or Asleep or off; when the PC is not up, a tap sends Wake; when it is
  up, a tap opens the app.
- State refreshes while the app is open (a live stream from the agent, section 3); nothing runs in the background
  except the explicitly started services described above. The tile asks only when it is visible.
- Haptics, motion, light and dark, 200 % font: as FAMILY-STYLE says. Every screen and state (not paired, checking,
  asleep, online, timer running, nothing playing, several media sessions, Wake not set up) is in `GalleryTest`.

## 3. Pairing and connection

- **QR**: the tray helper's Pair a phone window shows a QR code holding: format version, PC name, home address and
  port, Tailscale address (when the PC is on a tailnet), the Ethernet MAC and the home network's broadcast address
  (for Wake), the certificate's SHA-256 fingerprint, and a one-time pairing secret (128 bits, valid 5 minutes, one
  use). The window shows the same as text for checking, and a countdown.
- **Pairing**: the phone connects, checks the certificate against the fingerprint, sends the secret and its own
  name; the agent returns a device token (256 random bits). The phone keeps the token encrypted with an Android
  Keystore key, excluded from backup and device transfer; the agent keeps only its SHA-256. Wrong secrets are
  limited to 5 a minute.
- **Finding the PC**: at home, DNS-SD on the local network (`_pcagent._tcp`, registered with Windows' own DNS-SD
  service) gives the current address, so a changed DHCP address does not break anything; the last address is
  tried first. Away from home, the Tailscale address from pairing. The phone needs the Tailscale app connected;
  PC does not talk to Tailscale itself.
- **Transport**: HTTPS (TLS 1.3 only) with the agent's self-signed certificate pinned by fingerprint; every request
  carries the device token. A small JSON API, versioned (`/v1/...`); a server-sent events stream (`/v1/events`)
  pushes state changes (power, timer, volume, outputs, media) while the phone app is open.
- **Unpairing**: from the phone (the agent forgets the token) or from the PC's Paired phones list. A phone whose
  token is refused shows "Not paired any more" and offers Pair.
- The agent listens on one TCP port (47600), allowed by its firewall rule only from the local subnet and the
  tailnet range (100.64.0.0/10).

## 4. The agent on Windows

- **PC Agent service** (`pc-agent.exe`, runs as LocalSystem, starts with Windows, so it answers at the sign-in
  screen and right after Wake): the HTTPS server, pairing and tokens, DNS-SD, timers, Sleep, Restart, Shut down,
  the Wake readiness check, and starting the tray helper.
- **Tray helper** (the same exe in its helper mode, started by the service in the signed-in user's session, and
  started again if it stops): sound, media, Lock, display (1.5), the tray icon with Pair a phone, Paired phones and
  Cancel timer, and the timer's 60 s window. It talks to the service over a named pipe that only SYSTEM and the
  signed-in user can open. When nobody is signed in, the phone shows sound and media as "Sign in on the PC".
- **Install by hand**: `pc-agent.exe install` (run once as administrator) copies itself to
  `C:\Program Files\PC Agent`, registers and starts the service, adds the firewall rule, and turns on the
  adapter's wake settings; `pc-agent.exe uninstall` removes the service, the rule, the program and its data, and
  leaves the adapter's wake settings on (they are Windows' own and harmless). Data (certificate, key, token hashes,
  timer) lives in `C:\ProgramData\PC Agent`, readable only by SYSTEM and Administrators; the private key is also
  sealed with DPAPI (machine scope).
- **Written for speed and long life**: own code over libraries where that is small (the HTTP/1.1 server, the
  pipe protocol, the QR window, Wake), Windows' own APIs through Microsoft's `windows` crate, and a few
  slow-moving, widely used crates for what must not be hand-made (TLS: `rustls`; the certificate: `rcgen`; JSON:
  `serde_json`; QR encoding: `qrcodegen`). No async runtime: one thread per connection is enough for one phone.
  Idle: no timers that wake the CPU, no polling of Windows (sound and media changes come as Windows events).
- **Upkeep**: nothing depends on a web service or an API that changes often. Expected work: none between Windows
  feature updates; the night light format (1.5) is the one part Windows may break.

## 5. Privacy and safety

- Traffic goes directly to the PC or through the owner's paired home relay. No analytics, no backend, no account, no logs of what
  plays.
- Only paired phones can do anything; pairing needs the QR from the PC's own screen.
- Restart and Shut down ask on the phone; every timer can be stopped at the PC.

## 6. Delivery

- PC (phone): signed with the owner key by CI and released as `pc-v<versionCode>` for Obtainium (the pixel-apk
  skill's flow).
- PC Agent: not released. CI builds and tests it on `windows-latest`; it is built and installed on the owner's PC
  by hand.
- CI on GitHub Actions builds and tests both parts on every push to main and publishes phone releases.

## 7. Not in this spec

Library, controlling several PCs, a cloud service, remote desktop with the screen streamed, game tools.
