// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

package org.red_oxide.pressbox

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.os.bundleOf
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlin.coroutines.resume
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

/** Pauses playback after a while, or at the end of the episode. */
sealed interface SleepTimer {
  data class Minutes(val minutes: Int) : SleepTimer

  data object EndOfEpisode : SleepTimer
}

/** The speeds the speed button steps through. */
val playbackSpeeds = listOf(1f, 1.25f, 1.5f, 1.75f, 2f, 0.75f)

/** "1.5×". */
fun speedLabel(speed: Float): String =
    (if (speed % 1f == 0f) speed.toInt().toString() else speed.toString()) + "×"

/** The speed after [speed] in [playbackSpeeds]. */
fun speedAfter(speed: Float): Float =
    playbackSpeeds[(playbackSpeeds.indexOf(speed) + 1) % playbackSpeeds.size]

/** `m:ss`, or `h:mm:ss` from an hour. */
fun formatTime(seconds: Double): String {
  val s = if (seconds.isFinite()) maxOf(0, seconds.toLong()) else 0
  val (h, m, sec) = Triple(s / 3600, s / 60 % 60, s % 60)
  return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

/** Where to start an episode: where it was left, or the top if that was near the end. */
fun startAt(item: Item): Int {
  val duration = item.media?.duration
  return if (duration != null && item.position >= duration - Playback.NEAR_END) 0 else item.position
}

/**
 * The episode playing, and what controls it. [PlaybackService] has the player itself, and hands it
 * over with [attach]; this starts the service when there is something to play. Used from the main
 * thread.
 */
class Playback(private val context: Context, private val store: Store) {
  private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

  /** The player of [PlaybackService], while that runs; also what the video view draws. */
  var player by mutableStateOf<Player?>(null)
    private set

  /** Keeps the service bound, and so running, while the app is on screen. */
  private var controller: MediaController? = null
  private var connecting: Deferred<MediaController?>? = null
  private var onScreen = false

  /** The episode playing (or paused); `null` when stopped. */
  var item by mutableStateOf<Item?>(null)
    private set

  var isVideo by mutableStateOf(false)
    private set

  var isPlaying by mutableStateOf(false)
    private set

  /** Waiting for the network. */
  var isLoading by mutableStateOf(false)
    private set

  /** Seconds into the episode. */
  var position by mutableStateOf(0.0)
    private set

  /** Seconds, once known. */
  var duration by mutableStateOf<Double?>(null)
    private set

  var speed by mutableStateOf(1f)
    private set

  var chapters by mutableStateOf(listOf<Chapter>())
    private set

  var errorMessage by mutableStateOf<String?>(null)
    private set

  /** The full player is showing. */
  var showPlayer by mutableStateOf(false)

  /** The video fills the screen. */
  var fullScreen by mutableStateOf(false)

  // Settings

  /** Seconds the skip buttons jump, here and on the lock screen. */
  var skipBack by mutableStateOf(skipChoice("skipBack", 10))
    private set

  var skipForward by mutableStateOf(skipChoice("skipForward", 30))
    private set

  /** Told when a skip length changes, for the notification's buttons. */
  var onSkipsChanged: (() -> Unit)? = null

  /** The speed for podcasts without one of their own. */
  var defaultSpeed by
      mutableStateOf(prefs.getFloat("defaultSpeed", 1f).takeIf { it in playbackSpeeds } ?: 1f)
    private set

  private val feedSpeeds = context.getSharedPreferences("feedSpeeds", Context.MODE_PRIVATE)

  private fun skipChoice(key: String, default: Int): Int =
      prefs.getInt(key, default).takeIf { it in SKIP_CHOICES } ?: default

  fun updateSkipBack(seconds: Int) {
    skipBack = seconds
    prefs.edit { putInt("skipBack", seconds) }
    onSkipsChanged?.invoke()
  }

  fun updateSkipForward(seconds: Int) {
    skipForward = seconds
    prefs.edit { putInt("skipForward", seconds) }
    onSkipsChanged?.invoke()
  }

  fun updateDefaultSpeed(value: Float) {
    defaultSpeed = value
    prefs.edit { putFloat("defaultSpeed", value) }
    item?.let { player?.setPlaybackSpeed(speedOf(it.feedId)) }
  }

  /** A podcast's own speed (the last one set while one of its episodes played), or the default. */
  fun speedOf(feedId: String?): Float =
      if (feedId == null) defaultSpeed else feedSpeeds.getFloat(feedId, defaultSpeed)

  /**
   * The episode last played and not finished, kept so the app reopens on it (paused), and the
   * widget and the system's media controls resume it.
   */
  var lastEpisode: Long?
    get() = prefs.getLong("lastEpisode", 0).takeIf { it != 0L }
    set(value) {
      if (value == lastEpisode) return
      prefs.edit { if (value == null) remove("lastEpisode") else putLong("lastEpisode", value) }
    }

  // The service

  /** Starts [PlaybackService] if it isn't running, and gives its player. */
  private suspend fun ready(): Player? {
    if (controller?.isConnected != true) {
      val pending =
          connecting
              ?: store.scope
                  .async {
                    val token =
                        SessionToken(context, ComponentName(context, PlaybackService::class.java))
                    MediaController.Builder(context, token).buildAsync().await(context)
                  }
                  .also { connecting = it }
      controller = pending.await()
      connecting = null
    }
    return player
  }

  private fun release() {
    controller?.release()
    controller = null
  }

  /** The app came on screen: follow what plays. */
  fun onStart() {
    onScreen = true
    store.scope.launch { ready() }
  }

  /** The app left the screen. The service goes on by itself if it is playing. */
  fun onStop() {
    onScreen = false
    release()
  }

  /** Runs [body] for something outside the app's screens, like the widget's button. */
  private suspend fun briefly(body: suspend () -> Unit) {
    ready()
    body()
    // Playing, the service needs a moment to become a foreground service, which stands by itself.
    delay(3000)
    if (!onScreen) release()
  }

  fun attach(player: Player) {
    this.player = player
  }

  /** The service is gone, with whatever was paused in it. [restore] loads that again. */
  fun detach() {
    player = null
    clear()
  }

  private fun clear() {
    item = null
    isPlaying = false
    isLoading = false
    chapters = emptyList()
    showPlayer = false
    fullScreen = false
  }

  /** Takes in what the player says: after its events, and every second while it plays. */
  fun follow() {
    val player = player ?: return
    val media = player.currentMediaItem
    val id = media.itemId
    if (id == null) {
      if (item != null) clear()
      return
    }
    if (item?.id != id) {
      errorMessage = null
      chapters = emptyList()
      // An episode no list here has any more is still named, by what the player knows.
      val known = store.item(id)
      item =
          known
              ?: Item(
                  id = id,
                  feedId = media.feedId ?: "",
                  title = media?.mediaMetadata?.title?.toString() ?: "",
                  published = 0,
                  read = false,
                  starred = false,
              )
      duration = item?.media?.duration?.toDouble()
      store.scope.launch {
        if (known == null) store.fetch(id)?.let { if (item?.id == id) item = it }
        loadChapters(id)
      }
    }
    val wasPlaying = isPlaying
    isVideo = media?.mediaMetadata?.extras?.getBoolean(VIDEO) ?: false
    isPlaying =
        player.playWhenReady &&
            player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE &&
            player.playbackState != Player.STATE_IDLE &&
            player.playbackState != Player.STATE_ENDED
    isLoading = player.playbackState == Player.STATE_BUFFERING
    if (isPlaying) errorMessage = null
    position = player.currentPosition / 1000.0
    player.duration.takeIf { it != C.TIME_UNSET && it > 0 }?.let { duration = it / 1000.0 }
    speed = player.playbackParameters.speed
    if (isPlaying != wasPlaying) store.updateWidgets()
  }

  fun failed(message: String) {
    errorMessage = message
  }

  private suspend fun loadChapters(id: Long) {
    if (store.item(id)?.media?.chapters == null) return
    val loaded = store.chapters(id)
    // Unless another episode has started meanwhile.
    if (item?.id == id) chapters = loaded
  }

  /** The episode [player] was on played to the end, with nothing after it. */
  fun ended() {
    val item = item ?: return
    lastEpisode = null
    clearSleepTimer()
    clear()
    store.scope.launch { store.finished(item) }
  }

  // What to play

  /** The episode's download is its video. */
  fun downloadedVideo(item: Item): Boolean = store.downloads.saved[item.id]?.video == true

  fun isCurrent(item: Item): Boolean = this.item?.id == item.id

  /**
   * Starts an episode (its video, with [video]), resuming where it was left; or, if it is the one
   * playing that way, pauses or resumes it. Without [video], it plays what is downloaded: the video
   * if that was saved, otherwise the audio.
   */
  fun play(episode: Item, video: Boolean? = null) {
    store.scope.launch { load(episode, video, autoplay = true) }
  }

  /** As [play]; without [autoplay], the episode is only loaded, paused at its position. */
  private suspend fun load(episode: Item, video: Boolean?, autoplay: Boolean) {
    val player = ready() ?: return
    val wantsVideo = video ?: downloadedVideo(episode)
    val switching = isCurrent(episode)
    if (switching && isVideo == wantsVideo) {
      if (autoplay) togglePause()
      return
    }
    val latest = store.item(episode.id) ?: episode
    // Switching between an episode's audio and video carries on from where the other stopped.
    val start = if (switching) position.toInt() else startAt(latest)
    val media = mediaItem(latest, wantsVideo, start) ?: return
    if (!switching) {
      leave()
      clearSleepTimer()
    }
    errorMessage = null
    player.setMediaItem(media, start * 1000L)
    if (autoplay) {
      player.prepare()
      player.play()
    }
    // Not prepared without autoplay, so nothing shows in the notifications until it plays.
  }

  /** Leaving the episode playing: saves its position, or, near the end, finishes it. */
  private fun leave() {
    val item = item ?: return
    val at = position.toInt()
    val nearEnd = duration?.let { position >= it - NEAR_END } ?: false
    store.scope.launch { if (nearEnd) store.finished(item) else store.savePosition(item.id, at) }
  }

  /**
   * A media item that plays [item] (its video, with [video]), or `null` if it has nothing to play:
   * the downloaded file, when there is one.
   */
  fun mediaItem(item: Item, video: Boolean, start: Int = startAt(item)): MediaItem? {
    val media = item.media ?: return null
    val enclosure = (if (video) media.video else media.audio) ?: return null
    val file = store.downloads.file(item.id, video)
    val feed = store.feedTitle(item.feedId)
    val metadata =
        MediaMetadata.Builder()
            .setTitle(item.title)
            .setArtist(feed)
            .setAlbumTitle(feed)
            // Loaded by the service, which has the token for the server's (see [artworkLoader]).
            .apply {
              store.artwork(item)?.let { setArtworkUri(Uri.parse(it.copy ?: it.original)) }
            }
            .setExtras(bundleOf(START to start, FEED to item.feedId, VIDEO to video))
            .build()
    return MediaItem.Builder()
        .setMediaId(item.id.toString())
        .setMediaMetadata(metadata)
        .apply {
          if (file != null) setUri(Uri.fromFile(file))
          else setUri(enclosure.url).setMimeType(enclosure.mime)
        }
        .build()
  }

  /**
   * Keeps the first episode in Up Next (other than the one playing) after it in the player's
   * playlist, so playback runs on into it without stopping; or nothing, with the sleep timer set to
   * the end of the episode.
   */
  fun syncNext() {
    val player = player ?: return
    val playing = player.currentMediaItem.itemId ?: return
    val next =
        if (sleepTimer == SleepTimer.EndOfEpisode) null
        else
            store.queue
                .orEmpty()
                .firstOrNull { it.id != playing }
                ?.let { mediaItem(it, downloadedVideo(it)) }
    val after = player.currentMediaItemIndex + 1
    if (after < player.mediaItemCount) {
      val there = player.getMediaItemAt(after)
      val same =
          there.itemId == next.itemId &&
              there.localConfiguration?.uri == next?.localConfiguration?.uri &&
              there.mediaMetadata.extras?.getInt(START) ==
                  next?.mediaMetadata?.extras?.getInt(START)
      if (same && player.mediaItemCount == after + 1) return
      player.removeMediaItems(after, player.mediaItemCount)
    }
    if (next != null) player.addMediaItem(next)
  }

  /** The episode last played, if it isn't finished; here or on another device. */
  private suspend fun unfinished(): Item? {
    val id = lastEpisode ?: return null
    // Offline and not cached: try again next time.
    val episode = store.fetch(id) ?: return null
    if (episode.isEpisode && !episode.read) return episode
    lastEpisode = null
    return null
  }

  /**
   * Loads (paused) the episode last played, so the app and the widget pick up where it stopped
   * instead of at the start of Up Next.
   */
  suspend fun restore() {
    if (item != null || lastEpisode == null) return
    if (ready()?.currentMediaItem != null) return
    val episode = unfinished() ?: return
    if (item == null) load(episode, video = null, autoplay = false)
  }

  /** What to resume when the system asks, for headphones or its media controls. */
  suspend fun resumable(): MediaItem? {
    val episode = unfinished() ?: store.queue?.firstOrNull() ?: return null
    return mediaItem(episode, downloadedVideo(episode))
  }

  // Controls

  /** For outside the app: pauses or resumes the episode last played, or plays Up Next's first. */
  suspend fun toggle() = briefly {
    restore()
    if (item != null) togglePause()
    else store.queue?.firstOrNull()?.let { load(it, video = null, autoplay = true) }
  }

  /** For outside the app: skips in the episode playing, as far as set in Settings. */
  suspend fun skipFromOutside(forward: Boolean) = briefly { if (item != null) skip(forward) }

  fun togglePause() {
    val player = player ?: return
    if (isPlaying) {
      player.pause()
    } else {
      if (player.playbackState == Player.STATE_IDLE) player.prepare()
      player.play()
    }
  }

  fun pause() {
    player?.pause()
  }

  fun seekTo(seconds: Double) {
    val player = player ?: return
    val to = duration?.let { seconds.coerceIn(0.0, it) } ?: maxOf(0.0, seconds)
    player.seekTo((to * 1000).toLong())
    position = to
  }

  fun skip(forward: Boolean) = seekTo(position + if (forward) skipForward else -skipBack)

  /**
   * The next chapter, or ([next] false) the start of this one, or the one before near its start.
   */
  fun jumpChapter(next: Boolean) {
    val starts = chapters.filter { !it.hidden }.map { it.start }
    if (next) {
      starts.firstOrNull { it > position + 0.5 }?.let { seekTo(it) }
    } else {
      seekTo(starts.lastOrNull { it < position - 3 } ?: 0.0)
    }
  }

  /** The chapter at the current position. */
  val chapter: Chapter?
    get() = chapters.filter { !it.hidden }.lastOrNull { it.start <= position }

  /**
   * Steps through [playbackSpeeds], and keeps the speed for the podcast playing: its episodes play
   * at it from now on. The default is forgotten rather than kept.
   */
  fun nextSpeed() {
    val player = player ?: return
    val item = item ?: return
    val new = speedAfter(speed)
    player.setPlaybackSpeed(new)
    speed = new
    feedSpeeds.edit {
      if (new == defaultSpeed) remove(item.feedId) else putFloat(item.feedId, new)
    }
  }

  /** Stops playing, saving the position (or, near the end, finishing). */
  fun stop() {
    leave()
    clearSleepTimer()
    // First, so the service doesn't save the position again as the player pauses.
    clear()
    player?.let {
      it.pause()
      it.clearMediaItems()
      it.stop()
    }
    store.updateWidgets()
  }

  /** Stops without saving (signing out). */
  fun discard() {
    clearSleepTimer()
    lastEpisode = null
    feedSpeeds.edit { clear() }
    clear()
    player?.clearMediaItems()
    player?.stop()
  }

  // The sleep timer. It runs here, in the app's process, which the service keeps while it plays.

  var sleepTimer by mutableStateOf<SleepTimer?>(null)
    private set

  /** When a timed sleep timer pauses, in milliseconds. */
  var sleepAt by mutableStateOf<Long?>(null)
    private set

  private var sleepJob: Job? = null

  /** Sets the sleep timer, or (`null`) turns it off. */
  fun updateSleepTimer(timer: SleepTimer?) {
    clearSleepTimer()
    sleepTimer = timer
    if (timer is SleepTimer.Minutes) {
      val ms = timer.minutes * 60_000L
      sleepAt = System.currentTimeMillis() + ms
      sleepJob =
          store.scope.launch {
            delay(ms)
            pause()
            sleepJob = null
            clearSleepTimer()
          }
    }
    syncNext()
  }

  private fun clearSleepTimer() {
    sleepJob?.cancel()
    sleepJob = null
    sleepTimer = null
    sleepAt = null
  }

  companion object {
    /** Stopping this close to the end (seconds) counts as finishing. */
    const val NEAR_END = 30

    /** The sleep timer's choices, in minutes. */
    val SLEEP_MINUTES = listOf(15, 30, 45, 60)

    /** The skip lengths Settings offers, in seconds. */
    val SKIP_CHOICES = listOf(5, 10, 15, 30, 45, 60)

    // In a media item's metadata: where it starts when the player moves on to it (seconds), its
    // podcast, and whether it is the video.
    const val START = "start"
    const val FEED = "feed"
    const val VIDEO = "video"
  }
}

/** The pressbox item a media item plays. */
val MediaItem?.itemId: Long?
  get() = this?.mediaId?.toLongOrNull()

/** Its podcast. */
val MediaItem?.feedId: String?
  get() = this?.mediaMetadata?.extras?.getString(Playback.FEED)

/** The future's result, or `null` if it failed. */
private suspend fun <T> ListenableFuture<T>.await(context: Context): T? =
    suspendCancellableCoroutine { waiting ->
      addListener(
          { waiting.resume(runCatching { get() }.getOrNull()) },
          ContextCompat.getMainExecutor(context),
      )
    }
