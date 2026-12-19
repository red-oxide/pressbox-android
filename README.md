<!--
SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
SPDX-License-Identifier: GPL-3.0-only
-->

# pressbox-android

The Android app for [pressbox](https://github.com/red-oxide/pressbox), a
self-hosted feed reader whose feeds and users are declared in NixOS. It reads
from your pressbox server over its HTTP API (`/api/v1`) and shares read and
starred state with the other clients, such as the `pressbox` terminal reader and
[pressbox-darwin](https://github.com/red-oxide/pressbox-darwin).

> [!NOTE]
> pressbox-android is in its early days. Expect rough edges, and features and
> behavior that may change between versions.

## Requirements

- Android 12 (API 31) or later.
- A pressbox server the phone can reach. https is best;
  `tailscale serve --bg 8470` on the server is the least work, and a reverse
  proxy with ACME works too. Plain http works, and the app warns when an http
  address isn't on the local network or a tailnet.
- To build: JDK 17 and the Android SDK (platform 36), or `nix develop`, which
  provides both. Gradle comes from the wrapper.

## Building

The repo is a Gradle project (Kotlin and Jetpack Compose) with one module,
`app/`.

```sh
nix develop    # JDK 17, the Android SDK, adb; or use Android Studio
just build     # ./gradlew assembleDebug → app/build/outputs/apk/debug
just install   # ./gradlew installDebug, onto a connected device
```

Android Studio opens the directory as is. CI builds the debug APK and runs lint
on every change (`.github/workflows/android.yml`), with the unit tests
(`just test`), and keeps the APK and the screens the tests drew as workflow
artifacts.

`just release` builds a minified release APK, unsigned. Sign it with
`apksigner`, or add a `signingConfig` to `app/build.gradle.kts` reading a
keystore that stays out of the repo (`*.jks` and `*.keystore` are ignored).

## Using it

On first launch, enter the server address and tap "Pair this device". The app
shows a code like `K7W-4QX`: approve it on the server with
`sudo pressboxctl approve K7W-4QX`, or from a device that is already paired
(`pressbox approve K7W-4QX`, or Settings in either app). See pressbox's docs on
[pairing](https://github.com/red-oxide/pressbox/blob/master/docs/pairing.md) and
[users](https://github.com/red-oxide/pressbox/blob/master/docs/server.md#users).
"Use a token instead" takes a token from `pressboxctl add-device`.

The feed list and the item lists are grids of tiles, three across on a phone. A
feed's tile shows its artwork and unread count; an item's shows the episode's
artwork (else the feed's), its title, feed and age. The feeds are in sections by
tag: a section's header opens the items of every feed with that tag, and a feed
with two tags is in both. Feeds removed from the server's config are listed
apart while they still have starred items. Hold an item to mark it read or
unread, star it, or add an episode to Up Next.

Every screen keeps its controls in a bottom bar, within thumb reach: Settings
and Refresh under the feeds; an Unread only toggle and search under the items;
star, read, share and open in the browser under an article. On a phone, Back
(and Home, from an article) lead the bar, and the system back gesture works too.
On a tablet or a wide window the lists and the article sit side by side.

The **News** and **Podcasts** toggles (under the feeds, All items and Starred)
show only news, only podcast episodes, or both, in every list, with unread
counts to match. The unread notification and the widgets count everything.

**Mark all as read** is in the More menu at the top of an item list, and asks
first. Afterwards, Undo is there for 6 seconds: nothing is sent until then.

Settings also has:

- **Signed-in devices**, with when each was last used, to sign one out (a lost
  phone, say). Admins see everyone's. Needs pressbox 26.1.0.
- **Ask for a feed**: feeds are declared on the server, so this takes a feed's
  address or its site's, and whoever runs the server sees the request there. Needs
  pressbox 26.1.0.
- **Approve a device**, for pairing other clients from your phone. Admins can
  approve a device for another user.
- **Require unlock**, which asks for your fingerprint, face or screen lock
  whenever the app comes back from the background, and keeps its content out of
  the recent apps screen.
- **Mark as read when scrolled past**, off by default: items are marked read as
  they scroll off the top of the list while you scroll (not in search results).
- **Unread count on app icon**: a silent notification with the count, which
  launchers show as a badge on the icon. A background job refreshes it about
  every half hour; Android decides exactly when. It needs the notification
  permission, which the app asks for when you turn it on.

The Server section shows the address, the signed-in user and device, and the
server's version.

Opened articles, and the content of up to 30 unread items per refresh, are saved
for offline reading. Articles are shown with JavaScript off, and links open in
your browser; an item reopens where you had scrolled to. The token is encrypted with a key in the Android Keystore that
can't leave the device, and the app's data is excluded from backups and device
transfers.

### Podcasts

Podcast episodes (items with audio or video) are marked in the list: a waveform,
a half circle once started, a speaker while playing. An episode's bottom bar has
Play (resuming where it was left), Up Next, Download, and More: Watch video,
Chapters and Transcript when it has them, then star, read, share and open in the
browser. Opening an episode doesn't mark it read; playing it to the end (or
stopping in its last 30 seconds) does.

Episodes play in a Media3 (ExoPlayer) media session service, so they keep
playing with the screen off or the app closed, and the notification, lock
screen, headphones and Bluetooth controls work. While one plays, a bar sits
along the bottom of every screen but an episode's own; tap it for the full
player: artwork or video (full screen, or in a small window when you leave the
app), a scrubber, back and forward, previous and next chapter, the speed (1× to
2×, and 0.75×, keeping the pitch), a sleep timer (15 to 60 minutes, or the end
of the episode), the chapters, the transcript, which follows along and jumps
where you tap, and, on Android 14 and later, where the sound goes.

Settings › Podcasts sets how far the skip buttons jump (also in the
notification) and the speed. Each podcast keeps its own speed once you change it
in the player.

The position is saved on the server every 15 seconds and on pause, so playback
resumes where you left off here or in any other pressbox client. The app reopens
on the episode last played, paused.

**Up Next** (needs a pressbox server with a queue) is the episodes to play one
after another, beside Starred in the feed list and in the player: tap one to
play it, drag to reorder, swipe to remove. When an episode ends, the first one
in Up Next starts without a gap, resuming where it was left, and the finished
one leaves Up Next. The queue is kept on the server, so every pressbox client
shares it.

### Downloads

Episodes can be saved to play without a connection. The audio of the 10 newest
unread episodes downloads by itself as they come in (turn it off in Settings),
and any episode's audio or video downloads from its bottom bar, which also shows
the progress and removes it. Downloads carry on with the app closed.

Settings › Downloads chooses **Wi-Fi only** (the default) or **Wi-Fi and
cellular**, shows the space used, and removes everything. A download is removed
once its episode is finished or read (here or in any other client), and an
automatic one once it is no longer among the 10 newest unread. Streams (HLS)
can't be saved, so an episode that only has one plays online.

### Widgets and system controls

- **Unread** widget: the unread count, and with more room the newest unread
  items; tap one to open it.
- **Up Next** widget: the episode playing, or the one last played, with a
  play/pause button that works without opening the app, and what plays next.
- A **Play or pause** tile for Quick Settings.
- Play or pause, Skip forward and Skip back as shortcuts on the app's icon,
  which automation apps can run too.
- Headphones and Android's own media controls resume the last episode with the
  app closed.

## Development

```sh
just           # list the recipes
just fmt       # ktfmt and the other formatters (devfmt's treefmt setup)
just test      # unit tests, on the JVM (Robolectric draws the screens)
just lint      # Android lint
just verify    # check formatting, then nix flake check (formatting, reuse lint)
just update    # relock the Nix pins (tack)
```

Nix inputs are pinned with [tack](https://github.com/manic-systems/tack) in
`.tack/pins.toml`, not flake inputs, so there is no `flake.lock`. The
`update-pins` workflow relocks them daily and commits the new lock to master.

| File | What it does |
| -------------------------- | ------------------------------------------------------------ |
| `Models.kt` | JSON shapes of the API |
| `ApiClient.kt` | HTTP client (OkHttp, kotlinx.serialization) |
| `Store.kt` | App state, shared by the screens, the player, the widgets |
| `Outbox.kt` | Changes waiting for the server |
| `Shows.kt` | News, podcasts or both |
| `Cache.kt` | The offline snapshot on disk |
| `TokenStore.kt` | The token, encrypted with a Keystore key |
| `Playback.kt` | What plays, and its controls |
| `PlaybackService.kt` | The player, behind a media session |
| `Downloads.kt` | Episodes saved on the device, and the job that does it |
| `Unread.kt` | The unread notification, and the background refresh |
| `Widgets.kt` | The home screen widgets (Glance) |
| `SystemControls.kt` | The Quick Settings tile and the icon's shortcuts |
| `MainActivity.kt` | Layout (stacked or side by side), the lock, the video window |
| `*Screen.kt` | Feeds, items, article and settings |
| `Tiles.kt` | The tiles of the feed and item lists |
| `PlayerUi.kt`, `UpNext.kt` | The mini player, the full player and Up Next |
| `BottomControls.kt` | The bottom bar and status banners |
| `Theme.kt` | Birdland colors |

Changes are recorded in [CHANGELOG.md](CHANGELOG.md). Versions are calendar
versions, `YY.MINOR.PATCH` (26.0.0, then 26.0.1, 26.1.0, and 27.0.0 in January).
A release sets `versionName` in `app/build.gradle.kts` to it and `versionCode`
to the same as digits, with MINOR and PATCH as three each (26000000 for 26.0.0,
26001002 for 26.1.2), and is tagged `vYY.MINOR.PATCH`.

### Screenshots

`nix develop .#emulator` is the same shell with the Android emulator, which
needs KVM and downloads several GB the first time. In it:

```sh
just emulator             # start it, creating it the first time
just install              # in a second shell: the app, onto the emulator
just screenshots          # each screen of the store listing, as you open it
just screenshots article  # or only what is open now, as article-*.png
```

Pair the app with a server whose feeds can be public. The pictures go to
`screenshots/`, each in light and in dark, at 1080×1920 and with a clean status
bar. If the emulator's window is black, use `just emulator -gpu swiftshader`.

## License

pressbox-android is [REUSE](https://reuse.software) compliant; every file states
its license in an SPDX header or in `REUSE.toml` (`reuse lint` checks this, also
in `nix flake check`).

- The app, build files and docs are licensed under the
  [GNU General Public License v3.0 only](LICENSES/GPL-3.0-only.txt), like
  pressbox itself.

- The app icon (`assets/app-icon.svg` and the adaptive icon layers drawn from
  it) is licensed under
  [Creative Commons Attribution-ShareAlike 4.0](LICENSES/CC-BY-SA-4.0.txt).

- The Gradle wrapper is Gradle's, under the
  [Apache License 2.0](LICENSES/Apache-2.0.txt).

- tack's vendored resolver (`.tack/default.nix`) is tack's, under the
  [European Union Public Licence 1.2](LICENSES/EUPL-1.2.txt).

### Name and logo

The pressbox name and logo identify the pressbox project. The licenses above
cover copyright, not trademarks: you're welcome to use the logo to refer to
pressbox, but forks and derived apps must use their own name and icon.
