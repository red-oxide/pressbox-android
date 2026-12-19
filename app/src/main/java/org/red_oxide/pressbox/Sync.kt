// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

package org.red_oxide.pressbox

import kotlinx.serialization.Serializable

/** `GET /api/v1/changes`: what is different for this user since an earlier answer, as it is now. */
@Serializable
data class Changes(
    /** New, updated by their feed, or with another read, starred or position; without `content`. */
    val items: List<Item> = emptyList(),
    /** The ids of items that are gone. */
    val removed: List<Long> = emptyList(),
    /** Up Next, as item ids in order, if it changed. */
    val queue: List<Long>? = null,
    /** Pass as `since` next time. */
    val next: String,
    /** Ask again with [next] right away. */
    val more: Boolean = false,
    /** The server can't tell what changed: load the lists again, then go on from [next]. */
    val reset: Boolean = false,
) {
  /**
   * Whether feeds' unread counts may differ from before: an item is new, gone, or was read or
   * unread. [known] finds the items the app has, as they were. (The app's own changes come back to
   * it too, and then nothing differs.)
   */
  fun changeCounts(known: (Long) -> Item?): Boolean =
      removed.isNotEmpty() || items.any { known(it.id)?.read != it.read }

  /**
   * A list, which is newest first, after these changes. Items it has stay where they are, even when
   * they no longer belong (one read elsewhere, in a list of unread items), so nothing moves under
   * the user until they reload. New ones that [belongs] says are put in their place, unless that is
   * on a page that isn't loaded yet (not [whole]).
   */
  fun applyTo(
      list: List<Item>,
      whole: Boolean = false,
      belongs: (Item) -> Boolean = { false },
  ): List<Item> {
    val gone = removed.toSet()
    val result = list.filterTo(mutableListOf()) { it.id !in gone }
    for (new in items) {
      if (new.id in gone) continue
      val at = result.indexOfFirst { it.id == new.id }
      if (at >= 0) {
        result[at] = result[at].updated(new)
      } else if (belongs(new)) {
        val before = result.indexOfFirst {
          it.published < new.published || (it.published == new.published && it.id < new.id)
        }
        if (before >= 0) result.add(before, new) else if (whole) result.add(new)
      }
    }
    return result
  }

  /**
   * Up Next after these changes; `null` if it has an episode that is neither in them nor [known],
   * so it has to be loaded.
   */
  fun queueAfter(old: List<Item>, known: (Long) -> Item?): List<Item>? {
    val updated = applyTo(old)
    return queue?.map { id ->
      items.firstOrNull { it.id == id }
          ?: updated.firstOrNull { it.id == id }
          ?: known(id)
          ?: return null
    } ?: updated
  }
}

/** This item as it is now, keeping the full text, which lists and changes leave out. */
fun Item.updated(new: Item): Item = new.copy(content = new.content ?: content)
