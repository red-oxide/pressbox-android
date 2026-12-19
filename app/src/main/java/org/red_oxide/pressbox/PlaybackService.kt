// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

package org.red_oxide.pressbox

import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Plays podcast episodes in the background with ExoPlayer, behind a media session: the
 * notification, the lock screen, headphones and Bluetooth controls all reach it.
 *
 * The app's [Store] and [Playback] run in the same process, with or without a screen, so this tells
 * them what the player does: the position is saved every [SAVE_EVERY] seconds while playing and on
 * pause, and an episode that plays to the end is marked read. Each media item's id is the pressbox
 * item id.
 *
 * Up Next: the first episode in it waits in the player's playlist after the one playing, so
 * playback runs on into it without stopping (a service can't always start playing again from the
 * background once it has stopped).
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
  companion object {
    const val SAVE_EVERY = 15
  }

  private var session: MediaSession? = null
  private val playback by lazy { store.playback }
  private var ticking: Job? = null

  /** The episode the player is on, to tell which one finished when it moves to the next. */
  private var current: Item? = null

  override fun onCreate() {
    super.onCreate()
    val player =
        ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                    .build(),
                /* handleAudioFocus= */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            // For the video view's own buttons; the session has [SkippingPlayer].
            .setSeekBackIncrementMs(playback.skipBack * 1000L)
            .setSeekForwardIncrementMs(playback.skipForward * 1000L)
            .build()
    player.addListener(Follower(player))
    session =
        MediaSession.Builder(this, SkippingPlayer(player, playback))
            .setCallback(Resumption())
            .setMediaButtonPreferences(skipButtons())
            .setBitmapLoader(artworkLoader(store, this))
            .build()
    playback.onSkipsChanged = { session?.setMediaButtonPreferences(skipButtons()) }
    playback.attach(player)
  }

  private inner class Follower(private val player: ExoPlayer) : Player.Listener {
    override fun onEvents(player: Player, events: Player.Events) = playback.follow()

    override fun onIsPlayingChanged(isPlaying: Boolean) {
      ticking?.cancel()
      if (isPlaying) {
        ticking =
            store.scope.launch {
              var seconds = 0
              while (isActive) {
                delay(1000)
                playback.follow()
                seconds += 1
                if (seconds % SAVE_EVERY == 0) save()
                // The widget's progress bar.
                if (seconds % 60 == 0) store.updateWidgets()
              }
            }
      } else if (player.playbackState != Player.STATE_ENDED) {
        save()
      }
    }

    private fun save() {
      val id = player.currentMediaItem.itemId ?: return
      // Being stopped: [Playback.stop] saves it, or marks it finished.
      if (playback.item?.id != id) return
      val seconds = (player.currentPosition / 1000).toInt()
      store.scope.launch { store.savePosition(id, seconds) }
    }

    override fun onPlaybackStateChanged(state: Int) {
      if (state == Player.STATE_ENDED && player.currentMediaItem != null) {
        playback.ended()
        player.clearMediaItems()
        player.stop()
      }
    }

    override fun onPlayerError(error: PlaybackException) {
      playback.failed(error.cause?.message ?: error.message ?: "The episode couldn't be played.")
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
      val previous = current
      val id = mediaItem.itemId
      // Only the one playing and the one after it stay in the playlist.
      if (player.currentMediaItemIndex > 0) player.removeMediaItems(0, player.currentMediaItemIndex)
      // The podcast's own speed.
      player.setPlaybackSpeed(playback.speedOf(mediaItem.feedId))
      val ended = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO
      if (ended) {
        // Played to the end, and on to the next in Up Next: resume it where it was left.
        val start = mediaItem?.mediaMetadata?.extras?.getInt(Playback.START) ?: 0
        if (start > 0) player.seekTo(start * 1000L)
      }
      playback.follow()
      current = playback.item
      if (id == null) return
      playback.lastEpisode = id
      store.updateWidgets()
      store.scope.launch {
        // The server takes a finished episode out of Up Next as it marks it read, so this comes
        // first.
        if (ended && previous != null && previous.id != id) store.finished(previous)
        playback.syncNext()
        store.refreshQueue()
      }
    }
  }

  /** Back and forward, as far as set in Settings, beside play and pause. */
  private fun skipButtons(): List<CommandButton> {
    val back = playback.skipBack
    val forward = playback.skipForward
    return listOf(
        CommandButton.Builder(
                when (back) {
                  5 -> CommandButton.ICON_SKIP_BACK_5
                  10 -> CommandButton.ICON_SKIP_BACK_10
                  15 -> CommandButton.ICON_SKIP_BACK_15
                  30 -> CommandButton.ICON_SKIP_BACK_30
                  else -> CommandButton.ICON_SKIP_BACK
                }
            )
            .setPlayerCommand(Player.COMMAND_SEEK_BACK)
            .setDisplayName("Back $back seconds")
            .setSlots(CommandButton.SLOT_BACK)
            .build(),
        CommandButton.Builder(
                when (forward) {
                  5 -> CommandButton.ICON_SKIP_FORWARD_5
                  10 -> CommandButton.ICON_SKIP_FORWARD_10
                  15 -> CommandButton.ICON_SKIP_FORWARD_15
                  30 -> CommandButton.ICON_SKIP_FORWARD_30
                  else -> CommandButton.ICON_SKIP_FORWARD
                }
            )
            .setPlayerCommand(Player.COMMAND_SEEK_FORWARD)
            .setDisplayName("Forward $forward seconds")
            .setSlots(CommandButton.SLOT_FORWARD)
            .build(),
    )
  }

  /** Resumes the episode last played, for headphones and the system's media controls. */
  private inner class Resumption : MediaSession.Callback {
    override fun onPlaybackResumption(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
      val result = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
      store.scope.launch {
        val media = playback.resumable()
        if (media == null) {
          result.setException(UnsupportedOperationException("Nothing to resume."))
        } else {
          val start = media.mediaMetadata.extras?.getInt(Playback.START) ?: 0
          result.set(MediaSession.MediaItemsWithStartPosition(listOf(media), 0, start * 1000L))
        }
      }
      return result
    }
  }

  override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

  /** Swiped away from recent apps: keep playing only if it is playing. */
  override fun onTaskRemoved(rootIntent: Intent?) {
    val player = session?.player
    if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
      stopSelf()
    }
  }

  override fun onDestroy() {
    ticking?.cancel()
    playback.onSkipsChanged = null
    playback.detach()
    session?.run {
      player.release()
      release()
    }
    session = null
    super.onDestroy()
  }
}

/**
 * Gives the session the skip lengths set in Settings, which ExoPlayer only takes when it is built.
 */
@OptIn(UnstableApi::class)
private class SkippingPlayer(player: Player, private val playback: Playback) :
    ForwardingPlayer(player) {
  override fun getSeekBackIncrement(): Long = playback.skipBack * 1000L

  override fun getSeekForwardIncrement(): Long = playback.skipForward * 1000L

  override fun seekBack() = playback.skip(forward = false)

  override fun seekForward() = playback.skip(forward = true)
}
