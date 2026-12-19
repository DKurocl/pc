---
name: pixel-apk
description: Build, test, sign and deliver private Android utilities and multi-screen Pixel apps for Pixel devices using Kotlin, Compose Material 3 Expressive, a shared owner key and Obtainium. Use for personal Android utilities, Quick Settings tiles, widgets, alarms, Bluetooth accessories and VPN apps, or reviews against the Pixel design reference. Support Codex and Claude, GitHub Actions first, cloud second and Windows CLI third.
---

# Pixel APK

## Rules

Respond in Ukrainian and write app UI in English. Never emit U+2013 or U+2014 in authored text or code. Minimize questions. Label factual conclusions [код], [AOSP], [docs], [медіа], [аналіз] or [не знайдено]. Distinguish source inspection, compilation, emulator tests and physical-device measurements. Record sources and commands. Never promote a handoff claim to a verified fact without evidence. Mark uncompiled examples `verified: ні`. Preserve fixed pins; do not silently downgrade.

## Execution flow

1. Run `python scripts/detect_env.py` (or .ps1/.sh entry point). Read [build.md](references/build.md). Use b for authenticated CI, c for cloud with working toolchain, a for Windows CLI, none otherwise. An offline cache is usable only after an actual offline build succeeds.
2. Run `python scripts/check_versions.py --network`. Check pinned artifacts and embedded Kotlin against the Compose compiler plugin. Stop build on missing versions. Never install Android Studio, WSL or Docker. Bootstrap SDK only with verified archive checksum and license acceptance.
3. Read [family-style.md](references/family-style.md): the look of every owner app, as hard scenarios. `new_app.py` copies the `:family` kit (theme, top bar, rows, switches, morphing bottom bar, FAB, haptics, splash handoff) into the repo and the scaffold already uses it; build every screen from it and never write a second version of a row, a switch, a bar or an icon. If a part is missing, add it to the kit and to `examples/design-lab`, then use it. `scripts/sync_family.py` updates an existing repo's kit. Motion of the bottom bar and of a tab change, measured from Google Clock and Play: [google-motion.md](references/google-motion.md) (tab pages change at once, 56 x 32 dp pill). Before reporting any design work read [google-parity.md](references/google-parity.md): what made an app read as Google's, and the Back, widget and lint traps found on Alerts. Follow [icons.md](references/icons.md) for every app. Use `assets/icons/marks.json` and `--mark` for one shared vector style. For briefs or Gemini Nano follow [nano.md](references/nano.md) and the exact shared components. Add the optional client with `--nano` only on request. Never fork the brief, Ask, settings, gradient or ML Kit client.
   State a one-line specification: task, app name, primary action, persisted state and system features. Default DKurocl/apps, minSdk 35, targetSdk 37. Read [design.md](references/design.md) and relevant sections of [system-apis.md](references/system-apis.md). Keep Nano, App Functions and Shizuku off unless requested.
4. For a searchable collection choose `--starter directory`. For a counter, settings utility or tabbed shell the default is `counter`. Run `new_app.py --root <repo> --name <slug> --title <English-title> --package <id> --offset <integer>`. Refuse overwrite. Preserve package and signer on migration; inspect current xm5/VPN versionCode before setting OFFSET.
5. Implement the task beyond the scaffold. Run `scripts/check_family.py <repo>` and `scripts/check_design.py <repo> --release`. Fix drift in the canonical kit before updating consumers. Design gate: add every screen to `GalleryTest` (light, dark, 200 % font); CI builds one contact sheet (`scripts/gallery_sheet.py`) and no release is made until that sheet has been looked at and attached to the report. Follow [quality.md](references/quality.md): unit, visual, accessibility, platform, cold start/background, lint, baseline profile, R8. Never fabricate goldens, profiles, passing tests or screenshots. Missing gate blocks release.
6. Build, zipalign, sign with existing owner key, apksigner verify and compare certificate SHA-256 against trusted owner record. Use sign_local.sh with passwords in environment variables. Never echo, log, commit or include keys in artifacts. Do not generate a replacement owner key.
7. Deliver only the tested signed artifact. Tag AND title: app-v<versionCode>; Obtainium title regex ^app-. Do not overwrite releases or change repository visibility. Verify downloaded artifact identity and increasing versionCode. Honor review-only requests.
8. Return APK when available and short Ukrainian report: Перевірено, Лише на папері, Не вдалося. Include skipped/failed gates. If blocked, deliver source/workflow and explicitly state no signed APK was produced.

