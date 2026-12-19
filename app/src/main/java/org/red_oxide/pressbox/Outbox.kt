// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

package org.red_oxide.pressbox

import kotlinx.serialization.Serializable

/** A change to an item (or Up Next) that is sent to the server. */
sealed interface Change {
  data class Read(val id: Long, val value: Boolean) : Change

  data class Starred(val id: Long, val value: Boolean) : Change

  data class Position(val id: Long, val seconds: Int) : Change

  /** The whole Up Next queue, in order. */
  data class Queue(val ids: List<Long>) : Change
}

/**
 * Changes made while the server couldn't be reached, kept on disk and sent when it can be (see
 * [Store.send]). For each item only the latest change of each kind is kept: marking an episode read
 * twice, or saving its position every 15 seconds while offline, leaves one change to send.
 */
@Serializable
data class Outbox(
    val read: Map<Long, Boolean> = emptyMap(),
    val starred: Map<Long, Boolean> = emptyMap(),
    val positions: Map<Long, Int> = emptyMap(),
    /**
     * The latest Up Next queue, sent after the rest: the server takes items marked read out of it.
     */
    val queue: List<Long>? = null,
    /** When each change was made, in Unix seconds, by [key]. */
    val times: Map<String, Long> = emptyMap(),
) {
  val isEmpty: Boolean
    get() = read.isEmpty() && starred.isEmpty() && positions.isEmpty() && queue == null

  val changes: List<Change>
    get() =
        read.map { Change.Read(it.key, it.value) } +
            starred.map { Change.Starred(it.key, it.value) } +
            positions.map { Change.Position(it.key, it.value) } +
            listOfNotNull(queue?.let { Change.Queue(it) })

  private fun key(change: Change): String =
      when (change) {
        is Change.Read -> "read ${change.id}"
        is Change.Starred -> "starred ${change.id}"
        is Change.Position -> "position ${change.id}"
        is Change.Queue -> "queue"
      }

  /** When [change] was made, if that is known. */
  fun time(change: Change): Long? = times[key(change)]

  /** Keeps [change] to send later, replacing any earlier one of its kind. */
  fun with(change: Change, at: Long = System.currentTimeMillis() / 1000): Outbox =
      when (change) {
        is Change.Read -> copy(read = read + (change.id to change.value))
        is Change.Starred -> copy(starred = starred + (change.id to change.value))
        is Change.Position -> copy(positions = positions + (change.id to change.seconds))
        is Change.Queue -> copy(queue = change.ids)
      }.copy(times = times + (key(change) to at))

  /** Without any kept change of the same kind for the same item: [change] replaces it. */
  fun supersededBy(change: Change): Outbox =
      when (change) {
        is Change.Read -> copy(read = read - change.id)
        is Change.Starred -> copy(starred = starred - change.id)
        is Change.Position -> copy(positions = positions - change.id)
        is Change.Queue -> copy(queue = null)
      }.copy(times = times - key(change))

  /** Without [change], once it has been sent, unless a newer one of its kind was kept meanwhile. */
  fun without(change: Change): Outbox = if (change in changes) supersededBy(change) else this

  /** [item] as the changes kept here leave it, for a copy from before them. */
  fun applyTo(item: Item): Item =
      item.copy(
          read = read[item.id] ?: item.read,
          starred = starred[item.id] ?: item.starred,
          position = positions[item.id] ?: item.position,
      )
}
