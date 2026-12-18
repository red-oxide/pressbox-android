// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

package org.red_oxide.pressbox

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/**
 * What the widgets show, as the app last left it: kept on disk, so they can be drawn before the app
 * has loaded anything, or without it.
 */
@Serializable
data class WidgetSnapshot(
    /** Paired with a server; otherwise the widgets say to open the app. */
    val configured: Boolean = false,
    val unread: Int = 0,
    /** The newest unread items, newest first. */
    val latest: List<Entry> = emptyList(),
    /** The episode playing or paused, or the one last played. */
    val nowPlaying: Entry? = null,
    val isPlaying: Boolean = false,
    /** Seconds into [nowPlaying]. */
    val position: Int = 0,
    val duration: Int? = null,
    /** The server keeps an Up Next queue. */
    val hasQueue: Boolean = false,
    /** Up Next, without the episode playing. */
    val upNext: List<Entry> = emptyList(),
) {
  @Serializable data class Entry(val id: Long, val title: String, val feed: String)

  /** Whether the Unread widget shows anything different from [other]. */
  fun unreadDiffers(other: WidgetSnapshot): Boolean =
      configured != other.configured || unread != other.unread || latest != other.latest

  /** Whether the Up Next widget does. */
  fun playingDiffers(other: WidgetSnapshot): Boolean =
      copy(unread = 0, latest = emptyList()) != other.copy(unread = 0, latest = emptyList())
}

object WidgetStore {
  private val current = MutableStateFlow(WidgetSnapshot())
  private var loaded = false

  /** Widgets being drawn follow this; [load] fills it in a process that has just started. */
  val snapshot: StateFlow<WidgetSnapshot> = current

  private fun file(context: Context) = File(context.filesDir, "pressbox-widgets.json")

  @Synchronized
  fun load(context: Context) {
    if (loaded) return
    loaded = true
    try {
      current.value =
          ApiClient.json.decodeFromString(WidgetSnapshot.serializer(), file(context).readText())
    } catch (_: Exception) {
      // None yet.
    }
  }

  /** Keeps the snapshot and has the widgets that show something different redraw. */
  suspend fun save(context: Context, new: WidgetSnapshot) {
    withContext(Dispatchers.IO) { load(context) }
    val old = current.value
    if (new == old) return
    current.value = new
    withContext(Dispatchers.IO) {
      runCatching {
        file(context).writeText(ApiClient.json.encodeToString(WidgetSnapshot.serializer(), new))
      }
    }
    if (new.unreadDiffers(old)) UnreadWidget().updateAll(context)
    if (new.playingDiffers(old)) UpNextWidget().updateAll(context)
  }

  /** Opens an item in the app: `pressbox://item/123`. */
  fun link(id: Long): String = "pressbox://item/$id"

  /** The item id in a link from a widget. */
  fun itemId(link: String?): Long? =
      link?.takeIf { it.startsWith("pressbox://item/") }?.substringAfterLast('/')?.toLongOrNull()
}

private val text = ColorProvider(day = Light.text, night = Dark.text)
private val muted = ColorProvider(day = Light.mutedText, night = Dark.mutedText)
private val accent = ColorProvider(day = Light.accent, night = Dark.accent)
private val background = ColorProvider(day = Light.background, night = Dark.background)

private val Small = DpSize(110.dp, 100.dp)
private val Wide = DpSize(230.dp, 100.dp)
private val Large = DpSize(230.dp, 220.dp)

/** How many items are unread, and (with room for them) the newest. */
class UnreadWidget : GlanceAppWidget() {
  override val sizeMode = SizeMode.Responsive(setOf(Small, Wide, Large))

  override suspend fun provideGlance(context: Context, id: GlanceId) {
    withContext(Dispatchers.IO) { WidgetStore.load(context) }
    provideContent {
      val snapshot by WidgetStore.snapshot.collectAsState()
      UnreadContent(snapshot)
    }
  }
}

@Composable
fun UnreadContent(snapshot: WidgetSnapshot) {
  val size = LocalSize.current
  Frame(openApp(LocalContext.current)) {
    when {
      !snapshot.configured -> NotSetUp()
      size.width < Wide.width -> UnreadCount(snapshot.unread)
      else -> UnreadList(snapshot, rows = if (size.height < Large.height) 2 else 5)
    }
  }
}

/** The episode playing (or first in Up Next), with play and pause, and what plays after it. */
class UpNextWidget : GlanceAppWidget() {
  override val sizeMode = SizeMode.Responsive(setOf(Small, Wide))

  override suspend fun provideGlance(context: Context, id: GlanceId) {
    withContext(Dispatchers.IO) { WidgetStore.load(context) }
    provideContent {
      val snapshot by WidgetStore.snapshot.collectAsState()
      val current = snapshot.nowPlaying ?: snapshot.upNext.firstOrNull()
      Frame(openApp(LocalContext.current)) {
        when {
          !snapshot.configured -> NotSetUp()
          current == null ->
              Message(
                  if (snapshot.hasQueue) "Up Next is empty" else "Nothing playing",
                  if (snapshot.hasQueue) "Hold an episode in the app to add it." else null,
              )
          LocalSize.current.width < Wide.width -> NowPlaying(snapshot, current)
          else ->
              Row(GlanceModifier.fillMaxSize()) {
                NowPlaying(snapshot, current, GlanceModifier.defaultWeight())
                Spacer(GlanceModifier.width(12.dp))
                After(
                    snapshot.upNext.filter { it.id != current.id }.take(3),
                    GlanceModifier.defaultWeight(),
                )
              }
        }
      }
    }
  }
}

