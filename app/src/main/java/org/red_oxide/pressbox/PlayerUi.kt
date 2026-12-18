// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

package org.red_oxide.pressbox

import android.media.MediaRouter2
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material.icons.outlined.SpeakerGroup
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(onDismiss: () -> Unit, content: @Composable () -> Unit) {
  ModalBottomSheet(
      onDismissRequest = onDismiss,
      sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
  ) {
    content()
  }
}

/** An episode's chapters, in a sheet, loaded if it isn't the one playing. */
@Composable
fun ChapterSheet(store: Store, item: Item, onDismiss: () -> Unit) {
  var loaded by remember(item.id) { mutableStateOf(emptyList<Chapter>()) }
  val current = store.playback.isCurrent(item)
  LaunchedEffect(item.id, current) { if (!current) loaded = store.chapters(item.id) }
  Sheet(onDismiss) { ChapterList(store, item, if (current) store.playback.chapters else loaded) }
}

@Composable
fun TranscriptSheet(store: Store, item: Item, onDismiss: () -> Unit) {
  Sheet(onDismiss) { TranscriptList(store, item) }
}

/** An episode's chapters; while it plays, the current one is marked and a tap jumps to one. */
@Composable
fun ChapterList(store: Store, item: Item, chapters: List<Chapter>) {
  val playing = store.playback.isCurrent(item)
  val now = if (playing) store.playback.chapter else null
  val visible = chapters.filter { !it.hidden }
  if (visible.isEmpty()) {
    Text("No chapters", Modifier.padding(24.dp), color = Theme.palette.mutedText)
    return
  }
  LazyColumn {
    items(visible) { chapter ->
      Row(
          Modifier.fillMaxWidth()
              .clickable(enabled = playing) { store.playback.seekTo(chapter.start) }
              .padding(horizontal = 20.dp, vertical = 12.dp)
      ) {
        Text(
            formatTime(chapter.start),
            color = Theme.palette.mutedText,
            modifier = Modifier.width(72.dp),
        )
        Text(
            chapter.title ?: "",
            fontWeight = if (chapter == now) FontWeight.SemiBold else FontWeight.Normal,
            color = if (chapter == now) Theme.palette.accent else Theme.palette.text,
        )
      }
    }
  }
}

/** An episode's transcript; while it plays, the line being heard is highlighted and followed. */
@Composable
fun TranscriptList(store: Store, item: Item) {
  var transcript by remember { mutableStateOf<Transcript?>(null) }
  var loaded by remember { mutableStateOf(false) }
  LaunchedEffect(item.id) {
    transcript = store.transcript(item)
    loaded = true
  }
  val segments = transcript?.segments.orEmpty()
  val playing = store.playback.isCurrent(item)
  val at = store.playback.position
  val current = if (playing) segments.indexOfLast { it.start <= at && at < it.end } else -1
  val list = rememberLazyListState()
  LaunchedEffect(current) { if (current >= 0) list.animateScrollToItem(current) }
  when {
    !loaded -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(24.dp))
    transcript == null ->
        Text("No transcript", Modifier.padding(24.dp), color = Theme.palette.mutedText)
    else ->
        LazyColumn(state = list) {
          items(segments.size) { i ->
            val segment = segments[i]
            Column(
                Modifier.fillMaxWidth()
                    .clickable(enabled = playing) { store.playback.seekTo(segment.start) }
                    .padding(horizontal = 20.dp, vertical = 8.dp)
            ) {
              Text(
                  listOfNotNull(formatTime(segment.start), segment.speaker).joinToString(" · "),
                  style = MaterialTheme.typography.labelMedium,
                  color = Theme.palette.mutedText,
              )
              Text(
                  segment.text,
                  color = if (i == current) Theme.palette.accent else Theme.palette.text,
              )
            }
          }
        }
  }
}

/** A skip button's arrow with the seconds it jumps, as set in Settings. */
@Composable
private fun SkipButton(store: Store, forward: Boolean) {
  val seconds = if (forward) store.playback.skipForward else store.playback.skipBack
  IconButton(onClick = { store.playback.skip(forward) }) {
    Box(contentAlignment = Alignment.Center) {
      Icon(
          Icons.Outlined.Replay,
          contentDescription = if (forward) "Forward $seconds seconds" else "Back $seconds seconds",
          modifier = Modifier.size(32.dp).then(if (forward) Modifier.scale(-1f, 1f) else Modifier),
      )
      Text(
          seconds.toString(),
          fontSize = 9.sp,
          lineHeight = 9.sp,
          fontWeight = FontWeight.Bold,
          modifier = Modifier.padding(top = 3.dp),
      )
    }
  }
}

