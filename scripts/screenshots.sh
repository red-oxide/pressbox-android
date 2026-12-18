#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
# SPDX-License-Identifier: GPL-3.0-only

# Save the emulator's screen, in light and in dark, as screenshots/NAME-light.png
# and screenshots/NAME-dark.png. With names, it saves what is on the screen
# under each; without, it goes through the screens of the store listing and
# waits for you to open each one.

set -euo pipefail

cd "$(dirname "$0")/.."

screens=(
  "feeds:the feed list"
  "items:an item list"
  "article:an article"
  "episode:an episode, playing"
  "up-next:Up Next"
  "settings:Settings"
)

# An emulator only (-e): this changes the screen size and the status bar.
device() {
  adb -e "$@" </dev/null
}

demo() {
  device shell am broadcast -a com.android.systemui.demo -e command "$@" >/dev/null
}

restore() {
  demo exit || true
  device shell settings put global sysui_demo_allowed 0 || true
  device shell cmd uimode night no >/dev/null || true
  device shell wm size reset || true
}

capture() {
  local name=$1 mode night
  for mode in light dark; do
    night=no
    if [ "$mode" = dark ]; then night=yes; fi
    device shell cmd uimode night "$night" >/dev/null
    sleep 2 # for the app to redraw
    device exec-out screencap -p >"screenshots/$name-$mode.png"
    echo "screenshots/$name-$mode.png"
  done
  device shell cmd uimode night no >/dev/null
}

if ! device get-state >/dev/null 2>&1; then
  echo "No emulator is running, or more than one: start one with \`just emulator\`." >&2
  exit 1
fi

trap restore EXIT
mkdir -p screenshots

# 9:16, as Google Play turns down screenshots more than twice as tall as wide.
device shell wm size 1080x1920

# A status bar with nothing of the moment in it.
device shell settings put global sysui_demo_allowed 1
demo enter
demo clock -e hhmm 0941
demo battery -e level 100 -e plugged false
demo network -e wifi show -e level 4 -e fully true
demo network -e mobile hide
demo notifications -e visible false
sleep 1

if [ $# -gt 0 ]; then
  for name in "$@"; do capture "$name"; done
  exit
fi

for screen in "${screens[@]}"; do
  read -rp "Open ${screen#*:}, then press Enter. "
  capture "${screen%%:*}"
done
