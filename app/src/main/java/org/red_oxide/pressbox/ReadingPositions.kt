// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

package org.red_oxide.pressbox

import android.content.Context
import androidx.core.content.edit
import kotlinx.serialization.Serializable

/**
 * How far down each item was scrolled, so it reopens there: the most recent [LIMIT], on this
 * device. In density-independent pixels.
 */
@Serializable
data class ReadingPositions(
    /** Oldest first. */
    val entries: List<Entry> = emptyList()
) {
  @Serializable data class Entry(val id: Long, val y: Int)

  fun offset(id: Long): Int? = entries.lastOrNull { it.id == id }?.y

  fun with(id: Long, y: Int): ReadingPositions {
    val others = entries.filter { it.id != id }
    // Near the top counts as not started.
    return ReadingPositions(if (y > TOP) (others + Entry(id, y)).takeLast(LIMIT) else others)
  }

  companion object {
    const val LIMIT = 200
    private const val TOP = 40
    private const val KEY = "readingPositions"

    private fun prefs(context: Context) =
        context.getSharedPreferences("reading", Context.MODE_PRIVATE)

    fun load(context: Context): ReadingPositions =
        try {
          val text = prefs(context).getString(KEY, null)
          if (text == null) ReadingPositions()
          else ApiClient.json.decodeFromString(serializer(), text)
        } catch (_: Exception) {
          ReadingPositions()
        }

    fun save(context: Context, id: Long, y: Int) {
      val text = ApiClient.json.encodeToString(serializer(), load(context).with(id, y))
      prefs(context).edit { putString(KEY, text) }
    }
  }
}
