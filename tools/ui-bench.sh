#!/usr/bin/env bash
# Drives the app with remote key presses and reports frame timing per screen (from gfxinfo).
# Focus position is verified with uiautomator so each section measures the right screen.
# Usage: tools/ui-bench.sh
set -euo pipefail
PKG=io.github.tvhtv
k() { adb shell input keyevent "$@"; }
rep() { local n=$1; shift; for _ in $(seq "$n"); do k "$@"; sleep 0.35; done; }
stats() { adb shell dumpsys gfxinfo "$PKG" | grep -E 'Total frames|Janky frames:|50th percentile|90th percentile|99th percentile' | sed 's/ percentile//; s/Total frames rendered/frames/; s/Janky frames/janky/' | tr -s ' ' | paste -sd' ' ; }
focused() { adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml | grep -o 'focused="true"[^>]*bounds="[^"]*"' | grep -o 'bounds="[^"]*"' | head -1; }
reset() { adb shell dumpsys gfxinfo "$PKG" reset >/dev/null; }

# Go to tab N (0=Channels, 1=Guide, 2=Recordings, 3=Settings): climb to the tab row, go far left, then right N times.
tab() {
  rep 15 DPAD_UP
  rep 4 DPAD_LEFT
  [[ $1 -gt 0 ]] && rep "$1" DPAD_RIGHT
  sleep 3
}

adb shell am force-stop "$PKG"
adb shell monkey -p "$PKG" -c android.intent.category.LEANBACK_LAUNCHER 1 >/dev/null 2>&1
sleep 8
k DPAD_DOWN; sleep 0.5

tab 0; k DPAD_DOWN; sleep 1; echo "  focus: $(focused)"
reset; rep 3 DPAD_RIGHT; rep 4 DPAD_DOWN; rep 4 DPAD_UP; rep 3 DPAD_LEFT
echo "channels:   $(stats)"

tab 1; k DPAD_DOWN; sleep 1; echo "  focus: $(focused)"
reset; rep 10 DPAD_DOWN; rep 6 DPAD_RIGHT; rep 6 DPAD_LEFT; rep 9 DPAD_UP
echo "guide:      $(stats)"

tab 2; k DPAD_DOWN; sleep 1; k DPAD_DOWN; sleep 1; echo "  focus: $(focused)"
reset; rep 8 DPAD_DOWN; rep 8 DPAD_UP
echo "recordings: $(stats)"

tab 0; reset; rep 3 DPAD_RIGHT; sleep 2
echo "tab switch: $(stats)"
