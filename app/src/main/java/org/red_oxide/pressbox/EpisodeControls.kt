// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

package org.red_oxide.pressbox

import android.text.format.Formatter
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistAddCheck
import androidx.compose.material.icons.filled.DownloadForOffline
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Downloading
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.OndemandVideo
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

// An episode's controls in its article's bottom bar: Play, Up Next and
// Download.

/**
 * Plays an episode, or pauses it: what is downloaded (the video, if that was saved), otherwise the
 * audio.
 */
@Composable
fun PlayAction(store: Store, item: Item) {
  val playback = store.playback
  // Playing (or paused) the way this button plays it.
  val mine = playback.isCurrent(item) && playback.isVideo == playback.downloadedVideo(item)
  val label =
      when {
        mine -> if (playback.isPlaying) "Pause" else "Resume"
        item.position > 0 -> "Resume from ${formatTime(item.position.toDouble())}"
        else -> "Play"
      }
  Action(
      label,
      if (mine && playback.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
      tint = Theme.palette.accent,
  ) {
    playback.play(item)
  }
}

/** Adds an episode to Up Next, or takes it out. */
@Composable
fun UpNextAction(store: Store, item: Item) {
  val queued = store.isQueued(item)
  Action(
      if (queued) "Remove from Up Next" else "Add to Up Next",
      if (queued) Icons.AutoMirrored.Filled.PlaylistAddCheck
      else Icons.AutoMirrored.Filled.PlaylistAdd,
  ) {
    store.haptic(if (queued) Feedback.Kind.Toggle else Feedback.Kind.Added)
    if (queued) store.dequeue(item) else store.enqueue(item)
  }
}

/**
 * Saves an episode to play offline: its audio, or its video; shows the progress, and removes it.
 */
@Composable
fun DownloadAction(store: Store, item: Item) {
  if (DownloadFiles.enclosure(item, video = false) == null) return
  val downloads = store.downloads
  val canVideo = DownloadFiles.enclosure(item, video = true) != null
  val context = LocalContext.current
  var expanded by remember { mutableStateOf(false) }
  val close = { expanded = false }
  val state = downloads.state(item.id)
  Box {
    when (state) {
      DownloadState.None -> Action("Download", Icons.Outlined.Download) { expanded = true }
      is DownloadState.Downloading ->
          Action("Downloading", Icons.Outlined.Downloading) { expanded = true }
      is DownloadState.Saved ->
          Action("Downloaded", Icons.Filled.DownloadForOffline) { expanded = true }
      is DownloadState.Failed ->
          Action("Download failed", Icons.Outlined.ErrorOutline, tint = Theme.palette.error) {
            expanded = true
          }
    }
    DropdownMenu(expanded = expanded, onDismissRequest = close) {
      when (state) {
        DownloadState.None -> {
          MenuChoice("Download", Icons.Outlined.Download, close) { downloads.download(item) }
          if (canVideo) {
            MenuChoice("Download video", Icons.Outlined.OndemandVideo, close) {
              downloads.download(item, video = true)
            }
          }
        }
        is DownloadState.Downloading -> {
          val percent = (state.fraction * 100).toInt()
          MenuNote(
              when {
                percent > 0 -> "Downloading, $percent%"
                downloads.cellular -> "Waiting to download"
                else -> "Waiting for Wi-Fi"
              }
          )
          MenuChoice("Cancel download", Icons.Outlined.Cancel, close) { downloads.remove(item.id) }
        }
        is DownloadState.Saved -> {
          val kind = if (state.download.video) "Video" else "Audio"
          MenuNote("$kind saved, ${Formatter.formatShortFileSize(context, state.download.bytes)}")
          if (!state.download.video && canVideo) {
            MenuChoice("Download video instead", Icons.Outlined.OndemandVideo, close) {
              downloads.download(item, video = true)
            }
          }
          MenuChoice("Remove download", Icons.Outlined.Delete, close) { downloads.remove(item.id) }
        }
        is DownloadState.Failed -> {
          MenuNote("Download failed: ${state.message}")
          MenuChoice("Try again", Icons.Outlined.Refresh, close) { downloads.download(item) }
        }
      }
    }
  }
}

/** A line of a menu that only says something. */
@Composable
private fun MenuNote(text: String) {
  DropdownMenuItem(text = { Text(text) }, onClick = {}, enabled = false)
}

/** An episode's length, season and number, and where it was left. */
fun episodeFacts(item: Item): List<String> {
  val media = item.media ?: return emptyList()
  return listOfNotNull(
      media.duration?.let { formatTime(it.toDouble()) },
      when {
        media.episode == null -> null
        media.season != null -> "Season ${media.season}, episode ${media.episode}"
        else -> "Episode ${media.episode}"
      },
      if (item.position > 0) "Left at ${formatTime(item.position.toDouble())}" else null,
  )
}
