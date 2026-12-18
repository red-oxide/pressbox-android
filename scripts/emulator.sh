#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
# SPDX-License-Identifier: GPL-3.0-only

# Start the emulator the screenshots are taken on, creating it the first time.
# Arguments go to the emulator, e.g. `-gpu swiftshader` to draw on the CPU.
# Run it in `nix develop .#emulator`.

set -euo pipefail

name=pressbox
image="system-images;android-36;google_apis;x86_64"

if ! command -v emulator >/dev/null || ! command -v avdmanager >/dev/null; then
  echo "No emulator here: run this in \`nix develop .#emulator\`." >&2
  exit 1
fi

if [ ! -w /dev/kvm ]; then
  echo "/dev/kvm isn't writable: turn on virtualization (SVM or VT-x) in the BIOS." >&2
  exit 1
fi

if ! grep -qx "$name" <<<"$(emulator -list-avds)"; then
  # "no" to a custom hardware profile
  echo no | avdmanager create avd --name "$name" --device pixel_9 --package "$image"
fi

exec emulator -avd "$name" "$@"
