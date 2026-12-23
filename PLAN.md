# PC: build plan

PC on the phone and PC Agent on Windows, in DKurocl/pc. Order of work and the proof each step needs. A milestone is
done only when its proof is in CI, on the owner's PC or on the phone, never on paper. Ship complete features only.

## Architecture

- `apps/pc`: the phone app, from the pixel-apk skill's `new_app.py` (package `ua.olex.pc`, counter starter,
  icon from `assets/icons/pc`). Platform APIs only, as the skill's library list says: HttpsURLConnection with a
  pinning trust manager, JsonReader and JsonWriter, NsdManager, Android Keystore, TileService, Camera2 with ZXing
  core for the QR (as Library does; the one exception, recorded in `DECISIONS.md`).
- `family`: the owner's kit, copied from the skill and kept in sync.
- `agent`: one Cargo crate for PC Agent, built for `x86_64-pc-windows-msvc` in CI and `-gnu` with the owner's local
  toolchain (both checked). Its modules:
  - `proto`, `http`, `link`: the API types, the QR payload, the HTTP/1.1 parser and writer, the pipe messages. No
    Windows code; tested on any OS.
  - `agent`, `pairing`, `timer`, `tls`, `server`: pairing, tokens, rate limit, timers (with an injected clock), the
    router, TLS and the server; every Windows call behind a trait, with fakes for tests.
  - `win`: the Windows side: service control, session launch of the helper, named pipes, power, Wake settings,
    audio (MMDevice, endpoint volume, policy config), media (GlobalSystemMediaTransportControls), DNS-SD, firewall,
    DPAPI, tray and the two small windows.
  - `main`: the one exe (`service`, `helper`, `install`, `uninstall`, `console` for checks).
- `protocol/fixtures`: JSON requests, responses and event lines, plus QR payloads, read by both the Rust and the
  Kotlin tests, so the two sides cannot drift apart.

## M0. Scaffold and delivery

- Copy the pixel-apk skill to `.agents/skills/pixel-apk/` and `docs/FAMILY-STYLE.md`; AGENTS.md and CLAUDE.md as in
  Library; `apps.json`.
- `apps/pc` from `new_app.py`; `agent` crate with `pc-agent --version` and tests per module.
- CI: the skill's workflows (Android tests, lint, gallery sheet, signed APK, `pc-v<code>` release), plus an agent
  job on `windows-latest` (fmt, clippy with warnings as errors, tests, release build).
- Done when: CI is green on main with a signed APK of the scaffold and the agent built (no release yet).

## M1. Agent core and pairing

- HTTP/1.1 server over rustls, the certificate and DPAPI-sealed key, pairing, tokens, rate limit, the events
  stream, DNS-SD registration, the service, the helper started in the user's session, the named pipe, install and
  uninstall (service, firewall rule, wake settings), the tray with Pair a phone (QR window) and Paired phones.
- Done when: unit tests cover the parser (fixtures, malformed and oversized requests), pairing (expired, reused and
  wrong secrets, rate limit), tokens and unpair; an integration test pairs a Rust client with the server over TLS on
  localhost and checks a wrong fingerprint is refused; on the Windows runner `install`, a status request,
  `uninstall` run and leave nothing behind.

## M2. Controls in the agent

- Sleep, Restart, Shut down, Lock; the Wake readiness check; timers (one at a time, kept on disk, dropped when
  late, +15 min, the 60 s window); sound (outputs, default for all roles, volume, mute, change events); media
  (sessions, now playing with artwork, play/pause, previous, next, change events).
- Done when: core tests drive every endpoint against fakes (timer tests on the injected clock: fire, cancel,
  extend, restart of the service, late after sleep); Windows tests on the runner list audio devices and read the
  media sessions through the real APIs where the runner has them; anything the runner cannot do (sleep, shut down,
  a real headset) is listed for the check on the owner's PC.

## M3. The phone app

- Pair (QR scan, confirm), Home (state, Wake, Power, Timer, Sound, Media), Timer, Sound output, Settings, the
  Quick Settings tile; the client (pinning, token, finding the PC at home and through Tailscale, the events
  stream); Wake packet.
- Done when: every screen and state is in `GalleryTest` (light, dark, 200 % font) and the gallery sheet from CI has
  been looked at; unit tests cover the QR payload, the Wake packet bytes, the client against the shared fixtures,
  token storage, and the state shown for each answer (online, refused token, no answer, sign in on the PC).

## M4. First release

- `pc-v1` signed and released through the Obtainium flow; PC Agent built and installed on the owner's PC by hand.
- Needs the owner: Wake on LAN on and ErP off in the BIOS; for away from home, Tailscale on the PC and the phone.
- Done when, on the owner's phone and PC: pairing; Wake from sleep and from shut down; Sleep, Restart, Shut down,
  Lock; a timer set, extended, cancelled from the phone and from the PC window, and one that runs; output switch,
  volume and mute both ways; media now playing and controls; the same through Tailscale (except Wake). Report in
  Ukrainian: Перевірено, Лише на папері, Не вдалося.

