# SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
# SPDX-License-Identifier: GPL-3.0-only

set dotenv-load := false

# Every input is a tack pin (.tack/pins.toml); nixpkgs only packages tack 1.0.x
tack := "nix run github:manic-systems/tack/v2.0.0 --"

# List available recipes
default:
    @just --list

# Build a debug APK (app/build/outputs/apk/debug)
build:
    ./gradlew assembleDebug

# Build and install the debug app on a connected device or emulator
install:
    ./gradlew installDebug

# Start the emulator (in `nix develop .#emulator`); `just emulator -gpu swiftshader` draws on the CPU
emulator *args:
    scripts/emulator.sh {{ args }}

# Screenshot the emulator in light and dark: the store's screens one by one, or the open one under a name
screenshots *names:
    scripts/screenshots.sh {{ names }}

# Build a release APK (unsigned unless signing is configured)
release:
    ./gradlew assembleRelease

# Run the unit tests (on the JVM, no device needed)
test:
    ./gradlew testDebugUnitTest

# Run Android lint
lint:
    ./gradlew lint

# Check formatting and licensing
check:
    nix flake check

# Format Kotlin, Nix and the other configured files
fmt:
    nix fmt

# Check formatting without modifying files (the flake's treefmt check, run on a copy)
fmt-check:
    nix build --no-link ".#checks.$(nix eval --impure --raw --expr builtins.currentSystem).treefmt"

# Update every tack pin (.tack/pins.toml)
update:
    {{ tack }} update

# Update specific pins, e.g. `just update-input nixpkgs`
update-input +inputs:
    {{ tack }} update {{ inputs }}

# Check formatting and the flake
verify: fmt-check check