class UnreadWidgetReceiver : GlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = UnreadWidget()
}

class UpNextWidgetReceiver : GlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = UpNextWidget()
}

/** The widget's button: pauses or resumes the episode last played, or plays Up Next. */
class TogglePlayback : ActionCallback {
  override suspend fun onAction(
      context: Context,
      glanceId: GlanceId,
      parameters: ActionParameters,
  ) {
    withContext(Dispatchers.Main) { context.store.playback.toggle() }
  }
}

private fun openApp(context: Context): Action =
    actionStartActivity(
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )

private fun openItem(context: Context, id: Long): Action =
    actionStartActivity(
        Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .setData(Uri.parse(WidgetStore.link(id)))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )

private fun style(
    color: androidx.glance.unit.ColorProvider = text,
    size: Int = 12,
    bold: Boolean = false,
    align: TextAlign = TextAlign.Start,
) =
    TextStyle(
        color = color,
        fontSize = size.sp,
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
        textAlign = align,
    )

@Composable
private fun Frame(onClick: Action, content: @Composable () -> Unit) {
  Box(
      GlanceModifier.fillMaxSize()
          .appWidgetBackground()
          .background(background)
          .cornerRadius(android.R.dimen.system_app_widget_background_radius)
          .clickable(onClick)
          .padding(14.dp),
      contentAlignment = Alignment.TopStart,
  ) {
    content()
  }
}

@Composable private fun NotSetUp() = Message("Open pressbox to connect to your server.", null)

@Composable
private fun Message(title: String, detail: String?) {
  Column(
      GlanceModifier.fillMaxSize(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Text(title, style = style(size = 14, bold = true, align = TextAlign.Center))
    if (detail != null) Text(detail, style = style(muted, align = TextAlign.Center))
  }
}

@Composable
private fun UnreadCount(count: Int) {
  Column(GlanceModifier.fillMaxSize()) {
    Text("pressbox", style = style(accent, bold = true))
    Spacer(GlanceModifier.defaultWeight())
    Text(count.toString(), style = style(size = 36, bold = true), maxLines = 1)
    Text(if (count == 1) "unread item" else "unread items", style = style(muted))
  }
}

@Composable
private fun UnreadList(snapshot: WidgetSnapshot, rows: Int) {
  Column(GlanceModifier.fillMaxSize()) {
    Row(GlanceModifier.fillMaxWidth()) {
      Text("Unread", style = style(accent, bold = true), modifier = GlanceModifier.defaultWeight())
      Text(snapshot.unread.toString(), style = style(muted, bold = true))
    }
    if (snapshot.latest.isEmpty()) {
      Message("All caught up", null)
    } else {
      for (entry in snapshot.latest.take(rows)) EntryRow(entry)
    }
  }
}

@Composable
private fun EntryRow(entry: WidgetSnapshot.Entry) {
  Column(
      GlanceModifier.fillMaxWidth()
          .padding(top = 6.dp)
          .clickable(openItem(LocalContext.current, entry.id))
  ) {
    Text(entry.title, style = style(size = 13, bold = true), maxLines = 1)
    Text(entry.feed, style = style(muted, size = 11), maxLines = 1)
  }
}

@Composable
private fun NowPlaying(
    snapshot: WidgetSnapshot,
    entry: WidgetSnapshot.Entry,
    modifier: GlanceModifier = GlanceModifier.fillMaxSize(),
) {
  val mine = snapshot.nowPlaying?.id == entry.id
  val playing = mine && snapshot.isPlaying
  Column(modifier) {
    Column(GlanceModifier.fillMaxWidth().clickable(openItem(LocalContext.current, entry.id))) {
      Text(entry.feed, style = style(muted, size = 11), maxLines = 1)
      Text(entry.title, style = style(size = 13, bold = true), maxLines = 2)
    }
    Spacer(GlanceModifier.defaultWeight())
    val duration = snapshot.duration
    if (mine && duration != null && duration > 0) {
      LinearProgressIndicator(
          progress = (snapshot.position.toFloat() / duration).coerceIn(0f, 1f),
          modifier = GlanceModifier.fillMaxWidth().height(4.dp),
          color = accent,
          backgroundColor = ColorProvider(day = Light.mutedText, night = Dark.mutedText),
      )
      Spacer(GlanceModifier.height(6.dp))
    }
    Box(
        GlanceModifier.size(40.dp)
            .background(accent)
            .cornerRadius(20.dp)
            .clickable(actionRunCallback<TogglePlayback>()),
        contentAlignment = Alignment.Center,
    ) {
      Image(
          ImageProvider(if (playing) R.drawable.ic_pause else R.drawable.ic_play),
          contentDescription = if (playing) "Pause" else "Play",
          colorFilter = ColorFilter.tint(background),
          modifier = GlanceModifier.size(24.dp),
      )
    }
  }
}

@Composable
private fun After(entries: List<WidgetSnapshot.Entry>, modifier: GlanceModifier) {
  Column(modifier) {
    Text("Up Next", style = style(accent, bold = true))
    if (entries.isEmpty()) Text("Nothing after this", style = style(muted))
    for (entry in entries.take(2)) EntryRow(entry)
  }
}
