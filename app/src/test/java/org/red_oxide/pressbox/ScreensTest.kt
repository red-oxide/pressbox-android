// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

package org.red_oxide.pressbox

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.core.content.edit
import androidx.work.testing.WorkManagerTestInitHelper
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.request.allowHardware
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The screens against a fake server. Each test also draws what it saw into build/screens, which CI
 * keeps as an artifact.
 */
@OptIn(DelicateCoilApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [SDK], qualifiers = "w411dp-h891dp-xhdpi")
class ScreensTest {
  @get:Rule val compose = createComposeRule()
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
    // Drawn in software (see [draw]), which hardware bitmaps can't be.
    SingletonImageLoader.setUnsafe(ImageLoader.Builder(app).allowHardware(false).build())
    store = Store(app, FakeTokens())
    compose.setContent { PressboxTheme { App(store, onUnlock = {}) } }
    store.reloadAsync()
    see("Ballpark Radio")
    // Nothing moves any more.
    until { store.queue != null && store.serverVersion != null && !store.isLoading }
    compose.waitForIdle()
  }

  @After fun stop() = server.stop()

  /** Compose's own wait only moves its clock: the store's work is posted to the main thread. */
  private fun until(done: () -> Boolean) =
      compose.waitUntil(15_000) {
        shadowOf(Looper.getMainLooper()).idle()
        done()
      }

  private fun see(text: String) = until {
    compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
  }

  /** Artwork comes from the server, decoded on other threads. */
  private fun settle() =
      repeat(50) {
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(10)
      }

  /** Draws every window, the screen first and any menu or sheet over it. */
  private fun draw(name: String) {
    compose.waitForIdle()
    val metrics = app.resources.displayMetrics
    val image =
        Bitmap.createBitmap(metrics.widthPixels, metrics.heightPixels, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(image)
    compose.runOnUiThread {
      for (node in compose.onAllNodes(isRoot()).fetchSemanticsNodes()) {
        val view = (node.root as ViewRootForTest).view.rootView
        val at = IntArray(2).also(view::getLocationOnScreen)
        canvas.save()
        canvas.translate(at[0].toFloat(), at[1].toFloat())
        view.draw(canvas)
        canvas.restore()
      }
    }
    val folder = File("build/screens").apply { mkdirs() }
    File(folder, "$name.png").outputStream().use {
      image.compress(Bitmap.CompressFormat.PNG, 100, it)
    }
  }

  private fun press(description: String) =
      compose.onNodeWithContentDescription(description).performClick()

  @Test
  fun feedsInSectionsByTag() {
    see("listening")
    assertEquals(
        "a feed with two tags is in both",
        2,
        compose.onAllNodesWithText("Project news").fetchSemanticsNodes().size,
    )
    settle()
    draw("feeds")
    press("News")
    see("All podcasts")
    draw("feeds-podcasts")
  }

  @Test
  @Config(qualifiers = "w360dp-h740dp-xhdpi")
  fun threeTilesFitAcrossASmallPhone() {
    val tops =
        listOf("All items", "Starred", "Up Next").map {
          compose.onAllNodesWithText(it).onFirst().fetchSemanticsNode().boundsInRoot
        }
    assertEquals("one row", 1, tops.map { it.top }.toSet().size)
    assertEquals("three columns", 3, tops.map { it.left }.toSet().size)
    draw("feeds-small")
  }

  @Test
  @Config(qualifiers = "+night")
  fun feedsInDarkMode() {
    see("listening")
    settle()
    draw("feeds-dark")
  }

  @Test
  fun markAllAsReadAsksAndCanBeUndone() {
    compose.onNodeWithText("All items").performClick()
    see("Episode 12")
    settle()
    draw("items")
    press("More")
    compose.onNodeWithText("Mark all as read").performClick()
    see("Mark all 7 unread items in All items as read?")
    draw("mark-all")
    compose.onNodeWithText("Mark 7 as read").performClick()
    see("Marked 7 items as read")
    draw("undo")
    compose.onNodeWithText("Undo").performClick()
    until { store.totalUnread == 7 }
  }

  @Test
  fun holdingAnEpisodeOffersUpNext() {
    compose.onNodeWithText("All items").performClick()
    see("Episode 11")
    compose.onNode(hasText("Episode 11", substring = true)).performTouchInput { longClick() }
    see("Play next")
    draw("item-menu")
    compose.onNodeWithText("Play next").performClick()
    until { store.queue?.map { it.id } == listOf(11L, 12L) }
  }

  @Test
  fun anEpisodesBarIsForListening() {
    compose.onNodeWithText("All items").performClick()
    see("Episode 12")
    compose.onNode(hasText("Episode 12", substring = true)).performClick()
    until {
      compose
          .onAllNodesWithContentDescription("Resume from 12:34")
          .fetchSemanticsNodes()
          .isNotEmpty()
    }
    compose.onNodeWithContentDescription("Remove from Up Next").assertExists()
    press("Download")
    see("Download video")
    draw("episode-download")
  }

  @Test
  fun upNextListsTheQueue() {
    compose.onNodeWithText("Up Next").performClick()
    see("Episode 12")
    draw("up-next")
  }

  @Test
  fun settingsSayWhetherTheServerIsConnected() {
    press("Settings")
    see("Connected")
    draw("settings")
    server.failing = 503
    compose.onNodeWithText("Check now").performClick()
    see("Can't use the server")
  }

  @Test
  fun devicesAndFeedRequests() {
    server.modern = true
    press("Settings")
    compose.onNodeWithText("Signed-in devices").performClick()
    see("old laptop")
    see("This device")
    draw("devices")
    compose.onNodeWithText("Sign out").performClick()
    see("Sign old laptop out?")
    compose.onAllNodesWithText("Sign out").onLast().performClick()
    until { server.changes.any { it == "DELETE /api/v1/devices/old%20laptop" } }
    press("Back")
    compose.onNodeWithText("Ask for a feed").performClick()
    see("X Files")
    draw("feed-requests")
  }

  @Test
  fun anEmptyListSaysWhatToDo() {
    compose.onAllNodesWithText("Starred").onFirst().performClick()
    see("No starred items")
    draw("empty")
  }

  @Test
  @Config(qualifiers = "w1280dp-h800dp-xhdpi")
  fun panesOnATablet() {
    compose.onNodeWithText("All items").performClick()
    see("Episode 12")
    settle()
    draw("tablet")
  }
}
