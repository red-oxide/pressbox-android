// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

package org.red_oxide.pressbox

import android.app.Application
import android.content.Context
import androidx.core.content.edit
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** [Store] against a fake server, with no screens. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [SDK])
class StoreTest {
  private val server = FakePressbox()
  private val app: Application = RuntimeEnvironment.getApplication()
  private lateinit var store: Store

  @Before
  fun start() {
    server.start()
    WorkManagerTestInitHelper.initializeTestWorkManager(app)
    app.getSharedPreferences("settings", Context.MODE_PRIVATE).edit {
      putString("server", server.url)
      putBoolean("downloadAutomatically", false)
    }
    store = open()
    store.select(Source.All)
    load()
  }

  @After fun stop() = server.stop()

  private fun open() = Store(app, FakeTokens())

  private fun load() {
    var loaded = false
    store.scope.launch {
      store.reload(prefetch = false)
      loaded = true
    }
    waitUntil("reload") { loaded }
  }

  private fun item(id: Long) = store.items.single { it.id == id }

  @Test
  fun loadsFeedsItemsAndTheQueue() {
    assertEquals(3, store.feeds.size)
    assertEquals(7, store.items.size)
    assertEquals(listOf(12L), store.queue?.map { it.id })
    assertEquals(7, store.totalUnread)
    assertEquals(listOf("listening", "reading"), store.tags)
    assertNotNull(store.lastContact)
  }

  @Test
  fun readingAnItemCountsAtOnceAndReachesTheServer() {
    store.setReadAsync(item(12), true)
    waitUntil("sent") { server.changes.any { "items/12/read" in it } && store.outbox.isEmpty }
    assertTrue(item(12).read)
    assertEquals(2, store.feed("pod")?.unread)
    assertEquals("read items leave Up Next", emptyList<Item>(), store.queue)
  }

  @Test
  fun offlineChangesWaitAndSurviveARestart() {
    server.failing = 502
    store.setReadAsync(item(1), true)
    store.setStarred(item(2), true)
    waitUntil("tried") { store.outbox.changes.size == 2 && store.serverProblem != null }
    assertTrue("shown at once", item(1).read)
    // Written to disk by another thread.
    waitUntil("kept") { Cache.loadOutbox(app).changes.size == 2 }

    store = open()
    assertTrue("kept changes show in what was saved", store.item(1)?.read != false)
    server.failing = null
    store.select(Source.All)
    load()
    assertTrue(store.outbox.isEmpty)
    assertEquals(2, server.changes.size)
    assertFalse("read there too", store.items.any { it.id == 1L })
  }

  @Test
  fun aRefusedChangeIsTakenBack() {
    server.refusing = true
    store.setReadAsync(item(1), true)
    waitUntil("refused") { store.errorMessage != null }
    waitUntil("taken back") { !item(1).read }
    assertTrue(store.outbox.isEmpty)
    assertEquals(7, store.totalUnread)
  }

  @Test
  fun markAllAsReadWaitsForItsToast() {
    store.scope.launch { store.markAllRead() }
    waitUntil("marked") { store.undoable != null }
    assertEquals("Marked 7 items as read", store.undoable?.message)
    assertEquals(0, store.totalUnread)
    assertTrue(store.items.all { it.read })
    assertTrue("nothing sent yet", server.changes.isEmpty())

    pass(Store.UNDO_MS + 1)
    waitUntil("sent") { server.changes.count { "read-all" in it } == 3 }
    assertNull(store.undoable)
  }

  @Test
  fun undoingMarkAllAsReadSendsNothing() {
    val queue = store.queue
    store.scope.launch { store.markAllRead() }
    waitUntil("marked") { store.undoable != null }
    store.undo()
    pass(Store.UNDO_MS + 1)
    assertEquals(7, store.totalUnread)
    assertTrue(store.items.none { it.read })
    assertEquals(queue, store.queue)
    assertTrue(server.changes.isEmpty())
  }

  @Test
  fun onlyPodcastsAreMarkedWhenOnlyTheyShow() {
    store.updateShows(Shows(news = false))
    waitUntil("filtered") { store.items.size == 4 }
    assertEquals("All podcasts", store.title(Source.All))
    store.scope.launch { store.markAllRead() }
    waitUntil("marked") { store.undoable != null }
    assertEquals("Marked 4 items as read", store.undoable?.message)
    assertEquals("the news stays unread", 3, store.totalUnread)
    store.dismissUndo()
    waitUntil("sent") { server.changes.any { "/items/read-all" in it } }
    assertTrue(server.changes.single().contains(""""media":true"""))
  }

  @Test
  fun undoingScrolledPastMarksUnreadAgain() {
    store.markReadScrolledPast(store.items.take(2))
    waitUntil("read") { store.items.take(2).all { it.read } }
    store.markReadScrolledPast(store.items.drop(2).take(1))
    assertEquals("Marked 3 items as read", store.undoable?.message)
    waitUntil("read") { store.items.take(3).all { it.read } }
    store.undo()
    waitUntil("unread") { store.items.none { it.read } }
    assertEquals(7, store.totalUnread)
  }

  @Test
  fun finishingAnEpisode() {
    store.enqueue(item(13))
    waitUntil("queued") { server.changes.any { it.contains("[12,13]") } }
    store.scope.launch { store.finished(item(12)) }
    waitUntil("sent") { server.changes.any { "items/12/read" in it } }
    assertTrue(item(12).read)
    assertEquals(0, item(12).position)
    assertEquals(listOf(13L), store.queue?.map { it.id })
    assertTrue(server.changes.any { it == """PUT /api/v1/items/12/position {"position":0}""" })
  }

  @Test
  fun playsWhatIsNextAndRemembersSpeeds() {
    val media = store.playback.mediaItem(item(12), video = false)
    assertEquals(12L, media.itemId)
    assertEquals("pod", media.feedId)
    assertEquals(754, media?.mediaMetadata?.extras?.getInt(Playback.START))
    assertNull(store.playback.mediaItem(item(1), video = false))
    store.playback.updateDefaultSpeed(1.5f)
    assertEquals(1.5f, store.playback.speedOf("pod"))
  }

  @Test
  fun signingOutForgetsEverything() {
    store.forget()
    assertFalse(store.isConfigured)
    assertTrue(store.feeds.isEmpty() && store.items.isEmpty() && store.queue == null)
  }
}
