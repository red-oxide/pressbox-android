// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

package org.red_oxide.pressbox

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.AllInbox
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Newspaper
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedListScreen(store: Store) {
  var showUpNext by rememberSaveable { mutableStateOf(false) }
  Scaffold(
      topBar = {
        TopAppBar(
            title = { Text("pressbox") },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = Theme.palette.background),
        )
      },
      bottomBar = {
        BottomControls {
          Action("Settings", Icons.Outlined.Settings) { store.showSettings = true }
          // Servers before 26.0 don't say which feeds are podcasts.
          if (store.canFilterKinds) KindToggles(store)
          Action("Refresh feeds", Icons.Outlined.Refresh, enabled = !store.isLoading) {
            store.refreshServer()
          }
        }
      },
      containerColor = Theme.palette.background,
  ) { padding ->
    PullToRefreshBox(
        isRefreshing = store.isLoading,
        onRefresh = { store.reloadAsync() },
        modifier = Modifier.padding(padding).fillMaxSize(),
    ) {
      LazyVerticalGrid(
          columns = Tiles.columns,
          modifier = Modifier.fillMaxSize(),
          contentPadding = PaddingValues(Tiles.margin),
          horizontalArrangement = Arrangement.spacedBy(Tiles.spacing),
          verticalArrangement = Arrangement.spacedBy(Tiles.spacing),
      ) {
        item(key = "all") {
          SourceTile(
              store,
              Source.All,
              store.title(Source.All),
              Icons.Outlined.AllInbox,
              store.unread(Source.All),
          )
        }
        item(key = "starred") { SourceTile(store, Source.Starred, "Starred", Icons.Filled.Star) }
        // Servers without a queue: no Up Next.
        store.queue?.let { queue ->
          item(key = "upnext") {
            Tile(
                store,
                "Up Next",
                Icons.AutoMirrored.Outlined.PlaylistPlay,
                picture = null,
                modifier = Modifier.clickable(role = Role.Button) { showUpNext = true },
            ) {
              TileBadge(queue.size, "queued")
            }
          }
        }
        // A section per tag, with every feed that has it (so a feed with two tags is in both),
        // then the feeds with none.
        val tags = store.tags
        if (tags.isEmpty()) {
          if (store.shownFeeds.isNotEmpty()) wide("feeds") { Heading("Feeds") }
          feeds(store, store.shownFeeds, section = "")
        } else {
          for (tag in tags) {
            wide("tag:$tag") { TagHeading(store, tag) }
            feeds(store, store.feedsTagged(tag), section = tag)
          }
          val untagged = store.shownFeeds.filter { it.tags.isEmpty() }
          if (untagged.isNotEmpty()) {
            wide("other") { Heading("Other feeds") }
            feeds(store, untagged, section = "")
          }
        }
        val note =
            when {
              store.feeds.isNotEmpty() && store.shownFeeds.isEmpty() ->
                  if (store.shows.podcasts) "No podcasts yet." else "No news feeds yet."
              store.feeds.isNotEmpty() || store.isLoading -> null
              store.isOffline -> "Feeds show up once the server can be reached."
              else ->
                  "No feeds yet. Add some to your pressbox server's config, or import an OPML " +
                      "file there, then refresh."
            }
        if (note != null) wide("note") { Note(note) }
        val archived = store.feeds.filter { it.isArchived }
        if (archived.isNotEmpty()) {
          wide("removed") { Heading("Removed feeds") }
          items(archived, key = { "removed:${it.id}" }) { feed ->
            FeedTile(store, feed, unread = 0, modifier = Modifier.alpha(0.6f))
          }
          wide("removed-note") {
            Note("No longer in the server's config. Kept until you unstar their items.")
          }
        }
      }
      Box(Modifier.align(Alignment.BottomCenter)) { ConnectionBanner(store) }
    }
  }
  if (showUpNext) UpNextSheet(store, onDismiss = { showUpNext = false })
}

/** Offline, or what went wrong. */
@Composable
fun ConnectionBanner(store: Store) {
  if (store.isOffline) {
    StatusBanner(
        if (store.outbox.isEmpty) "Offline: showing saved items"
        else "Offline: changes will sync when you're back",
        error = false,
    )
  } else {
    store.errorMessage?.let { StatusBanner(it, error = true) }
  }
}

/** Something as wide as the grid. */
private fun LazyGridScope.wide(key: String, content: @Composable () -> Unit) {
  item(key = "wide:$key", span = { GridItemSpan(maxLineSpan) }) { content() }
}

private fun LazyGridScope.feeds(store: Store, feeds: List<Feed>, section: String) {
  // A feed is in the section of each of its tags.
  items(feeds, key = { "feed:$section:${it.id}" }) { feed ->
    FeedTile(store, feed, unread = feed.unread(store.shows))
  }
}

@Composable
private fun Heading(title: String) {
  Text(
      title,
      style = MaterialTheme.typography.titleMedium,
      color = Theme.palette.mutedText,
      modifier = Modifier.padding(top = 12.dp).semantics { heading() },
  )
}

@Composable
private fun Note(text: String) {
  Text(text, style = MaterialTheme.typography.bodyMedium, color = Theme.palette.mutedText)
}

/** A tag's name and unread count; opens the items of every feed with the tag. */
@Composable
private fun TagHeading(store: Store, tag: String) {
  val palette = Theme.palette
  val source = Source.Tagged(tag)
  val unread = store.unread(source)
  Row(
      Modifier.fillMaxWidth()
          .clip(MaterialTheme.shapes.small)
          .clickable(onClickLabel = "Show the items of every feed tagged $tag") {
            store.select(source)
          }
          .heightIn(min = 48.dp)
          .semantics { heading() },
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(tag, style = MaterialTheme.typography.titleMedium, color = palette.text)
    Spacer(Modifier.width(8.dp))
    if (unread > 0) {
      Text(
          "$unread unread",
          style = MaterialTheme.typography.bodyMedium,
          color = palette.mutedText,
      )
    }
    Spacer(Modifier.weight(1f))
    Icon(
        Icons.AutoMirrored.Outlined.KeyboardArrowRight,
        contentDescription = null,
        tint = palette.mutedText,
    )
  }
}

@Composable
private fun FeedTile(store: Store, feed: Feed, unread: Int, modifier: Modifier = Modifier) {
  SourceTile(
      store = store,
      source = Source.OfFeed(feed.id),
      title = feed.title,
      icon =
          if (feed.hasEpisodes && !feed.hasNews) Icons.Outlined.Headphones
          else Icons.Outlined.Newspaper,
      unread = unread,
      picture = store.artwork(feed),
      error = feed.lastError,
      modifier = modifier,
  )
}

/** A tile that opens a list. */
@Composable
private fun SourceTile(
    store: Store,
    source: Source,
    title: String,
    icon: ImageVector,
    unread: Int = 0,
    picture: Picture? = null,
    error: String? = null,
    modifier: Modifier = Modifier,
) {
  Tile(
      store,
      title,
      icon,
      picture,
      modifier = modifier.clickable(role = Role.Button) { store.select(source) },
      selected = store.source == source,
  ) {
    TileBadge(unread, "unread")
    if (error != null) {
      Surface(
          shape = CircleShape,
          color = Theme.palette.background,
          modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
      ) {
        Icon(
            Icons.Filled.Warning,
            contentDescription = "Last fetch failed: $error",
            tint = Theme.palette.error,
            modifier = Modifier.padding(4.dp).size(16.dp),
        )
      }
    }
  }
}
