// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

package org.red_oxide.pressbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// The app's logic that needs neither Android nor a server.

private fun episode(
    id: Long = 1,
    read: Boolean = false,
    position: Int = 0,
    duration: Int? = null,
    vararg enclosures: Enclosure,
) =
    Item(
        id = id,
        feedId = "pod",
        title = "Episode $id",
        published = 0,
        read = read,
        starred = false,
        position = position,
        media = Media(enclosures = enclosures.toList(), duration = duration),
    )

class OutboxTest {
  @Test
  fun keepsOnlyTheLatestChangeOfEachKind() {
    val outbox =
        Outbox()
            .with(Change.Position(1, 15))
            .with(Change.Position(1, 30))
            .with(Change.Read(1, true))
            .with(Change.Read(2, false))
    assertEquals(mapOf(1L to 30), outbox.positions)
    assertEquals(mapOf(1L to true, 2L to false), outbox.read)
    assertEquals(3, outbox.changes.size)
  }

  @Test
  fun sendsTheQueueLast() {
    val outbox =
        Outbox()
            .with(Change.Queue(listOf(3, 1)))
            .with(Change.Read(1, true))
            .with(Change.Starred(2, true))
    assertEquals(Change.Queue(listOf(3, 1)), outbox.changes.last())
  }

  @Test
  fun withoutLeavesANewerChange() {
    // Sent 10, and meanwhile 20 was kept: 20 still has to go.
    val outbox = Outbox().with(Change.Position(1, 10)).with(Change.Position(1, 20))
    assertEquals(mapOf(1L to 20), outbox.without(Change.Position(1, 10)).positions)
    assertTrue(outbox.without(Change.Position(1, 20)).isEmpty)
  }

  @Test
  fun appliesToItemsLoadedFromBeforeTheChanges() {
    val outbox = Outbox().with(Change.Read(1, true)).with(Change.Position(1, 90))
    assertEquals(episode(read = true, position = 90), outbox.applyTo(episode()))
    assertEquals(episode(id = 2), outbox.applyTo(episode(id = 2)))
  }

  @Test
  fun outboxKeepsMarkAllAsRead() {
    val all = Change.MarkAll(MarkRead(Source.All, media = null, from = 9, at = 500))
    val outbox =
        Outbox()
            .with(Change.Read(1, false), at = 400)
            .with(Change.Read(2, false), at = 600)
            .with(Change.Read(3, false), at = 400)
            .withoutRead(setOf(1, 2), time = 500)
            .with(all)
            .with(all)
    assertEquals(
        "first, and without what it overrides",
        listOf(all, Change.Read(2, false), Change.Read(3, false)),
        outbox.changes,
    )
    assertTrue(outbox.without(all).markAll.isEmpty())
  }

  @Test
  fun changesAreKeptUnlessRefused() {
    for (error in
        listOf(
            java.net.UnknownHostException(),
            javax.net.ssl.SSLException("no"),
            ApiException.Unauthorized(),
            ApiException.Status(500),
            ApiException.Status(408),
            ApiException.Refused(429, "slow down"),
        )) assertTrue("$error", error.isWorthRetrying())
    for (error in listOf(ApiException.NotFound(), ApiException.Refused(400, "no"))) {
      assertFalse("$error", error.isWorthRetrying())
    }
  }

  @Test
  fun roundTripsThroughJson() {
    val outbox = Outbox().with(Change.Read(1, true)).with(Change.Queue(listOf(2)))
    val text = ApiClient.json.encodeToString(Outbox.serializer(), outbox)
    assertEquals(outbox, ApiClient.json.decodeFromString(Outbox.serializer(), text))
  }
}

class ShowsTest {
  private fun feed(total: Int, unread: Int, episodes: Int?, unreadEpisodes: Int? = null) =
      Feed(
          id = "f",
          title = "F",
          url = "u",
          unread = unread,
          total = total,
          episodes = episodes,
          unreadEpisodes = unreadEpisodes,
      )

  @Test
  fun neverNeither() {
    assertNull(Shows().media)
    val podcasts = Shows().withNews(false)
    assertEquals(Shows(news = false, podcasts = true), podcasts)
    assertEquals(true, podcasts.media)
    // Turning off the only one on switches to the other.
    assertEquals(Shows(news = true, podcasts = false), podcasts.withPodcasts(false))
    assertEquals(Shows(), podcasts.withNews(true))
  }

  @Test
  fun feedsShownByWhatTheyHave() {
    val news = Shows(podcasts = false)
    val podcasts = Shows(news = false)
    val podcast = feed(total = 5, unread = 2, episodes = 5, unreadEpisodes = 2)
    val blog = feed(total = 5, unread = 2, episodes = 0, unreadEpisodes = 0)
    val mixed = feed(total = 5, unread = 3, episodes = 2, unreadEpisodes = 1)
    val empty = feed(total = 0, unread = 0, episodes = 0)
    val old = feed(total = 5, unread = 2, episodes = null)
    assertTrue(!podcast.isShown(news) && podcast.isShown(podcasts))
    assertTrue(blog.isShown(news) && !blog.isShown(podcasts))
    assertTrue(mixed.isShown(news) && mixed.isShown(podcasts))
    assertTrue(empty.isShown(news) && !empty.isShown(podcasts))
    assertTrue(old.isShown(news) && old.isShown(podcasts))
    assertEquals(listOf(2, 1, 3), listOf(news, podcasts, Shows()).map { mixed.unread(it) })
  }