@Composable
private fun PlayPause(store: Store, size: Int) {
  val playing = store.playback.isPlaying
  IconButton(
      onClick = { store.playback.togglePause() },
      modifier = Modifier.size((size * 3 / 2).dp),
  ) {
    Icon(
        if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
        contentDescription = if (playing) "Pause" else "Play",
        modifier = Modifier.size(size.dp),
    )
  }
}

/**
 * The bar along the bottom while an episode plays: tap it for the full player. Back is on the left
 * and Play on the right, far apart, so a tap meant for one doesn't land on the other.
 */
@Composable
fun MiniPlayer(store: Store, modifier: Modifier = Modifier) {
  val playback = store.playback
  val item = playback.item ?: return
  Surface(modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
    Column {
      val duration = playback.duration
      if (duration != null && duration > 0) {
        LinearProgressIndicator(
            progress = { (playback.position / duration).toFloat().coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth(),
            drawStopIndicator = {},
        )
      }
      Row(
          Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        SkipButton(store, forward = false)
        Column(
            Modifier.weight(1f)
                .clickable(onClickLabel = "Open the player") { playback.showPlayer = true }
                .padding(horizontal = 8.dp, vertical = 6.dp)
        ) {
          Text(
              item.title,
              style = MaterialTheme.typography.titleSmall,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
          )
          Text(
              playback.chapter?.title ?: store.feedTitle(item.feedId),
              style = MaterialTheme.typography.bodySmall,
              color = Theme.palette.mutedText,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
          )
        }
        PlayPause(store, size = 28)
      }
    }
  }
}

/** The full player. */
@Composable
fun NowPlaying(store: Store) {
  val playback = store.playback
  val item = playback.item ?: return
  var showChapters by remember { mutableStateOf(false) }
  var showTranscript by remember { mutableStateOf(false) }
  var showUpNext by remember { mutableStateOf(false) }
  Sheet(onDismiss = { playback.showPlayer = false }) {
    Column(
        Modifier.fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp)
            .padding(bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      if (playback.isVideo) {
        VideoSurface(store, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
      } else {
        Artwork(playback.chapter?.image ?: store.artwork(item))
      }
      Text(
          item.title,
          style = MaterialTheme.typography.titleMedium,
          maxLines = 3,
          overflow = TextOverflow.Ellipsis,
          textAlign = TextAlign.Center,
      )
      Text(
          playback.chapter?.title ?: store.feedTitle(item.feedId),
          style = MaterialTheme.typography.bodyMedium,
          color = Theme.palette.mutedText,
          textAlign = TextAlign.Center,
      )
      ScrubBar(playback)
      Row(verticalAlignment = Alignment.CenterVertically) {
        val hasChapters = playback.chapters.isNotEmpty()
        IconButton(onClick = { playback.jumpChapter(next = false) }, enabled = hasChapters) {
          Icon(Icons.Filled.SkipPrevious, contentDescription = "Previous chapter")
        }
        SkipButton(store, forward = false)
        PlayPause(store, size = 48)
        SkipButton(store, forward = true)
        IconButton(onClick = { playback.jumpChapter(next = true) }, enabled = hasChapters) {
          Icon(Icons.Filled.SkipNext, contentDescription = "Next chapter")
        }
      }
      Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { playback.nextSpeed() }) { Text(speedLabel(playback.speed)) }
        SleepMenu(playback)
        if (playback.chapters.isNotEmpty()) {
          IconButton(onClick = { showChapters = true }) {
            Icon(Icons.AutoMirrored.Filled.FormatListBulleted, contentDescription = "Chapters")
          }
        }
        if (item.media?.transcripts?.isNotEmpty() == true) {
          IconButton(onClick = { showTranscript = true }) {
            Icon(Icons.Outlined.ClosedCaption, contentDescription = "Transcript")
          }
        }
        if (store.queue != null) {
          IconButton(onClick = { showUpNext = true }) {
            Icon(Icons.AutoMirrored.Outlined.PlaylistPlay, contentDescription = "Up Next")
          }
        }
        OutputButton()
        IconButton(onClick = { playback.stop() }) {
          Icon(Icons.Filled.Stop, contentDescription = "Stop")
        }
      }
      SleepNote(playback)
      playback.errorMessage?.let {
        Text(it, style = MaterialTheme.typography.bodySmall, color = Theme.palette.error)
      }
    }
  }
  if (showChapters) ChapterSheet(store, item, onDismiss = { showChapters = false })
  if (showTranscript) TranscriptSheet(store, item, onDismiss = { showTranscript = false })
  if (showUpNext) UpNextSheet(store, onDismiss = { showUpNext = false })
}

