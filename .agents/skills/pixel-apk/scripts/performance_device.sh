#!/usr/bin/env bash
set -euo pipefail
[[ "$APP" =~ ^[a-z][a-z0-9-]*$ ]]
mkdir -p evidence
bench=owner.performance.benchmark
media="/storage/emulated/0/Android/media/$bench"
install_variant() {
  local variant="$1"
  adb -e install -r apps/"$APP"/build/outputs/apk/"$variant"/*.apk
  adb -e install -r benchmark/build/outputs/apk/"$variant"/*.apk
}
suite() {
  local class="$1" expected="$2"
  adb -e shell am instrument -w -e class "$bench.$class" -e targetPackage "$PACKAGE" \
    -e androidx.benchmark.suppressErrors EMULATOR,LOW-BATTERY \
    "$bench/androidx.test.runner.AndroidJUnitRunner" | tee "evidence/$class.log"
  grep -Fxq "OK ($expected tests)" <(tr -d '\r' < "evidence/$class.log")
}
adb -e wait-for-device
adb -e shell input keyevent KEYCODE_WAKEUP
adb -e shell wm dismiss-keyguard
install_variant nonMinifiedRelease
suite Profile 2
adb -e pull "$media/Profile_startup-startup-prof.txt" evidence/startup-prof.txt
adb -e pull "$media/Profile_journeys-baseline-prof.txt" evidence/journeys-prof.txt
test -s evidence/startup-prof.txt
test -s evidence/journeys-prof.txt
LC_ALL=C sort -u evidence/startup-prof.txt evidence/journeys-prof.txt > evidence/baseline-prof.txt
# Use the candidate instrumentation and a clean app for every sample.
adb -e install -r benchmark/build/outputs/apk/benchmarkRelease/*.apk
measure() {
  local project="$1" label="$2"
  adb -e install -r "$project/apps/$APP"/build/outputs/apk/benchmarkRelease/*.apk
  adb -e shell pm clear "$PACKAGE" | tr -d '\r' | grep -qx Success
  adb -e shell rm -f "$media/$bench-benchmarkData.json"
  suite Timing 5
  adb -e pull "$media/$bench-benchmarkData.json" "evidence/$label-benchmarkData.json"
}
if [[ -s evidence/main-sha.txt ]]; then
  measure "$RUNNER_TEMP/perf-reference" main-1
  measure . candidate-1
  measure . candidate-2
  measure "$RUNNER_TEMP/perf-reference" main-2
  # Audit the candidate during the idle window.
  adb -e install -r apps/"$APP"/build/outputs/apk/benchmarkRelease/*.apk
  adb -e shell pm clear "$PACKAGE" | tr -d '\r' | grep -qx Success
else
  measure . candidate-1
fi
if ! adb -e shell cat /proc/net/tcp >/dev/null; then
  adb -e root || adb -e wait-for-device
  adb -e wait-for-device
  adb -e shell cat /proc/net/tcp >/dev/null
fi
python3 .agents/skills/pixel-apk/scripts/idle_cost.py "$PACKAGE" "apps/$APP/SPEC.md" evidence/idle
