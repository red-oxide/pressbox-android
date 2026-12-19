// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

package org.red_oxide.pressbox

import android.app.Application
import android.content.Context
import androidx.core.content.edit
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
    runBlocking { Cache.settled() }
    assertEquals(2, Cache.loadOutbox(app).changes.size)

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
    waitUntil("sent") { server.changes.any { "read-all" in it } }
    assertTrue(
        "from the newest item shown, so later ones stay unread",
        server.changes
            .single()
            .startsWith("""POST /api/v1/items/read-all {"unread":true,"from":1,"at":"""),
    )
    assertNull(store.undoable)
  }

  @Test
  fun markAllAsReadIsKeptWhileOffline() {
    server.failing = 502
    store.scope.launch { store.markAllRead() }
    waitUntil("marked") { store.undoable != null }
    store.dismissUndo()
    // Tried, and the reload after it, so only the next store is left to send it.
    waitUntil("tried") { store.errorMessage != null }
    runBlocking { Cache.settled() }
    assertEquals(1, Cache.loadOutbox(app).markAll.size)

    store = open()
    server.failing = null
    store.select(Source.All)
    load()
    assertTrue(store.outbox.isEmpty)
    assertEquals(1, server.changes.count { "read-all" in it })
    assertTrue("read there too", store.items.isEmpty())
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

  private fun sync() {
    var done = false
    store.scope.launch {
      store.sync(prefetch = false)
      done = true
    }
    waitUntil("synced") { done }
  }

  @Test
  fun mergesWhatChangedElsewhere() {
    server.modern = true
    load()
    server.readElsewhere(2)
    server.changed(2, starred = true)
    sync()
    assertEquals(listOf("n1"), server.since)
    assertTrue("stays, but read", item(2).read && item(2).starred)
    assertEquals("counted again", 6, store.totalUnread)

    // An episode that is gone, and another order of Up Next.
    server.news +=
        """{"items":[],"removed":[13],"queue":[14],"next":"n3","more":false,"reset":false}"""
    sync()
    assertEquals("n2", server.since.last())
    assertTrue(store.items.none { it.id == 13L })
    assertEquals(listOf(14L), store.queue?.map { it.id })

    // What was done here and not sent yet stands.
    server.failing = 502
    store.setReadAsync(item(1), true)
    waitUntil("kept") { !store.outbox.isEmpty && store.serverProblem != null }
    val kept = store.outbox.applyTo(item(1).copy(read = false))
    assertTrue(kept.read)
    server.failing = null
    sync()
    assertTrue(store.outbox.isEmpty)
    assertTrue("sent with its time", server.changes.last().contains(""""at":"""))
  }

  @Test
  fun startsOverWhenTheServerCantSay() {
    server.modern = true
    load()
    server.readElsewhere(1)
    server.news += """{"items":[],"removed":[],"next":"n9","more":false,"reset":true}"""
    sync()
    assertFalse("loaded again, unread only", store.items.any { it.id == 1L })
    server.modern = false
    server.readElsewhere(2)
    sync()
    assertFalse("an older server", store.items.any { it.id == 2L })
  }

  @Test
  fun comingBackDropsWhatWasRead() {
    server.modern = true
    load()
    server.readElsewhere(3)
    server.changed(3)
    store.scope.launch { store.catchUp() }
    waitUntil("caught up") { store.items.none { it.id == 3L } }
    assertEquals(6, store.items.size)
  }

  @Test
  fun artworkIsTheServersIfItHasIt() {
    val blog = store.feeds.first { it.id == "blog" }
    assertNull(store.artwork(blog))
    val pictures = server.url + "api/v1/images/"
    assertEquals(
        Picture(copy = pictures + "ab", original = "o"),
        store.artwork(blog.copy(imageId = "ab", image = "o")),
    )
    assertNull("an older server", store.artwork(item(11))?.copy)
  }

  @Test
  fun signingOutTellsTheServer() {
    store.signOut()
    assertFalse(store.isConfigured)
    waitUntil("told") { server.changes.any { it == "DELETE /api/v1/me" } }
  }

  @Test
  fun signingOutForgetsEverything() {
    store.forget()
    assertFalse(store.isConfigured)
    assertTrue(store.feeds.isEmpty() && store.items.isEmpty() && store.queue == null)
  }
}
