// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

package org.red_oxide.pressbox

import android.text.format.DateUtils
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.filled.Circle
import androidx.compose.material.icons.filled.Contrast
import androidx.compose.material.icons.filled.DownloadForOffline
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Downloading
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Newspaper
import androidx.compose.material.icons.outlined.PlaylistRemove
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ItemListScreen(store: Store) {
  val palette = Theme.palette
  val scope = rememberCoroutineScope()
  val gridState = rememberLazyGridState()
  var searching by rememberSaveable(store.source) { mutableStateOf(store.search != null) }
  var query by rememberSaveable(store.source) { mutableStateOf(store.search ?: "") }
  var showMenu by remember { mutableStateOf(false) }
  var confirmMarkAll by rememberSaveable { mutableStateOf(false) }
  val focus = remember { FocusRequester() }
  val unread = store.source?.let(store::unread) ?: 0

  // Page in more as the end of the list comes into view.
  LaunchedEffect(gridState, store.items.size) {
    snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
        .collect { store.loadMoreIfNeeded(it) }
  }

  // Mark items read as they scroll off the top while the user scrolls (not
  // in search results). Tiles leaving because the list itself changes happen
  // while not scrolling.
  LaunchedEffect(gridState) {
    var previous = gridState.firstVisibleItemIndex
    snapshotFlow { gridState.firstVisibleItemIndex }
        .collect { first ->
          if (
              first > previous &&
                  gridState.isScrollInProgress &&
                  store.markReadOnScroll &&
                  store.search == null
          ) {
            val size = store.items.size
            store.markReadScrolledPast(
                store.items.subList(previous.coerceAtMost(size), first.coerceAtMost(size))
            )
          }
          previous = first
        }
  }

  Scaffold(
      topBar = {
        TopAppBar(
            title = {
              if (searching) {
                TextField(
                    value = query,
                    onValueChange = {
                      query = it
                      if (it.isEmpty() && store.search != null) store.updateSearch(null)
                    },
                    placeholder = { Text("Search titles and text") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { store.updateSearch(query) }),
                    colors =
                        TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                        ),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
                LaunchedEffect(Unit) { if (query.isEmpty()) focus.requestFocus() }
              } else {
                Text(
                    store.source?.let(store::title) ?: "",
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
              }
            },
            // Mark all as read is up here, away from the thumb, and asks first. Undo is only there
            // for a few seconds after.
            actions = {
              if (searching) {
                IconButton(
                    onClick = {
                      searching = false
                      query = ""
                      if (store.search != null) store.updateSearch(null)
                    }
                ) {
                  Icon(Icons.Outlined.Close, contentDescription = "Close search")
                }
              } else {
                Box {
                  IconButton(onClick = { showMenu = true }) {
                    Icon(Icons.Outlined.MoreVert, contentDescription = "More")
                  }
                  DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                    DropdownMenuItem(
                        text = { Text("Mark all as read") },
                        enabled = unread > 0,
                        onClick = {
                          showMenu = false
                          confirmMarkAll = true
                        },
                    )
                  }
                }
              }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = palette.background),
        )
      },
      bottomBar = {
        BottomControls {
          // Starred shows every starred item either way, so it has none.
          if (store.source != Source.Starred) {
            ToggleAction("Unread only", Icons.Outlined.FilterList, store.unreadOnly) {
              store.haptic(Feedback.Kind.Toggle)
              store.updateUnreadOnly(it)
            }
          }
          // Where a list spans every feed. A feed's or a tag's list follows the choice made on the
          // feed list.
          if (
              store.canFilterKinds && (store.source == Source.All || store.source == Source.Starred)
          ) {
            KindToggles(store)
          }
          Action("Search", Icons.Outlined.Search) { searching = true }
        }
      },
      containerColor = palette.background,
  ) { padding ->
    PullToRefreshBox(
        isRefreshing = store.isLoading,
        onRefresh = { store.reloadAsync() },
        modifier = Modifier.padding(padding).fillMaxSize(),
    ) {
      LazyVerticalGrid(
          columns = Tiles.columns,
          state = gridState,
          modifier =
              Modifier.fillMaxSize()
                  .onPreviewKeyEvent { event ->
                    if (
                        event.type != KeyEventType.KeyDown ||
                            event.isCtrlPressed ||
                            event.isAltPressed ||
                            event.isMetaPressed
                    ) {
                      return@onPreviewKeyEvent false
                    }
                    shortcut(store, event.key) {
                      scope.launch { gridState.animateScrollToItem(it) }
                    }
                  }
                  .focusable(),
          contentPadding = PaddingValues(Tiles.margin),
          horizontalArrangement = Arrangement.spacedBy(Tiles.spacing),
          verticalArrangement = Arrangement.spacedBy(Tiles.spacing),
      ) {
        itemsIndexed(store.items, key = { _, item -> item.id }) { _, item -> ItemTile(store, item) }
      }
      if (store.items.isEmpty() && !store.isLoading) EmptyList(store)
      Column(
          Modifier.align(Alignment.BottomCenter),
          horizontalAlignment = Alignment.CenterHorizontally,
      ) {
        store.undoable?.let { UndoToast(it, store::undo) }
        ConnectionBanner(store)
      }
    }
  }

  if (confirmMarkAll) {
    val list = store.source?.let(store::title) ?: ""
    AlertDialog(
        onDismissRequest = { confirmMarkAll = false },
        title = {
          Text(
              if (unread == 1) "Mark the unread item in $list as read?"
              else "Mark all $unread unread items in $list as read?"
          )
        },
        text = { Text("You can undo it for a few seconds after.") },
        confirmButton = {
          TextButton(
              onClick = {
                confirmMarkAll = false
                store.haptic(Feedback.Kind.Done)
                store.scope.launch { store.markAllRead() }
              }
          ) {
            Text("Mark $unread as read")
          }
        },
        dismissButton = { TextButton(onClick = { confirmMarkAll = false }) { Text("Cancel") } },
    )
  }
}

