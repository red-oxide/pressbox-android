// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

package org.red_oxide.pressbox

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.text.format.DateUtils
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.Circle
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.OndemandVideo
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun ArticleScreen(store: Store, itemId: Long) {
  val context = LocalContext.current
  val palette = Theme.palette
  var full by remember(itemId) { mutableStateOf<Item?>(null) }
  var showChapters by remember(itemId) { mutableStateOf(false) }
  var showTranscript by remember(itemId) { mutableStateOf(false) }
  // The list's copy, so read/starred changes show immediately.
  val current = store.item(itemId) ?: full

  LaunchedEffect(itemId) {
    val item = store.item(itemId) ?: return@LaunchedEffect
    full = store.open(item)
  }

  Scaffold(
      bottomBar = {
        BottomControls {
          val item = current ?: return@BottomControls
          if (item.isEpisode) {
            // An episode's bar is for listening; the rest goes in More.
            PlayAction(store, item)
            // Servers without a queue: no Up Next.
            if (store.queue != null) UpNextAction(store, item)
            DownloadAction(store, item)
            EpisodeMenu(
                store,
                item,
                onChapters = { showChapters = true },
                onTranscript = { showTranscript = true },
            )
          } else {
            for (action in itemActions(store, item, context)) {
              Action(action.label, action.icon, tint = action.tint, onClick = action.run)
            }
          }
        }
      },
      containerColor = palette.background,
  ) { padding ->
    Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
      val article = full
      if (article == null) {
        CircularProgressIndicator()
      } else {
        // As of opening it: the page isn't redrawn while an episode plays.
        val html =
            remember(article, palette) {
              val date =
                  DateUtils.formatDateTime(
                      context,
                      article.published * 1000,
                      DateUtils.FORMAT_SHOW_DATE or
                          DateUtils.FORMAT_SHOW_TIME or
                          DateUtils.FORMAT_ABBREV_MONTH,
                  )
              page(article, store.feedTitle(article.feedId), date, palette)
            }
        ArticleWebView(html, baseUrl = article.url, itemId = article.id)
      }
    }
  }
  if (current != null) {
    if (showChapters) ChapterSheet(store, current, onDismiss = { showChapters = false })
    if (showTranscript) TranscriptSheet(store, current, onDismiss = { showTranscript = false })
  }
}

private class ItemAction(
    val label: String,
    val icon: ImageVector,
    val tint: Color? = null,
    val run: () -> Unit,
)

/** Star, read, share and open: the bar for an article, More for an episode. */
@Composable
private fun itemActions(store: Store, item: Item, context: Context): List<ItemAction> {
  val star = Theme.palette.star
  return buildList {
    add(
        ItemAction(
            if (item.starred) "Unstar" else "Star",
            if (item.starred) Icons.Filled.Star else Icons.Outlined.StarOutline,
            tint = if (item.starred) star else null,
        ) {
          store.haptic(Feedback.Kind.Toggle)
          store.setStarred(item, !item.starred)
        }
    )
    add(
        ItemAction(
            if (item.read) "Mark unread" else "Mark read",
            if (item.read) Icons.Outlined.RadioButtonUnchecked else Icons.Filled.Circle,
        ) {
          store.haptic(Feedback.Kind.Toggle)
          store.setReadAsync(item, !item.read)
        }
    )
    item.url?.let { link ->
      add(ItemAction("Share", Icons.Outlined.Share) { share(context, item.title, link) })
      add(ItemAction("Open in browser", Icons.Outlined.OpenInBrowser) { openLink(context, link) })
    }
  }
}

/** The rest of an episode's controls: the player, its extras when it has them, and the item's. */
@Composable
private fun EpisodeMenu(
    store: Store,
    item: Item,
    onChapters: () -> Unit,
    onTranscript: () -> Unit,
) {
  val playback = store.playback
  val media = item.media ?: return
  var expanded by remember { mutableStateOf(false) }
  val close = { expanded = false }
  Box {
    Action("More", Icons.Outlined.MoreVert) { expanded = true }
    DropdownMenu(expanded = expanded, onDismissRequest = close) {
      // The mini player is off an episode's page; this opens the full one.
      if (playback.item != null) {
        MenuChoice("Now playing", Icons.Filled.GraphicEq, close) { playback.showPlayer = true }
        HorizontalDivider()
      }
      // With the video downloaded, Play already plays it.
      val hasVideo = media.video != null && !playback.downloadedVideo(item)
      if (hasVideo) {
        val playing = playback.isCurrent(item) && playback.isVideo && playback.isPlaying
        MenuChoice(
            if (playing) "Pause video" else "Watch video",
            if (playing) Icons.Filled.Pause else Icons.Outlined.OndemandVideo,
            close,
        ) {
          playback.play(item, video = true)
          if (!playing) playback.showPlayer = true
        }
      }
      if (media.chapters != null) {
        MenuChoice("Chapters", Icons.AutoMirrored.Filled.FormatListBulleted, close, onChapters)
      }
      if (media.transcripts.isNotEmpty()) {
        MenuChoice("Transcript", Icons.Outlined.ClosedCaption, close, onTranscript)
      }
      if (hasVideo || media.chapters != null || media.transcripts.isNotEmpty()) {
        HorizontalDivider()
      }
      for (action in itemActions(store, item, LocalContext.current)) {
        MenuChoice(action.label, action.icon, close, action.run)
      }
    }
  }
}