## App constraints

Keep app data local; no analytics or cloud backend. Avoid FGS except task-required services such as active VPN. Encrypt secrets with Android Keystore and exclude cloud backup and device transfer. Handle denied/revoked permissions, disconnected devices and unavailable features.
Use genuine M3E components through `:family`, dynamic color, accessible semantic status and flexible large-font layouts. Never rely only on color. No idle animation loops or stale data disguised as current. Preserve the distinctions between AOSP, proprietary Pixel apps and measured target firmware.

## Portable layout

Keep canonical repository copy in .agents/skills/pixel-apk. Use sync_skill_dirs.sh or .ps1 to create the Claude copy without clobbering existing files. Preserve root instructions and add one pointer line to AGENTS.md and CLAUDE.md. Repository export and ChatGPT installation are separate statuses.

## Designing a screen

For a numeric reference use Pillow and NumPy with the supplied geometry reader. Start with the intended user action. Use the [reference selection and interaction guide](references/screen-reference.md) to choose the screen family, plan its states and tell a device measurement from a kit choice.

Run `python scripts/screen_recipe.py` to list screen types and `python scripts/screen_recipe.py settings` for the compiled Kotlin usage and the rules for that screen. The examples and guide resolve locally in a generated app. Use [screen-reference.md](references/screen-reference.md) to compare the gallery, a component and a measured gesture. `scripts/compare_screen.py` provides an exact RGB and layout check with numeric JSON output. The [Pixel measurements](references/pixel-measurements.md) give the observed targets for Clock and Settings.

For original gesture artwork run `python scripts/screen_recipe.py motion`. Choose persistent state or a completed action, author the moving parts in the app, and film the actual control. See the two instrument examples in Design Lab.

## Family motion and layout rules

- Use `StateSymbol` for hardware state and `ActionSymbol` for a confirmed event. Draw one meaningful gesture, as in the torch or angle mark, from family tokens.
  Reverse a repeat from the current pose, show the endpoint with Remove animations and restore the saved value. Use `FamilyButton(leadingIcon = ...)` for the action.
- Use `FamilyNavBar` for tab ink, glyph selection and the capsule. Check ink and icon fill together, then the first visible capsule at +26 ms within one phone frame in both the family and generated app films.
  Preserve the fitted width clock. The globe's onset is measured; Bedtime has only a reliable selection fill.
- Use `PixelSwitch` or `SwitchRow` so colour and thumb position follow the same fitted travel. Route nested pages through `PageHost`.
  Check both page layers at matching times. Record the origin, tolerance and any interpolation.
- Leave `FamilyEditorSheet(visible = ...)` and `FamilyMenu(expanded = ...)` mounted across reversals. Use `FamilyFab` and `Modifier.familyExpand()` for resizing.
  Retarget from the current pose, carrying spring velocity. Interrupt each part mid-motion and inspect the return in both render themes.
- Use `PageScaffold`, `FamilyGroup` and `GroupTitle` for measured section spacing. Keep system font scaling and the family's light and dark surface roles.
  Check actual title ink and section baseline against the first row. Mark weight and tracking estimated from video without original PNGs.
- Run the strict frame scan. Keep each remaining duplicate or glyph overlap visible with its timestamp and review reason.
  Label numbers measured, computed or inferred. Record skipped checks and open differences alongside the result.

