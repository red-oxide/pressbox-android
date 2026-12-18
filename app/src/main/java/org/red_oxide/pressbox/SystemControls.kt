// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

package org.red_oxide.pressbox

import android.app.Activity
import android.os.Bundle
import android.service.quicksettings.Tile as QuickTile
import android.service.quicksettings.TileService
import kotlinx.coroutines.launch

/**
 * Play or pause in Quick Settings, without opening the app: what plays, the episode last played, or
 * the first in Up Next.
 */
class PlaybackTile : TileService() {
  override fun onStartListening() {
    val tile = qsTile ?: return
    val playback = store.playback
    tile.state = if (playback.isPlaying) QuickTile.STATE_ACTIVE else QuickTile.STATE_INACTIVE
    tile.subtitle = if (playback.isPlaying) "Playing" else "Play or pause"
    tile.updateTile()
  }

  override fun onClick() {
    val store = store
    store.scope.launch {
      store.playback.toggle()
      onStartListening()
    }
  }
}

/**
 * The shortcuts of the app's icon (res/xml/shortcuts.xml), which automation apps and launchers'
 * gestures can run too: each does its thing and shows nothing.
 */
class ControlActivity : Activity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val store = store
    val action = intent?.action
    store.scope.launch {
      when (action) {
        PLAY_PAUSE -> store.playback.toggle()
        SKIP_FORWARD -> store.playback.skipFromOutside(forward = true)
        SKIP_BACK -> store.playback.skipFromOutside(forward = false)
      }
    }
    finish()
  }

  private companion object {
    const val PLAY_PAUSE = "org.red_oxide.pressbox.PLAY_PAUSE"
    const val SKIP_FORWARD = "org.red_oxide.pressbox.SKIP_FORWARD"
    const val SKIP_BACK = "org.red_oxide.pressbox.SKIP_BACK"
  }
}