  @Test
  fun countsFollowWhatIsRead() {
    val mixed = feed(total = 5, unread = 3, episodes = 2, unreadEpisodes = 1)
    assertEquals(
        2 to 0,
        mixed.countUnread(-1, episode = true).let { it.unread to it.unreadEpisodes },
    )
    assertEquals(
        2 to 1,
        mixed.countUnread(-1, episode = false).let { it.unread to it.unreadEpisodes },
    )
    assertEquals(0 to 0, mixed.allRead(null).let { it.unread to it.unreadEpisodes })
    assertEquals(2 to 0, mixed.allRead(true).let { it.unread to it.unreadEpisodes })
    assertEquals(1 to 1, mixed.allRead(false).let { it.unread to it.unreadEpisodes })
  }
}

class DownloadFilesTest {
  private val stream = Enclosure("https://x/live.m3u8", "application/x-mpegURL")
  private val video = Enclosure("https://x/ep.mp4", "video/mp4")
  private val audio = Enclosure("https://x/ep.mp3", "audio/mpeg")

  @Test
  fun picksTheAudioAndSkipsStreams() {
    val item = episode(enclosures = arrayOf(stream, video, audio))
    assertEquals(audio, DownloadFiles.enclosure(item, video = false))
    assertEquals(video, DownloadFiles.enclosure(item, video = true))
    assertNull(DownloadFiles.enclosure(episode(enclosures = arrayOf(stream)), video = false))
    assertNull(DownloadFiles.enclosure(item.copy(media = null), video = false))
  }

  @Test
  fun fileExtensions() {
    for ((url, mime, expected) in
        listOf(
            Triple("https://x/a.mp3", "audio/mpeg", "mp3"),
            Triple("https://x/a.M4A?token=1.2", null, "m4a"),
            Triple("https://x.example/download", "audio/mp4", "m4a"),
            Triple("https://x/download", "video/mp4", "mp4"),
            Triple("https://x/download", null, "mp3"),
            Triple("https://x/a.longext", "audio/ogg", "ogg"),
            Triple("https://x/a.b../c", null, "mp3"),
        )) {
      assertEquals(url, expected, DownloadFiles.extension(Enclosure(url, mime)))
    }
  }
}

class PlaybackLogicTest {
  @Test
  fun times() {
    for ((seconds, expected) in
        listOf(0.0 to "0:00", 65.0 to "1:05", 3661.0 to "1:01:01", -5.0 to "0:00")) {
      assertEquals(expected, formatTime(seconds))
    }
    assertEquals("0:00", formatTime(Double.NaN))
  }

  @Test
  fun speeds() {
    assertEquals(listOf("1×", "1.25×", "2×"), listOf(1f, 1.25f, 2f).map(::speedLabel))
    assertEquals(1.25f, speedAfter(1f))
    assertEquals(1f, speedAfter(0.75f))
    assertEquals("an unknown speed starts over", 1f, speedAfter(3f))
  }

  @Test
  fun startsWhereItWasLeftUnlessNearTheEnd() {
    assertEquals(90, startAt(episode(position = 90, duration = 600)))
    assertEquals(0, startAt(episode(position = 580, duration = 600)))
    assertEquals(580, startAt(episode(position = 580)))
  }

  @Test
  fun reorders() {
    assertEquals(listOf(2, 3, 1), moved(listOf(1, 2, 3), 0, 2))
    assertEquals(listOf(3, 1, 2), moved(listOf(1, 2, 3), 2, 0))
    assertEquals(listOf(1, 2, 3), moved(listOf(1, 2, 3), 0, 3))
  }
}

class KeptStateTest {
  @Test
  fun listsAsText() {
    for (source in
        listOf(Source.All, Source.Starred, Source.OfFeed("a:b"), Source.Tagged("feed:x"))) {
      assertEquals(source, Source.from(source.key))
    }
    assertNull(Source.from(null))
    assertNull(Source.from("else"))
  }

  @Test
  fun readingPositionsKeepTheMostRecent() {
    var positions = ReadingPositions()
    for (id in 1L..201L) positions = positions.with(id, 100)
    assertNull(positions.offset(1))
    assertEquals(100, positions.offset(2))
    assertNull("near the top is not started", positions.with(2, 10).offset(2))
  }

  @Test
  fun widgetsRedrawForWhatTheyShow() {
    val old = WidgetSnapshot()
    val unread = old.copy(unread = 3)
    assertTrue(unread.unreadDiffers(old))
    assertFalse("the Up Next widget needn't redraw", unread.playingDiffers(old))
    assertTrue(old.copy(isPlaying = true).playingDiffers(old))
  }

  @Test
  fun widgetLinksOpenItems() {
    assertEquals(1234L, WidgetStore.itemId(WidgetStore.link(1234)))
    assertNull(WidgetStore.itemId("https://example.com/item/1"))
    assertNull(WidgetStore.itemId("pressbox://feed/1"))
    assertNull(WidgetStore.itemId(null))
  }
}