## M5. Display

- Screen off and on, HDR, refresh rate, night light (with its format check), as SPEC.md 1.5.
- Done when: core tests against fakes, the night light format read and written on recorded registry values, and a
  check on the owner's monitor; released as the next `pc-v`.

The owner picked all of these on 2026-12-20. Order: M6 first (it needs no new phone in hand to build), then M5, M7,
M8; each is its own release, tests first as above.

## M6. Wake away from home (PC Relay)

- `apps/relay`: package `ua.olex.pc.relay`, minSdk 30 (the Mi A3 runs Android 11; the one app here below the
  newest Android, recorded in `DECISIONS.md`), signed and released by the same CI as `relay-v<n>` for Obtainium.
  One screen (status and its pairing QR), a boot receiver and a foreground service that serves HTTPS on port 47601
  with a self-signed pinned certificate; the token flow is the agent's. The kit needs minSdk 35, so the relay's one
  screen uses plain Compose Material 3 with the kit's colours copied, recorded as an exception.
- The phone: a Relay row in Settings (scan, forget), and Wake away from home through it.
- Done when: relay tests on the request parser, token check and packet; the phone's relay pairing in its tests and
  gallery; a run on an emulator (relay) waking the PC from the Pixel over Tailscale; released.

## M7. Mouse and keyboard

- Agent: an input stream (one long-lived HTTPS request carrying small binary frames) forwarded to the helper, which
  calls SendInput; Unicode text with KEYEVENTF_UNICODE. Phone: Touchpad and Keyboard pages from the kit.
- Done when: frame encoding and gesture logic tested on both sides against fixtures; checked on the owner's PC.

## M8. Per-app volume and Launch

- Agent: audio sessions (IAudioSessionManager2) in the helper; launch list stored in the data folder; Start menu
  shortcuts and Steam's library read for the picker; links opened with ShellExecute in the user's session.
- Done when: fakes for both in tests, the gallery shows the Apps list and the Launch group, checked on the owner's PC.

## M9. Monitoring and the tray