## Checks

- Run `LoadHostTest` after changing data presentation or busy actions. Its frame-stepped assertions cover first load, cache, refresh, retry, late fields and fixed bounds.

- Before app work, `scripts/detect_env.py` identifies the available build path. On a toolchain change, `scripts/check_versions.py --network` checks the pinned versions.
- After changing the scaffold or synchronization code, `tests/test_family_sync.py` exercises drift detection and repair on a temporary sample.
- When an app adopts the kit, `scripts/check_family.py <repo>` compares its module, guide and portable skill with this checkout. Run again after an authorised `scripts/sync_family.py <repo>`.
- On a visual change, `GalleryTest` and `LabGalleryTest` render the counter and Lab samples. Review the PNGs. `scripts/gallery_sheet.py` builds the counter contact sheet.
- For clock, navigation or icon changes run `ClockProbeTest`, `NavFilmTest`, `NavUnderlayTest` and `MorphFilmTest`. Read calibration and the resting, intermediate and final pictures.
- After changing a transition, run the kit film tests and `scripts/flicker_scan.py film` to check individual frames, resting pictures and stable bounds. For phone recordings use the timestamped video mode in [flicker-check.md](references/flicker-check.md).

- In the toolkit checkout `tests/test_flicker_scan.py`, `tests/test_motion_map.py` and `tests/test_motion_checks.py` exercise bad and good controls. After a film or scanner change, `tests/check_film_values.py` reads the exported properties, `tests/compare_film_references.py` prints reference differences and `tests/check_reviewed_films.py` validates the full inventory against previously reviewed windows.
- After changing a token, part or motion test, run `scripts/check_motion_map.py` to verify names, source labels and anchors in the [motion map](references/motion-map.md).
- Run `scripts/check_motion.py <repo>` on app changes for off-kit motion, layout and premature empty state. Use `--strict` on the generated sample. Owner apps run in report mode.

## Lossless Pixel references

For cross-app behaviour use references/google-median.md. Count each verified Expressive app once, keep current values with no majority, and treat system motion separately.
For static geometry, type, colours and pressed surfaces use references/lossless-{parts,type,light,layers}.json. Use PNG bounds as measurements and fitted font axes or opacity as inferences. Keep private owner pixels outside the project.
Use FamilyItemEditor, FamilyTimePickerDialog and FamilySwipeDelete for item actions. Follow system uiMode live and preserve the active draft, scroll and open surface. See references/family-style.md for the scaffold and fixture rules.

## Resources

The archive includes a standalone QuickFocus reference project at examples/quickfocus. Its README covers the device checks and the manual promotion of a signed CI artifact into an Obtainium release. Treat it as uncompiled until CI produces evidence.

Use [comparison.md](references/comparison.md) to route specialist AGP, Glance and AppFunctions work to official Android references. Keep the owner's fixed versions and delivery workflow.

Read references/build.md for pins/delivery, references/design.md for UI, references/system-apis.md for feature contracts and references/quality.md for gates/trial scenarios. Use assets/template-monorepo and scripts as scaffolding, never as evidence of compilation.


## Performance gates

Use references/libraries.md and checkRuntimeLibraries for direct runtime dependencies. Document exceptions per app in DECISIONS.md.
Run the generated performance workflow for startup and frame P95 versus main (+15% inferred ceiling), plus CI-generated Baseline Profile journeys.
Read Compose reports and ScrollCostTest for unstable parameters and retained rows/bar. Size artwork at decode time and key repeated list content.
Measure the unsigned R8 release with apk_cost.py; its budget derives from Design Lab. Keep locale resources restricted to English and Ukrainian.
Audit forced idle with idle_cost.py and the app SPEC. Only a fixed physical day supplies battery evidence.
Use references/quality.md and phone_frames.py for the physical Pixel smoothness gate; preserve the refresh-rate trace.