/**
 * With a keyboard, j and k: the next and previous item; m: read or unread; s: star or unstar;
 * space: play or pause, or play the selected episode.
 */
private fun shortcut(store: Store, key: Key, scrollTo: (Int) -> Unit): Boolean {
  val index = store.items.indexOfFirst { it.id == store.selectedItem }
  val current = store.items.getOrNull(index)
  when (key) {
    Key.J,
    Key.K -> {
      val next = if (key == Key.J) index + 1 else index - 1
      store.items.getOrNull(next)?.let {
        store.selectedItem = it.id
        scrollTo(next)
      }
    }
    Key.M -> store.setReadAsync(current ?: return false, !current.read)
    Key.S -> store.setStarred(current ?: return false, !current.starred)
    Key.Spacebar ->
        if (store.playback.item != null) store.playback.togglePause()
        else if (current?.isEpisode == true) store.playback.play(current) else return false
    else -> return false
  }
  return true
}

/**
 * Undo for marking items read in bulk: Mark all as read, or scrolling. It goes by itself after a
 * few seconds ([Store.UNDO_MS]).
 */
@Composable
private fun UndoToast(undoable: Undoable, onUndo: () -> Unit) {
  Surface(
      modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
      shape = CircleShape,
      color = MaterialTheme.colorScheme.inverseSurface,
      contentColor = MaterialTheme.colorScheme.inverseOnSurface,
      shadowElevation = 3.dp,
  ) {
    Row(Modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
      Text(undoable.message, style = MaterialTheme.typography.bodyMedium)
      TextButton(onClick = onUndo) {
        Text("Undo", color = MaterialTheme.colorScheme.inversePrimary)
      }
    }
  }
}

/** What an empty list says, and what to do about it. */
@Composable
private fun EmptyList(store: Store) {
  val list = store.source?.let(store::title) ?: ""
  val search = store.search
  val error = store.errorMessage
  when {
    search != null -> EmptyState(Icons.Outlined.SearchOff, "No results for “$search”")
    store.isOffline ->
        EmptyState(
            Icons.Outlined.CloudOff,
            "Offline",
            "Nothing in $list was saved to read offline.",
        )
    error != null ->
        EmptyState(Icons.Outlined.ErrorOutline, "Couldn't load $list", error, "Try again") {
          store.reloadAsync()
        }
    store.source == Source.Starred ->
        EmptyState(
            Icons.Outlined.StarOutline,
            "No starred items",
            "Hold an item and choose Star, or use Star on its page, to keep it here.",
        )
    store.unreadOnly ->
        EmptyState(
            Icons.Outlined.CheckCircle,
            "All caught up",
            "No unread items in $list.",
            "Show all items",
        ) {
          store.updateUnreadOnly(false)
        }
    else ->
        EmptyState(
            Icons.Outlined.Inbox,
            "No items",
            "Nothing in $list yet. New items show up as the server fetches its feeds.",
        )
  }
}

@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    text: String? = null,
    button: String? = null,
    onClick: () -> Unit = {},
) {
  Column(
      modifier = Modifier.fillMaxSize().padding(32.dp),
      verticalArrangement = Arrangement.Center,
      horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Icon(
        icon,
        contentDescription = null,
        tint = Theme.palette.mutedText,
        modifier = Modifier.size(48.dp),
    )
    Spacer(Modifier.size(12.dp))
    Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
    if (text != null) {
      Spacer(Modifier.size(4.dp))
      Text(
          text,
          style = MaterialTheme.typography.bodyMedium,
          color = Theme.palette.mutedText,
          textAlign = TextAlign.Center,
      )
    }
    if (button != null) {
      Spacer(Modifier.size(16.dp))
      FilledTonalButton(onClick = onClick) { Text(button) }
    }
  }
}

