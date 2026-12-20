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

