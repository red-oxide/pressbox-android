// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

package org.red_oxide.pressbox

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DragHandle
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.launch

/** [list] with the item at [from] moved to [to]. */
fun <T> moved(list: List<T>, from: Int, to: Int): List<T> {
  if (from !in list.indices || to !in list.indices) return list
  return list.toMutableList().apply { add(to, removeAt(from)) }
}

/**
 * The episodes to play next, in order: tap one to play it, drag its handle to reorder, swipe to
 * remove. When an episode ends, the first one here starts.
 */
@Composable
fun UpNextSheet(store: Store, onDismiss: () -> Unit) {
  Sheet(onDismiss) {
    Column(Modifier.fillMaxWidth()) {
      Text(
          "Up Next",
          style = MaterialTheme.typography.titleMedium,
          modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
      )
      if (store.queue.isNullOrEmpty()) {
        Box(Modifier.fillMaxWidth().height(280.dp)) {
          EmptyState(
              Icons.AutoMirrored.Outlined.PlaylistPlay,
              "Up Next is empty",
              "Hold an episode in a list, or use Add to Up Next in its bottom bar, to queue it.",
          )
        }
      } else {
        UpNextList(store)
      }
    }
  }
}

@Composable
private fun UpNextList(store: Store) {
  // The order while dragging; the queue's own takes over when it changes.
  var order by remember { mutableStateOf(store.queue.orEmpty()) }
  var dragging by remember { mutableStateOf<Long?>(null) }
  var offset by remember { mutableFloatStateOf(0f) }
  val listState = rememberLazyListState()
  val scope = rememberCoroutineScope()
  LaunchedEffect(store.queue) { if (dragging == null) order = store.queue.orEmpty() }

  fun drag(id: Long, by: Float) {
    offset += by
    val rows = listState.layoutInfo.visibleItemsInfo
    val row = rows.firstOrNull { it.key == id } ?: return
    val center = row.offset + row.size / 2 + offset
    val over = rows.firstOrNull {
      it.key != id && center >= it.offset && center < it.offset + it.size
    }
    if (over != null) {
      // The row is laid out at its new place: keep it under the finger.
      offset += row.offset - over.offset
      order = moved(order, row.index, over.index)
    }
    val start = listState.layoutInfo.viewportStartOffset + row.size / 2
    val end = listState.layoutInfo.viewportEndOffset - row.size / 2
    if (center < start && by < 0 || center > end && by > 0) scope.launch { listState.scrollBy(by) }
  }

  LazyColumn(state = listState) {
    itemsIndexed(order, key = { _, item -> item.id }) { index, item ->
      val lifted = dragging == item.id
      val move = { by: Int ->
        val new = moved(order, index, index + by)
        if (new != order) store.updateQueue(new)
        new != order
      }
      UpNextRow(
          store,
          item,
          modifier =
              Modifier.zIndex(if (lifted) 1f else 0f)
                  .graphicsLayer {
                    translationY = if (lifted) offset else 0f
                    shadowElevation = if (lifted) 8f else 0f
                  }
                  .then(if (dragging == null) Modifier.animateItem() else Modifier)
                  .semantics {
                    customActions =
                        listOf(
                            CustomAccessibilityAction("Move up") { move(-1) },
                            CustomAccessibilityAction("Move down") { move(1) },
                            CustomAccessibilityAction("Remove from Up Next") {
                              store.dequeue(item)
                              true
                            },
                        )
                  },
          handle =
              Modifier.pointerInput(item.id) {
                detectVerticalDragGestures(
                    onDragStart = {
                      dragging = item.id
                      offset = 0f
                    },
                    onDragEnd = {
                      dragging = null
                      offset = 0f
                      if (order.map { it.id } != store.queue.orEmpty().map { it.id }) {
                        store.updateQueue(order)
                      }
                    },
                    onDragCancel = {
                      dragging = null
                      offset = 0f
                      order = store.queue.orEmpty()
                    },
                ) { change, by ->
                  change.consume()
                  drag(item.id, by)
                }
              },
      )
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UpNextRow(store: Store, item: Item, modifier: Modifier, handle: Modifier) {
  val current by rememberUpdatedState(item)
  val state =
      rememberSwipeToDismissBoxState(
          confirmValueChange = { value ->
            if (value != SwipeToDismissBoxValue.Settled) store.dequeue(current)
            value != SwipeToDismissBoxValue.Settled
          }
      )
  val surface = MaterialTheme.colorScheme.surfaceContainerLow
  SwipeToDismissBox(
      state = state,
      modifier = modifier,
      backgroundContent = {
        val toEnd = state.dismissDirection == SwipeToDismissBoxValue.StartToEnd
        Box(
            Modifier.fillMaxSize().background(Theme.palette.error).padding(horizontal = 24.dp),
            contentAlignment = if (toEnd) Alignment.CenterStart else Alignment.CenterEnd,
        ) {
          Icon(Icons.Outlined.Delete, contentDescription = "Remove", tint = Color.White)
        }
      },
  ) {
    Column(Modifier.background(surface)) {
      Row(
          Modifier.fillMaxWidth().padding(start = 20.dp),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(
            Modifier.weight(1f)
                .clickable(onClickLabel = "Play") { store.playback.play(item) }
                .padding(vertical = 10.dp)
        ) {
          Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                store.feedTitle(item.feedId),
                style = MaterialTheme.typography.labelMedium,
                color = Theme.palette.mutedText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(6.dp))
            EpisodeMark(store, item, Modifier.size(14.dp))
            Spacer(Modifier.width(6.dp))
            DownloadMark(store.downloads.state(item.id), Modifier.size(14.dp))
          }
          Text(
              item.title,
              style = MaterialTheme.typography.bodyLarge,
              fontWeight = FontWeight.Medium,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
          )
        }
        Box(handle.size(48.dp), contentAlignment = Alignment.Center) {
          Icon(
              Icons.Outlined.DragHandle,
              contentDescription = "Drag to reorder",
              tint = Theme.palette.mutedText,
          )
        }
      }
      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
  }
}