/** Playing, started, or an episode not started yet. */
@Composable
fun EpisodeMark(store: Store, item: Item, modifier: Modifier = Modifier) {
  if (!item.isEpisode) return
  val (icon, label) =
      when {
        store.playback.isCurrent(item) -> Icons.AutoMirrored.Filled.VolumeUp to "Playing"
        item.position > 0 -> Icons.Filled.Contrast to "Started"
        else -> Icons.Filled.GraphicEq to "Episode"
      }
  Icon(icon, contentDescription = label, tint = Theme.palette.accent, modifier = modifier)
}

/**
 * An item in the grid: its artwork (the episode's, else the feed's), with the feed, how long ago
 * and the title on it. Unread items have the dot and a bolder title; read ones are dimmed. Holding
 * it opens its menu.
 */
@Composable
private fun ItemTile(store: Store, item: Item) {
  var showMenu by remember { mutableStateOf(false) }
  Box {
    Tile(
        store = store,
        title = item.title,
        icon = if (item.isEpisode) Icons.Outlined.Headphones else Icons.Outlined.Newspaper,
        picture = store.artwork(item),
        detail = "${store.feedTitle(item.feedId)} · ${relative(item.published)}",
        unread = !item.read,
        emphasized = !item.read,
        selected = store.selectedItem == item.id,
        modifier =
            Modifier.alpha(if (item.read) 0.6f else 1f)
                .combinedClickable(
                    onClick = { store.selectedItem = item.id },
                    onLongClickLabel = "Actions",
                    onLongClick = { showMenu = true },
                ),
    ) {
      val download = store.downloads.state(item.id)
      val downloaded = download is DownloadState.Saved || download is DownloadState.Downloading
      if (item.isEpisode || downloaded || item.starred) {
        Surface(
            shape = CircleShape,
            color = Theme.palette.background.copy(alpha = 0.9f),
            modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
        ) {
          Row(
              Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
              horizontalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            val small = Modifier.size(14.dp)
            EpisodeMark(store, item, small)
            DownloadMark(download, small)
            if (item.starred) {
              Icon(
                  Icons.Filled.Star,
                  contentDescription = "Starred",
                  tint = Theme.palette.star,
                  modifier = small,
              )
            }
          }
        }
      }
    }
    ItemMenu(store, item, expanded = showMenu, onDismiss = { showMenu = false })
  }
}

@Composable
fun DownloadMark(state: DownloadState, modifier: Modifier = Modifier) {
  when (state) {
    is DownloadState.Saved ->
        Icon(
            Icons.Filled.DownloadForOffline,
            contentDescription = "Downloaded",
            tint = Theme.palette.text,
            modifier = modifier,
        )
    is DownloadState.Downloading ->
        Icon(
            Icons.Outlined.Downloading,
            contentDescription = "Downloading",
            tint = Theme.palette.mutedText,
            modifier = modifier,
        )
    else -> {}
  }
}

/** Read, star and, for an episode, Up Next. */
@Composable
private fun ItemMenu(store: Store, item: Item, expanded: Boolean, onDismiss: () -> Unit) {
  DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
    MenuChoice(
        if (item.read) "Mark as unread" else "Mark as read",
        if (item.read) Icons.Filled.Circle else Icons.Outlined.RadioButtonUnchecked,
        onDismiss,
    ) {
      store.haptic(Feedback.Kind.Toggle)
      store.setReadAsync(item, !item.read)
    }
    MenuChoice(
        if (item.starred) "Unstar" else "Star",
        if (item.starred) Icons.Filled.Star else Icons.Outlined.StarOutline,
        onDismiss,
    ) {
      store.haptic(Feedback.Kind.Toggle)
      store.setStarred(item, !item.starred)
    }
    if (item.isEpisode && store.queue != null) {
      HorizontalDivider()
      MenuChoice("Play next", Icons.AutoMirrored.Outlined.PlaylistPlay, onDismiss) {
        store.haptic(Feedback.Kind.Added)
        store.enqueue(item, next = true)
      }
      MenuChoice("Play last", Icons.AutoMirrored.Outlined.PlaylistAdd, onDismiss) {
        store.haptic(Feedback.Kind.Added)
        store.enqueue(item)
      }
      if (store.isQueued(item)) {
        MenuChoice("Remove from Up Next", Icons.Outlined.PlaylistRemove, onDismiss) {
          store.dequeue(item)
        }
      }
    }
  }
}

/** A line of a menu, which closes it. */
@Composable
fun MenuChoice(label: String, icon: ImageVector?, onDismiss: () -> Unit, action: () -> Unit) {
  DropdownMenuItem(
      text = { Text(label) },
      leadingIcon = icon?.let { { Icon(it, contentDescription = null) } },
      onClick = {
        onDismiss()
        action()
      },
  )
}

fun relative(published: Long): String =
    DateUtils.getRelativeTimeSpanString(
            published * 1000,
            System.currentTimeMillis(),
            DateUtils.MINUTE_IN_MILLIS,
            DateUtils.FORMAT_ABBREV_RELATIVE,
        )
        .toString()