/** Shown beside the lists when no article is open. */
@Composable
fun NoArticle() {
  Column(
      Modifier.fillMaxSize(),
      verticalArrangement = Arrangement.Center,
      horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Icon(
        Icons.Outlined.Description,
        contentDescription = null,
        tint = Theme.palette.mutedText,
        modifier = Modifier.size(48.dp),
    )
    Spacer(Modifier.size(12.dp))
    Text(
        "No item selected",
        style = MaterialTheme.typography.titleMedium,
        color = Theme.palette.mutedText,
    )
  }
}

/**
 * Renders article HTML with JavaScript off; links open in the browser. An item reopens where it was
 * scrolled to (see [ReadingPositions]).
 */
@Composable
private fun ArticleWebView(html: String, baseUrl: String?, itemId: Long) {
  val scope = rememberCoroutineScope()
  AndroidView(
      modifier = Modifier.fillMaxSize(),
      factory = { context ->
        WebView(context).apply {
          settings.javaScriptEnabled = false
          settings.allowFileAccess = false
          settings.allowContentAccess = false
          settings.domStorageEnabled = false
          setBackgroundColor(AndroidColor.TRANSPARENT)
          val page = LoadedPage()
          tag = page
          var saving: Job? = null
          setOnScrollChangeListener { view, _, y, _, _ ->
            val id = page.itemId
            // Loading moves the page to the top: that isn't the reader scrolling.
            if (!page.restoring && id != null) {
              saving?.cancel()
              saving = scope.launch {
                delay(500)
                ReadingPositions.save(
                    context,
                    id,
                    (y / view.resources.displayMetrics.density).toInt(),
                )
              }
            }
          }
          webViewClient =
              object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest,
                ): Boolean {
                  openLink(view.context, request.url.toString())
                  return true
                }

                override fun onPageFinished(view: WebView, url: String?) {
                  // Laid out, so it can scroll: back to where the item was read to, if it was.
                  view.postVisualStateCallback(
                      0,
                      object : WebView.VisualStateCallback() {
                        override fun onComplete(requestId: Long) {
                          val y = page.itemId?.let { ReadingPositions.load(context).offset(it) }
                          if (y != null && page.restoring) {
                            view.scrollTo(0, (y * view.resources.displayMetrics.density).toInt())
                          }
                          page.restoring = false
                        }
                      },
                  )
                }
              }
        }
      },
      update = { view ->
        val page = view.tag as LoadedPage
        // The page last loaded, so recomposing doesn't reload it.
        if (page.html != html) {
          page.html = html
          page.itemId = itemId
          page.restoring = true
          view.loadDataWithBaseURL(baseUrl, html, "text/html", "utf-8", null)
        }
      },
      onRelease = { it.destroy() },
  )
}

/** What an [ArticleWebView] shows. */
private class LoadedPage {
  var html: String? = null
  var itemId: Long? = null

  /** Between loading a page and scrolling it to where it was read to. */
  var restoring = false
}

private fun escape(s: String): String =
    s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

private fun page(item: Item, feedTitle: String, date: String, palette: Palette): String {
  val meta =
      (listOfNotNull(feedTitle, item.author, date) + episodeFacts(item)).joinToString(" · ") {
        escape(it)
      }
  val title =
      item.url?.let { "<a href=\"${escape(it)}\">${escape(item.title)}</a>" } ?: escape(item.title)
  val body = item.content ?: item.summary ?: ""
  return """
    <!DOCTYPE html>
    <html><head>
    <meta name="viewport" content="width=device-width, initial-scale=1">
    <meta http-equiv="Content-Security-Policy" content="script-src 'none'">
    <style>
      ${Theme.articleCSS(palette)}
      body { font-family: sans-serif; font-size: 17px; line-height: 1.5; margin: 20px;
             max-width: 42em; overflow-wrap: break-word; color: var(--text);
             background: transparent; }
      h1 { font-size: 1.6em; font-weight: 700; line-height: 1.2; margin: 0 0 6px; }
      h1 a { color: inherit; text-decoration: none; }
      .meta { color: var(--muted); font-size: 0.8em; margin-bottom: 20px; }
      img, video, iframe { max-width: 100%; height: auto; }
      pre { overflow-x: auto; }
      a { color: var(--link); }
    </style></head>
    <body><h1>$title</h1><div class="meta">$meta</div>$body</body></html>
  """
      .trimIndent()
}

private fun openLink(context: Context, url: String) {
  try {
    context.startActivity(
        Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )
  } catch (_: ActivityNotFoundException) {}
}

private fun share(context: Context, title: String, url: String) {
  val send =
      Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, title)
        putExtra(Intent.EXTRA_TEXT, url)
      }
  context.startActivity(Intent.createChooser(send, null))
}
