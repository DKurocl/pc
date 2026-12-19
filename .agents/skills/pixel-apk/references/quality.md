# Release evidence and trial scenarios

verified: ні

[аналіз] Record each gate as pass/fail/not-run, with command and output. A plan, YAML or source file does not prove Android behavior. Release blocks on failed or unimplemented gates.

| Gate | Evidence |
|---|---|
| Pure logic | Deadline arithmetic, restart, overflow, permission transition tests |
| Visual | Roborazzi/Robolectric per screen/state, light/dark, fontScale 1 and 2, reviewed goldens and diff |
| Accessibility | ATF on emulator, semantic labels, contrast and large-font layout |
| Platform | API 35 fallback/API 37, denied/revoked permissions, process death/reboot |
| Startup/background | am start -W, dumpsys services/jobs/alarm/power with task-required work only |
| Lint | lintRelease, warningsAsErrors |
| Performance | Generated baseline profile, actual startup/action exercise, packaging verification |
| Optimizer | R8 release build and release smoke test |
| Delivery | zipalign/apksigner, owner certificate, increasing versionCode, downloaded SHA-256 |

[аналіз] Grep is not visual review. Dynamic colors do not guarantee contrast after custom composition. Screenshots cannot prove no background work. Do not generate fake baseline-prof.txt or approve generated screenshots without review.

## QuickFocus

[аналіз] 25-minute countdown, Focus 25 min tile, Glance home/lock widget. Persist deadline and derive remaining time, no ticking background service. Schedule end event. Test duplicate clicks, tile lifecycle, expiry with dead process, denied notifications, reboot/time change, lock privacy. Widget must reflect state; a static 25 min label is incomplete. No per-second widget wakeups.

## Alarmist

[аналіз] Schedule/cancel/reschedule exact alarms. Default SCHEDULE_EXACT_ALARM; USE_EXACT_ALARM only for dedicated alarm purpose. Check canScheduleExactAlarms. Restore persisted schedule after boot/time change. ProgressStyle 36+, promotion request 36.1+, inspect posted flags/dumpsys. Promotion may be refused and countdown may not qualify; do not claim successful Live Update based on a Builder flag.

## NanoNote, optional

[аналіз] Production engine defaults to unavailable until availability succeeds. Deterministic fake only in tests; no fake Nano result or cloud fallback. Check availability/download, language, foreground, cancellation and quotas on physical phone.

## Representative commands

```sh
./gradlew :apps:quickfocus:testDebugUnitTest :apps:quickfocus:lintRelease -Pheavy=true
./gradlew :apps:quickfocus:verifyRoborazziDebug -Pheavy=true
./gradlew :apps:quickfocus:connectedDebugAndroidTest -Pheavy=true
adb shell am start -W dkurocl.quickfocus/.MainActivity
adb shell dumpsys activity services dkurocl.quickfocus
adb shell dumpsys jobscheduler
adb shell dumpsys alarm
adb shell dumpsys notification
adb shell dumpsys power
```

[аналіз] Discover actual tasks first. Missing task is an unimplemented gate. Initial scaffold deliberately blocks release until visual/device/profile checks are wired. Never remove that guard to make CI green.


## Background and real battery cost

On a disposable emulator run scripts/idle_cost.py PACKAGE apps/SLUG/SPEC.md OUT after installing the measured APK. The inferred idle test window is ten minutes. Review both dumps as well as attributed changes. Each permitted record requires its specific type and a narrowly matching regular expression on a SPEC line: Idle allowance: job | pattern. Endpoint samples cannot exclude a short socket or transient lock between them.

Once per release on the owner's Pixel, choose the normal notification mode, fixed start/end time, network, display usage and charge range. At the start run adb shell dumpsys batterystats --reset, unplug and use the app for the same full day. At the end save adb shell dumpsys batterystats --charged and adb shell dumpsys batterystats PACKAGE. Match the UID to the package, retain its attributed consumption with units and duration and record Android build and app version. Only this physical-day reading counts as battery evidence. If Android omits the UID estimate, report unavailable.

## Physical Pixel smoothness (phone only)

Open the release app at its longest scrollable list with Smooth Display enabled. Keep the normal display policy. Save package, screen size, chosen swipe coordinates and destination tab coordinates. Run adb shell dumpsys gfxinfo PACKAGE reset, start a Perfetto System Trace with Graphics, SurfaceFlinger FrameTimeline and display mode changes enabled, then replay adb shell input swipe X Y_BOTTOM X Y_TOP 350 followed by adb shell input tap TAB_X TAB_Y. Repeat the same sequence and collect adb shell dumpsys gfxinfo PACKAGE framestats into a UTF-8 text file immediately after each short run. Run python scripts/phone_frames.py FILE. Inspect the display refresh-rate track over each motion interval in Perfetto. The inferred acceptance rule is at most 1% of eligible frames longer than 8.3 ms and no transition to 60 Hz during the motion. Averages or a final display-mode snapshot cannot establish the second condition. When the mode track is unavailable report that portion unverified.

The performance gate builds the last successful main revision and the candidate, then measures main, candidate, candidate, main on one emulator with the candidate journey harness. Each suite clears app data before timing. Compare pooled CPU frame P95 and median cold startup per journey; the inferred regression limit remains 15%. The artifact includes the reference SHA, raw AndroidX samples and comparison.json.