- Agent: sensors read in the service (load, memory, disks, network) and in the helper (GPU through the vendor's
  public API, device battery through Bluetooth LE and the vendor's HID report where the device has one), only while
  a phone listens on `/v1/events`. Tray: a status window and Copy log (short, full). The tray icon drawn as the
  launcher's monitor with a power symbol.
- Phone: a Monitoring group on Home and a PC info page, from the kit.
- Done when: sensor parsing tested against recorded values, the gallery shows both, checked on the owner's PC.

## M9b. Sign-in and unlock from the phone (owner, 2026-12-20; before M10)

- Agent: credential provider DLL (Rust, COM, ICredentialProvider and ICredentialProviderCredential), installed and
  removed by `pc-agent install` and `uninstall`; password stored with DPAPI, set and cleared from the phone; the
  service signals the provider over a pipe; optional sign in and lock after a phone-started boot.
- Phone: "Sign in" on the Asleep and Locked states, Unlock and Lock buttons, a Settings group to store or clear the
  password, with the Windows Hello note. Gallery screens for each.
- Done when: unit tests for the store and the pipe messages; on the owner's PC a restart through the phone ends at
  the desktop with the helper running, and an unlock from the lock screen works. Ask the owner before each UAC.

## M10-M21. The multitool (owner, 2026-12-20: build all of `docs/IDEAS.md`, strike in practice)

Each milestone: agent, phone and fixtures together, tests on both sides, every screen in the gallery, checked on the
owner's PC where it touches the PC, then a release. Item numbers are `docs/IDEAS.md`'s.

- M10 Navigation and scenes, in four releases: M10a bottom bar Home, Control, Screen, Apps, System, each keeping
  its scroll; M10b scenes, pinned actions and search (69, 75, 77, 170); M10c QS tiles, widgets, launcher shortcuts
  (73, 74, 76), which run scenes from outside the app; M10d schedules and NFC tags (71, 72); M10e triggers home and
  away (70).
- M11 Power plus, in three releases: M11a keep awake, power plan, sign out, switch user, restart into UEFI, the
  timer's warning with Cancel on the phone (4-8), pc-v45; M11b weekly power schedule and "when it goes quiet" (1-3), pc-v47;
  M11c history, wake reasons, sleep blockers (131-133).
- M12 Input plus, in three releases: M12a gestures, full keyboard, paste, layout and lock keys (9, 11, 14, 144,
  145); M12b hotkey panels per app, Stream Deck grid, macros (12, 94, 95); M12c gyro mouse, voice typing,
  presenter, volume keys (10, 13, 15, 17); M12d the PC's media on the phone's lock screen (16).
- M13 Sound plus, in three releases: M13a microphone, profiles as scenes, night limit, media sleep timer, seeking
  (21, 22, 96, 97, 101); M13b speak and message on the PC, reminders and countdowns, alarm that wakes the PC with
  music (98-100, 152, 153); M13c the PC's audio on the phone (24). Loudness (23): Windows offers no API to switch
  it, so it is left out.
- M14 Screen plus (agent 1.16.0, SPEC 1.25 to 1.30): mirror demo with tap control, one window, DDC/CI brightness, contrast and input, HDR, refresh,
  resolution, scale, rotation, projection, per-monitor sleep, colour profile, screenshot and recording, wallpaper,
  OCR (26, 28-36, 124, 125, 146, 147). Item 147 lacks public global switches (see DECISIONS). The virtual monitor (27) after the demo, at the owner's word.
- Combined release, agent 1.17.0. PC Relay uses the existing Windows API through paired TLS (SPEC 1.31).
  M15 through M21 are delivered together. The individual capabilities and limits are in SPEC 1.32 to 1.53.
  The original milestone scope follows. See the delivery notes below for the differences.
- M15 Apps and processes: launch everywhere, windows and snapping, processes, startup, services, game mode, open
  links, custom commands, close all but the game, free memory, Task Scheduler (37-45, 139, 140, 151).
- M16 Files and clipboard: clipboard both ways with history, Share to PC, browse drives, last download, open PC
  files, recent files, cleanup, biggest folders, downloads, screenshots, movies, backup (46-48, 50-52, 126,
  141-143, 158, 162).
- M17 Monitoring plus: graphs, GPU, SMART, network, uptime and errors, updates, hardware, alerts, power draw and
  cost, throttling, mic and camera in use (53-62, 117-119, 138).
- M18 Notifications and games: Windows toasts, while away, downloads, hung app, crash reason, in-game stats screen,
  Steam library and playtime, screen time, GPU reset, launch profiles, ping, speed test (81-91, 135-137).
- M19 Streaming and devices: Discord, OBS, Bluetooth, UPS, power back on, printer, webcam, devices in use,
  torrent client (92, 93, 102-107, 127).
- M20 Fix, Windows and safety: Explorer, audio, network reset, restore point, updates, NVIDIA driver, disks,
  terminal, event log, focus, theme, game silence, panic, input lock, jiggler, find cursor, network state,
  adapter, lock when away, unlock when near (research), audit log, home devices, wake others through the relay,
  selected text, translate (63-67, 108-116, 120-123, 148-150, 154-156, 159, 160).
- M21 Omni bridge and the rest: the bridge (SPEC 1.12) with honest "Needs Omni" cards for lighting, fans and
  peripheral battery; Pixel Watch, Android Auto, second phone, dashboard, couch and away modes, self-test, agent
  update, settings export (78-80, 128-130, 163-165).

- M22 The phone's camera for Omni (SPEC 1.54). Proof: the link's numbers are tested the same here and in Omni, the lenses on a
  made-up phone with three; on the owner's Pixel: every lens, focus, screen off, after a restart.

## M15 to M21 delivery notes

- M15 includes Epic, GOG, Steam, local Windows shortcuts, Game Mode and Task Scheduler. A supported API
  to free standby RAM (140) was not found. No kernel or undocumented calls were added.
- M16 covers local files, clipboard, downloads, space management, backup and media. M17 counts traffic
  for established IPv4 TCP connections. Energy and UAH estimates are for the GPU when its driver reports
  board power. A whole-PC meter is outside the data available to the agent.
- M18 includes activity since last check, game downloads and profiles, Windows errors, crashes and FPS
  samples with a local PresentMon 2.x. Mirroring arbitrary Windows toasts (81) requires a packaged app
  identity and explicit Windows consent for the [notification listener](https://learn.microsoft.com/en-us/windows/uwp/design/shell/tiles-and-notifications/notification-listener).
  The installed Windows service and desktop helper have no package manifest.
- M19 supports the device operations in 1.41, 1.43 and 1.45. Camera Roll (106) uses the Windows Camera
  app and a manual shutter on the PC. Bluetooth connection requests depend on the audio driver.
- M20 uses named, confirmed repairs. The network adapter is automatically re-enabled after a cycle.
  Windows handles update pauses and scheduling. NVIDIA drivers must be offered by Windows Update.
  No arbitrary remote PowerShell terminal (115). The desktop input tools require a person at the PC.
  [Windows Dynamic Lock](https://learn.microsoft.com/en-us/windows/security/identity-protection/hello-for-business/hello-feature-dynamic-lock)
  covers locking only. For unlock (66) keep the existing explicit authenticated sign-in flow.
- M21 includes the Omni client, three phone modes, Watch notification controls, Android Auto live audio,
  additional paired phones, read-only self-tests and settings transfer. Only the owner's paired relay
  handles outside access. Lighting, fan and battery data need the other end of the bridge in Omni.
  A signed agent updater (164) requires signed Windows distribution. This project ships the Windows
  binaries as private build artifacts and keeps installation manual with UAC.
