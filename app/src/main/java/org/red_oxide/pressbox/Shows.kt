// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

package org.red_oxide.pressbox

import kotlinx.serialization.Serializable

/**
 * Which items the lists show: news (items without media), podcast episodes, or both. Never neither:
 * turning one off when the other is off turns the other on.
 */
data class Shows(val news: Boolean = true, val podcasts: Boolean = true) {
  val isBoth: Boolean
    get() = news && podcasts

  /** The `media` filter for the server's item lists: `null` for both. */
  val media: Boolean?
    get() = if (isBoth) null else podcasts

  fun withNews(value: Boolean): Shows = Shows(news = value, podcasts = podcasts || !value)

  fun withPodcasts(value: Boolean): Shows = Shows(news = news || !value, podcasts = value)
}

/** The server counts each feed's episodes (26.0 on), so podcasts can be told from news. */
val Feed.countsEpisodes: Boolean
  get() = episodes != null

val Feed.hasEpisodes: Boolean
  get() = (episodes ?: 0) > 0

/** Has items without media. A feed with no items yet counts as news. */
val Feed.hasNews: Boolean
  get() = episodes == null || total > episodes || total == 0

/** Has items of a kind shown. A mixed feed is in both. */
fun Feed.isShown(shows: Shows): Boolean =
    !countsEpisodes || (shows.news && hasNews) || (shows.podcasts && hasEpisodes)

/** Unread items of the kinds shown. */
fun Feed.unread(shows: Shows): Int {
  val episodes = unreadEpisodes ?: return unread
  return (if (shows.news) maxOf(0, unread - episodes) else 0) +
      (if (shows.podcasts) episodes else 0)
}

/** With one more or one less unread item (an episode, with [episode]). */
fun Feed.countUnread(change: Int, episode: Boolean): Feed =
    copy(
        unread = maxOf(0, unread + change),
        unreadEpisodes = unreadEpisodes?.let { if (episode) maxOf(0, it + change) else it },
    )

/** With every item of a kind read: episodes ([media] true), the rest (false), or both (`null`). */
fun Feed.allRead(media: Boolean?): Feed {
  val episodes = unreadEpisodes ?: 0
  return when (media) {
    null -> copy(unread = 0, unreadEpisodes = unreadEpisodes?.let { 0 })
    true -> copy(unread = maxOf(0, unread - episodes), unreadEpisodes = 0)
    // Only the episodes are left unread.
    false -> copy(unread = episodes)
  }
}

/** Body of `POST /api/v1/items/read-all`: the filters of the list to mark read. */
@Serializable
data class MarkRead(
    val feed: String? = null,
    val tag: String? = null,
    val unread: Boolean,
    val media: Boolean? = null,
    /** Only this item and older ones, so any that arrived since stay unread. */
    val from: Long? = null,
    /**
     * When this was done, in Unix seconds: items marked unread since stay unread (pressbox 26.1
     * on).
     */
    val at: Long? = null,
) {
  constructor(
      source: Source,
      media: Boolean?,
      from: Long? = null,
      at: Long? = null,
  ) : this(
      feed = (source as? Source.OfFeed)?.id,
      tag = (source as? Source.Tagged)?.tag,
      unread = true,
      media = media,
      from = from,
      at = at,
  )
}
