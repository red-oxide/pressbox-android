// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

package org.red_oxide.pressbox

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi
import androidx.glance.appwidget.GlanceRemoteViews
import androidx.media3.common.Player
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config

/** What runs without a screen: [PlaybackService] and [DownloadWorker], with the app's own store. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [SDK], application = TestApp::class)
class BackgroundTest {
  private val server = FakePressbox()
  private val app = RuntimeEnvironment.getApplication()
  private val store by lazy { app.store }
  private lateinit var service: ServiceController<PlaybackService>

  @Before
  fun start() {
    server.start()
    WorkManagerTestInitHelper.initializeTestWorkManager(app)
    app.getSharedPreferences("settings", Context.MODE_PRIVATE).edit {
      putString("server", server.url)
      putBoolean("downloadAutomatically", false)
    }
    store.select(Source.All)
    store.reloadAsync()
    waitUntil("loaded") { store.items.size == 7 && store.queue != null }
    service = Robolectric.buildService(PlaybackService::class.java).create()
  }

  @After
  fun stop() {
    service.destroy()
    server.stop()
  }

  private fun item(id: Long) = store.items.single { it.id == id }

  private val player: Player
    get() = store.playback.player!!

  private fun load(id: Long) {
    player.setMediaItem(store.playback.mediaItem(item(id), video = false)!!)
    waitUntil("followed") { store.playback.item?.id == id }
  }

  @Test
  fun followsThePlayerAndQueuesUpNextAfterIt() {
    store.playback.updateDefaultSpeed(1.5f)
    load(11)
    assertEquals(11L, store.playback.lastEpisode)
    assertEquals(1.5f, player.playbackParameters.speed)
    waitUntil("chapters") { store.playback.chapters.size == 2 }
    waitUntil("Up Next's first follows") { player.mediaItemCount == 2 }
    assertEquals(12L, player.getMediaItemAt(1).itemId)

    store.playback.updateSleepTimer(SleepTimer.EndOfEpisode)
    assertEquals("nothing to run on into", 1, player.mediaItemCount)
    store.playback.updateSleepTimer(null)
    assertEquals(2, player.mediaItemCount)

    player.seekToNextMediaItem()
    waitUntil("moved on") { store.playback.item?.id == 12L }
    assertEquals("the one before is gone", 0, player.currentMediaItemIndex)
  }

  @Test
  fun aPodcastKeepsItsOwnSpeed() {
    load(11)
    store.playback.nextSpeed()
    assertEquals(1.25f, player.playbackParameters.speed)
    load(14)
    assertEquals("another podcast doesn't", 1f, player.playbackParameters.speed)
    load(12)
    assertEquals(1.25f, player.playbackParameters.speed)
  }

  @Test
  fun stoppingSavesThePosition() {
    load(11)
    store.playback.seekTo(100.0)
    store.playback.stop()
    waitUntil("saved") { server.changes.any { it.endsWith("""{"position":100}""") } }
    assertNull(store.playback.item)
    assertEquals(100, item(11).position)
    assertFalse(item(11).read)
  }

  @Test
  fun stoppingNearTheEndFinishes() {
    load(11)
    store.playback.seekTo(3590.0)
    store.playback.stop()
    waitUntil("read") { item(11).read && server.changes.any { "items/11/read" in it } }
    assertEquals(0, item(11).position)
  }

  @Test
  fun theSleepTimerPauses() {
    load(11)
    player.play()
    store.playback.updateSleepTimer(SleepTimer.Minutes(15))
    pass(15 * 60_000L + 1)
    assertFalse(player.playWhenReady)
    assertNull(store.playback.sleepTimer)
  }

  private fun runDownload(id: Long): ListenableWorker.Result {
    val worker =
        TestListenableWorkerBuilder<DownloadWorker>(app)
            .setInputData(workDataOf(DownloadWorker.ID to id))
            .build()
    val result = worker.startWork()
    waitUntil("downloaded") { result.isDone }
    return result.get()
  }

  @Test
  fun downloadsAnEpisodeAndPlaysTheFile() {
    val downloads = store.downloads
    downloads.download(item(11))
    assertEquals(DownloadState.Downloading(0f), downloads.state(11))
    assertEquals(ListenableWorker.Result.success(), runDownload(11))
    val file = downloads.file(11, video = false)!!
    assertArrayEquals(FakePressbox.MEDIA, file.readBytes())
    assertNull("no token for the episode's host", server.mediaRequests[0].headers["Authorization"])
    assertEquals(
        "file",
        store.playback.mediaItem(item(11), video = false)?.localConfiguration?.uri?.scheme,
    )
    // Read, here or anywhere: done with.
    store.setReadAsync(item(11), true)
    waitUntil("removed") { downloads.state(11) == DownloadState.None }
    assertFalse(file.exists())
  }

  @Test
  fun anInterruptedDownloadCarriesOn() {
    val downloads = store.downloads
    downloads.download(item(11))
    downloads.partial(downloads.task(11)!!).writeBytes(FakePressbox.MEDIA.copyOf(150_000))
    assertEquals(ListenableWorker.Result.success(), runDownload(11))
    assertEquals("bytes=150000-", server.mediaRequests.single().headers["Range"])
    assertArrayEquals(FakePressbox.MEDIA, downloads.file(11, video = false)!!.readBytes())
  }

  @Test
  fun theNewestUnreadEpisodesDownloadByThemselves() {
    store.downloads.updateAutomatic(true)
    store.reloadAsync()
    waitUntil("asked for") { store.downloads.progress.size == 4 }
    store.setReadAsync(item(13), true)
    waitUntil("dropped") { 13L !in store.downloads.progress }
  }

  @OptIn(ExperimentalGlanceRemoteViewsApi::class)
  @Test
  fun widgetsDrawWhatTheAppLeft() {
    waitUntil("written") { WidgetStore.snapshot.value.unread == 7 }
    val snapshot = WidgetStore.snapshot.value
    assertTrue(snapshot.configured)
    assertEquals(7, snapshot.latest.size)
    assertEquals(12L, snapshot.upNext.first().id)
    var drawn: RemoteViews? = null
    store.scope.launch {
      drawn =
          GlanceRemoteViews()
              .compose(app, DpSize(300.dp, 240.dp)) { UnreadContent(snapshot) }
              .remoteViews
    }
    waitUntil("drawn") { drawn != null }
    val words = words(drawn!!.apply(app, FrameLayout(app)))
    assertTrue("$words", "Unread" in words && "7" in words)
    assertTrue("$words", words.any { it.startsWith("Article 1") })
  }

  private fun words(view: View): List<String> =
      when (view) {
        is TextView -> listOf(view.text.toString())
        is ViewGroup -> (0 until view.childCount).flatMap { words(view.getChildAt(it)) }
        else -> emptyList()
      }
}
