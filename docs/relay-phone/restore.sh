#!/usr/bin/env bash
# Turns every package in disabled.txt back on. Run from a PC with the phone on adb.
set -euo pipefail
cd "$(dirname "$0")"
grep -v '^#' disabled.txt | while read -r p; do adb shell pm enable "$p"; done