/** The progress slider and times. Dragging only seeks when let go. */
@Composable
private fun ScrubBar(playback: Playback) {
  var scrubbing by remember { mutableStateOf<Float?>(null) }
  val duration = maxOf(playback.duration ?: playback.position, 1.0)
  val shown = scrubbing?.toDouble() ?: playback.position
  Column(Modifier.fillMaxWidth()) {
    Slider(
        value = shown.toFloat().coerceIn(0f, duration.toFloat()),
        onValueChange = { scrubbing = it },
        onValueChangeFinished = {
          scrubbing?.let { playback.seekTo(it.toDouble()) }
          scrubbing = null
        },
        valueRange = 0f..duration.toFloat(),
    )
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      Text(formatTime(shown), style = MaterialTheme.typography.labelMedium)
      Spacer(Modifier.weight(1f))
      if (playback.isLoading) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
      Spacer(Modifier.weight(1f))
      playback.duration?.let {
        Text("-" + formatTime(it - shown), style = MaterialTheme.typography.labelMedium)
      }
    }
  }
}

/** The sleep timer: off, a number of minutes, or the end of the episode. */
@Composable
private fun SleepMenu(playback: Playback) {
  var expanded by remember { mutableStateOf(false) }
  Box {
    IconButton(onClick = { expanded = true }) {
      Icon(
          if (playback.sleepTimer == null) Icons.Outlined.Bedtime else Icons.Filled.Bedtime,
          contentDescription = "Sleep timer",
      )
    }
    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
      val choose = { timer: SleepTimer? ->
        expanded = false
        playback.updateSleepTimer(timer)
      }
      DropdownMenuItem(
          text = { Text("Off") },
          enabled = playback.sleepTimer != null,
          onClick = { choose(null) },
      )
      for (minutes in Playback.SLEEP_MINUTES) {
        DropdownMenuItem(
            text = { Text("$minutes minutes") },
            onClick = { choose(SleepTimer.Minutes(minutes)) },
        )
      }
      DropdownMenuItem(
          text = { Text("End of episode") },
          onClick = { choose(SleepTimer.EndOfEpisode) },
      )
    }
  }
}

@Composable
private fun SleepNote(playback: Playback) {
  val at = playback.sleepAt
  var now by remember { mutableStateOf(System.currentTimeMillis()) }
  LaunchedEffect(at) {
    while (at != null) {
      now = System.currentTimeMillis()
      delay(1000)
    }
  }
  val text =
      when {
        at != null -> "Pauses in ${formatTime((at - now) / 1000.0)}"
        playback.sleepTimer == SleepTimer.EndOfEpisode -> "Pauses at the end of this episode"
        else -> return
      }
  Text(text, style = MaterialTheme.typography.bodySmall, color = Theme.palette.mutedText)
}

/**
 * Chooses where it plays: the phone, headphones, a speaker. Older Androids only offer that in the
 * media notification.
 */
@Composable
private fun OutputButton() {
  if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
  val context = LocalContext.current
  IconButton(onClick = { MediaRouter2.getInstance(context).showSystemOutputSwitcher() }) {
    Icon(Icons.Outlined.SpeakerGroup, contentDescription = "Audio output")
  }
}

/** The episode's (or its chapter's) artwork, or the feed's. */
@Composable
private fun Artwork(image: String?) {
  Box(
      Modifier.widthIn(max = 280.dp)
          .fillMaxWidth()
          .aspectRatio(1f)
          .clip(RoundedCornerShape(16.dp))
          .background(MaterialTheme.colorScheme.surfaceContainerHighest),
      contentAlignment = Alignment.Center,
  ) {
    Icon(
        Icons.Filled.GraphicEq,
        contentDescription = null,
        tint = Theme.palette.mutedText,
        modifier = Modifier.size(64.dp),
    )
    AsyncImage(
        model = image,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize(),
    )
  }
}

/** The episode's video, drawn by Media3's player view, with its full-screen button. */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun VideoSurface(store: Store, modifier: Modifier = Modifier, controls: Boolean = true) {
  val playback = store.playback
  AndroidView(
      modifier = modifier.background(Color.Black),
      factory = { context ->
        PlayerView(context).apply {
          setFullscreenButtonClickListener { playback.fullScreen = !playback.fullScreen }
          setFullscreenButtonState(playback.fullScreen)
        }
      },
      update = { view ->
        view.player = playback.player
        view.useController = controls
      },
      onRelease = { view -> view.player = null },
  )
}
