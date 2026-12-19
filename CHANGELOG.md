<!--
SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
SPDX-License-Identifier: GPL-3.0-only
-->

# Changelog

All notable changes to pressbox-android. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and versions are
[calendar versions](https://calver.org/), `YY.MINOR.PATCH`: the year of the
release, then a count of that year's releases and a count of fixes to each, both
starting at 0 (26.0.0, then 26.0.1 for a fix, 26.1.0, and 27.0.0 in January).
The app is versioned on its own; it talks to pressbox servers through API v1
(`/api/v1`).

## [26.0.0] - Unreleased

- With pressbox 26.1.0 or later on the server (older ones work as before):
  - Lists follow the server while the app is open: new items, and what you read,
    star or queue on another device, show up within a second or so. Coming back
    to the app, and refreshing in the background, only ask for what changed.
  - Artwork comes from the server, scaled down, instead of from the feeds' own
    hosts.
  - Settings lists the devices signed in as you (everyone's, for an admin) and
    can sign them out. Sign out, in place of Forget this device, also makes the
    server forget this one.
  - Ask for a feed, in Settings: give a feed's address or its site's, and whoever
    runs the server sees the request there (`pressboxctl requests`).
  - Changes made offline are sent with the time they were made, so they don't
    undo newer ones from another device.
- Mark all as read leaves items that arrived after the list was shown unread.
- Mark all as read is kept while offline, like other changes. With pressbox
  26.1.0 or later, items marked unread after it stay unread.
- Changes are kept, and sent later, after any server error or failed secure
  connection, not only some. They are dropped only if the server refuses them.
- The app shows the server's reason when it refuses something. When pairing is
  turned off it says how to get a token instead.
- The same as the pressbox-darwin iPhone app again:
  - The feed list and the item lists are grids of tiles with artwork, three
    across on a phone, and the feed list is in sections by tag. Holding an item
    opens its menu, which replaces the swipes.
  - News and Podcasts toggles for every list.
  - Mark all as read asks first and can be undone for 6 seconds, as can items
    marked read by scrolling.
  - Changes made offline are kept on disk and sent later: read, starred,
    positions, Up Next and episodes finishing.
  - Downloads: the 10 newest unread episodes automatically, and any episode's
    audio or video from its page, over Wi-Fi only or cellular too.
  - Up Next is a sheet, with dragging to reorder and swiping to remove.
  - An episode's bottom bar is for listening: Play, Up Next, Download and More.
  - A sleep timer, skip lengths, a default speed and one per podcast, artwork in
    the player, full-screen video, and video in a small window.
  - The app reopens on the episode last played, and on the list and item it had
    open when Android closed it. Items reopen where they were scrolled to, and
    lists too when going back.
  - Unread and Up Next widgets, a Quick Settings tile and app shortcuts; and
    headphones and Android's media controls resume the last episode.
  - Settings shows whether the server is connected, warns when notifications are
    off in Android's settings, and has an About section.
  - Empty lists say why and what to do, and haptics confirm what you do by hand.
- An episode played again from Up Next leaves it at the end, rather than coming
  round again.
- Sheets no longer show over the lock screen.
- Unit tests for the logic, the API client, the store, the playback service, the
  downloads and the screens (`just test`), also in CI.
- The app icon's home plate is filled rather than outlined, as on iOS. The
  themed icon and the notification icon cut the headlines out of the filled
  plate, since they are one color.
- The application ID and Kotlin package are now `org.red_oxide.pressbox`
  (previously `io.github.chrisppy.pressbox`), matching red-oxide.org. Android
  treats it as a different app, so a build installed under the old ID has to be
  uninstalled and paired again.
- Podcasts (needs a pressbox server with podcast support): episodes play in a
  Media3 media session service (background playback, notification, lock screen,
  headphone and Bluetooth controls), resume where any client left off, and are
  marked read when played to the end. A bar along the bottom opens the full
  player with video, scrubbing, 10/30-second skips, chapters, speeds that keep
  the pitch and a transcript that follows along. The service saves the position
  every 15 seconds and on pause. Opening an episode no longer marks it read.
- Up Next (needs a pressbox server with a queue): episodes to play one after
  another, kept on the server so every client shares it. Hold an episode for
  Play next, Play last or Remove (and Move up or down in Up Next), or use the
  button above its article; Up Next is listed under Starred. When an episode
  ends, the service carries on into the first one in Up Next without a gap, even
  with the app's screens closed, and finished episodes leave it.

The first version, matching pressbox-darwin (then pressbox-ios).

- Feeds, tags, item lists and an article reader for a pressbox server (Kotlin
  and Jetpack Compose, Android 12+), with search, cursor paging and offline
  reading.
- Swipe right to toggle read and left to toggle the star; mark all as read; an
  Unread/All filter.
- Controls in a bottom bar within thumb reach, with Back and Home when screens
  are stacked; lists and the article side by side on wide screens.
- Pairing with a short code or a token, and approving other devices (for any
  user, as an admin).
- An unlock requirement (fingerprint, face or screen lock), an unread count
  badge through a silent notification refreshed in the background, and mark as
  read on scroll (off by default).
- Licensed under GPL-3.0-only, like pressbox (the icon stays CC-BY-SA-4.0).
- Birdland colors: Birdland in dark mode, Birdland Light in light mode, and the
  pressbox icon as an adaptive icon with a themed (monochrome) layer.
- Nix inputs are pinned with [tack](https://github.com/manic-systems/tack) in
  `.tack/` instead of flake inputs, and `flake.lock` is gone. A daily
  `update-pins` workflow (`tack update`) replaces `update-flake-lock`, and
  `just update-input` relocks single pins.

[26.0.0]: https://github.com/red-oxide/pressbox-android/releases/tag/v26.0.0
