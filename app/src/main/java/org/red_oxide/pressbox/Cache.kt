// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

package org.red_oxide.pressbox

import android.content.Context
import android.util.AtomicFile
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/**
 * What the app last saw, kept on disk so it opens instantly and can be read offline: the feed list,
 * the last item list, and full articles that were opened or prefetched.
 */
@Serializable
data class Snapshot(
    val feeds: List<Feed> = emptyList(),
    val items: List<Item> = emptyList(),
    val articles: Map<Long, Item> = emptyMap(),
    /** The Up Next queue; `null` if the server has none. */
    val queue: List<Item>? = null,
    /** Where to ask the server for changes since all this. */
    val since: String? = null,
)

object Cache {
  /** Most full articles kept; the oldest are dropped first. */
  const val MAX_ARTICLES = 300

  /** One write at a time, in order. */
  private val writer = Dispatchers.IO.limitedParallelism(1)

  private fun file(context: Context) = AtomicFile(File(context.filesDir, "pressbox-cache.json"))

  /**
   * Changes not sent to the server yet, kept apart from the snapshot so they survive it failing to
   * load.
   */
  private fun outboxFile(context: Context) =
      AtomicFile(File(context.filesDir, "pressbox-outbox.json"))

  /** Returns once everything saved so far is on disk. Reading a file being saved can undo that. */
  suspend fun settled() = withContext(writer) {}

  fun load(context: Context): Snapshot? =
      try {
        val text = file(context).readFully().toString(Charsets.UTF_8)
        ApiClient.json.decodeFromString(Snapshot.serializer(), text)
      } catch (_: Exception) {
        null
      }

  fun save(context: Context, scope: CoroutineScope, snapshot: Snapshot) {
    val trimmed =
        if (snapshot.articles.size > MAX_ARTICLES) {
          snapshot.copy(
              articles =
                  snapshot.articles.values
                      .sortedByDescending { it.published }
                      .take(MAX_ARTICLES)
                      .associateBy { it.id }
          )
        } else {
          snapshot
        }
    write(file(context), scope) {
      ApiClient.json.encodeToString(Snapshot.serializer(), trimmed)
    }
  }

  fun loadOutbox(context: Context): Outbox =
      try {
        val text = outboxFile(context).readFully().toString(Charsets.UTF_8)
        ApiClient.json.decodeFromString(Outbox.serializer(), text)
      } catch (_: Exception) {
        Outbox()
      }

  fun saveOutbox(context: Context, scope: CoroutineScope, outbox: Outbox) =
      write(outboxFile(context), scope) {
        ApiClient.json.encodeToString(Outbox.serializer(), outbox)
      }

  fun write(file: File, scope: CoroutineScope, text: () -> String) =
      write(AtomicFile(file), scope, text)

  private fun write(file: AtomicFile, scope: CoroutineScope, text: () -> String) {
    scope.launch(writer) {
      val out =
          try {
            file.startWrite()
          } catch (_: Exception) {
            return@launch
          }
      try {
        out.write(text().toByteArray(Charsets.UTF_8))
        file.finishWrite(out)
      } catch (_: Exception) {
        // A cache that fails to save is not worth bothering the user about.
        file.failWrite(out)
      }
    }
  }

  /** Forgets everything, including unsent changes (signing out), after any write under way. */
  fun clear(context: Context, scope: CoroutineScope) {
    scope.launch(writer) {
      file(context).delete()
      outboxFile(context).delete()
    }
  }
}
