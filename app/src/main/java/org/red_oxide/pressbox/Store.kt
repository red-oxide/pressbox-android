// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

package org.red_oxide.pressbox

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Something just done that the Undo toast can take back. */
data class Undoable(val kind: Kind, val message: String, val id: UUID = UUID.randomUUID()) {
  enum class Kind {
    /** Mark all as read (see [PendingMarkAll]). */
    MarkAll,
    /** Items marked read as they scrolled off the top of the list. */
    Scrolled,
  }
}

/**
 * Mark all as read, done here but not sent yet: it waits until the toast goes, so Undo needs
 * nothing from the server (which can't mark a feed unread again). What the lists showed before, to
 * put back on Undo.
 */
private class PendingMarkAll(
    /** What to mark read on the server: the list, from the newest item it showed. */
    val list: MarkRead,
    /** The feeds as they were before. */
    val before: Map<String, Feed>,
    /** The items in the lists that were unread. */
    val items: Set<Long>,
    val queue: List<Item>?,
    val latestUnread: List<Item>,
)

/** A haptic confirming something the user did, played by [App]. Each is new, so two play twice. */
class Feedback(val kind: Kind) {
  enum class Kind {
    /** Read or unread, starred or not: a light tick. */
    Toggle,
    /** Added to Up Next. */
    Added,
    /** Mark all as read. */
    Done,
    Undo,
  }
}

/** App state shared by every screen, and by what runs without one. Used from the main thread. */
class Store(
    app: Context,
    private val tokens: Tokens = TokenStore,
    /** Outlives the screens, so a change being sent isn't lost when they go. */
    val scope: CoroutineScope = MainScope(),
) {
  private val context = app.applicationContext
  private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

  var feeds by mutableStateOf(listOf<Feed>())
    private set

  var items by mutableStateOf(listOf<Item>())
    private set

  /** The list on screen; `null` is the feed list itself. */
  var source by mutableStateOf<Source?>(null)
    private set

  /** The article on screen. */
  var selectedItem by mutableStateOf<Long?>(null)

  var unreadOnly by mutableStateOf(true)
    private set

  /** News, podcasts or both, chosen on the feed list. */
  var shows by
      mutableStateOf(
          Shows(
              news = prefs.getBoolean("showNews", true),
              podcasts = prefs.getBoolean("showPodcasts", true),
          )
      )
    private set

  /** Active full-text search; searches include read items. */
  var search by mutableStateOf<String?>(null)
    private set

  /** Where the next page of [items] starts, if there is one. */
  private var nextPage: NextPage? = null
  private var loadingMore = false

  /** Counts the loads of [items], so a slow one can't replace a later one's. */
  private var loads = 0

  var isLoading by mutableStateOf(false)
    private set

  var errorMessage by mutableStateOf<String?>(null)

  /** The last load failed for lack of a connection; showing cached data. */
  var isOffline by mutableStateOf(false)
    private set

  /** When the server last answered a request, in milliseconds. */
  var lastContact by mutableStateOf<Long?>(null)
    private set

  /**
   * Why the server can't be used, though it can be reached: it rejected this device's token, failed
   * with a server error, or couldn't be connected to securely. `null` when it is fine or not known.
   */
  var serverProblem by mutableStateOf<String?>(null)
    private set

  /** Full articles opened or prefetched, for offline reading. */
  private var articles: Map<Long, Item> = emptyMap()

  /** Changes the server hasn't had yet. */
  var outbox by mutableStateOf(Outbox())
    private set

  private var isFlushing = false

  /**
   * Where to ask the server for changes from (see [sync]); `null` before the first load, or from a
   * server that can't say.
   */
  private var since: String? = null
  private var isSyncing = false

  /** Something changed while it couldn't be asked for. */
  private var syncAgain = false

  /** The episodes to play next, in order, as the server keeps them; `null` if it has no queue. */
  var queue by mutableStateOf<List<Item>?>(null)
    private set

  /** The newest unread items in any feed, for the widget. */
  private var latestUnread: List<Item> = emptyList()

  /** [latestUnread] has been loaded since the app started. */
  private var latestLoaded = false

  // Pairing in progress: the code to show the user.
  var pairCode by mutableStateOf<String?>(null)
    private set

  var pairStatus by mutableStateOf<String?>(null)
    private set

  private var pairJob: Job? = null

  var isLocked by mutableStateOf(false)
    private set

  /** Who this device is signed in as. */
  var me by mutableStateOf<Me?>(null)
    private set

  var serverVersion by mutableStateOf<ServerVersion?>(null)
    private set

  var showSettings by mutableStateOf(false)

  var server by mutableStateOf(prefs.getString("server", "") ?: "")
    private set

  var token by mutableStateOf(tokens.token(context) ?: "")
    private set

  var lockEnabled by mutableStateOf(prefs.getBoolean("lockEnabled", false))
    private set

  /** Unread count as a silent notification, which launchers show as a badge. */
  var notifyUnread by mutableStateOf(prefs.getBoolean(Unread.PREF, false))
    private set

  /** Android shows the count: notifications are allowed for pressbox and for its channel. */
  var notifyAllowed by mutableStateOf(true)
    private set

  /** Mark items read as they scroll off the top of the list. */
  var markReadOnScroll by mutableStateOf(prefs.getBoolean("markReadOnScroll", false))
    private set

  /** The last action to confirm with a haptic. */
  var feedback by mutableStateOf<Feedback?>(null)
    private set

  /** What the Undo toast offers, while it shows. */
  var undoable by mutableStateOf<Undoable?>(null)
    private set

  private var undoTimer: Job? = null

  /** Items marked read by scrolling since the toast last went: Undo marks them unread again. */
  private var scrolledRead: List<Long> = emptyList()
  private var pendingMarkAll: PendingMarkAll? = null

  private var widgetUpdate: Job? = null

  val downloads = Downloads(context, scope)

  /** Plays podcast episodes. */
  val playback = Playback(context, this)

  init {
    isLocked = lockEnabled
    outbox = Cache.loadOutbox(context)
    Cache.load(context)?.let { snapshot ->
      feeds = snapshot.feeds
      items = snapshot.items.map(outbox::applyTo)
      articles = snapshot.articles.mapValues { outbox.applyTo(it.value) }
      queue = snapshot.queue?.map(outbox::applyTo)
      since = snapshot.since
    }
    if (!isConfigured) showSettings = true
  }

  val isConfigured: Boolean
    get() = server.isNotBlank() && token.isNotEmpty()

  /** Every unread item, news and podcasts alike: the notification's and the widget's count. */
  val totalUnread: Int
    get() = feeds.filter { !it.isArchived }.sumOf { it.unread }

  /** The server counts episodes, so the lists can offer news, podcasts or both. */
  val canFilterKinds: Boolean
    get() = feeds.any { it.countsEpisodes }

  /** The `media` filter for item lists, from [shows]. */
  private val media: Boolean?
    get() = if (canFilterKinds) shows.media else null

  /** Feeds in the server's config with items of the kinds shown. */
  val shownFeeds: List<Feed>
    get() = feeds.filter { !it.isArchived && it.isShown(shows) }

  /** Tags of the feeds shown, sorted. */
  val tags: List<String>
    get() = shownFeeds.flatMap { it.tags }.toSortedSet().toList()

  /** Feeds shown with this tag. */
  fun feedsTagged(tag: String): List<Feed> = shownFeeds.filter { tag in it.tags }

  /**
   * Unread items in a list, of the kinds shown; Mark all as read marks these. Not known for
   * Starred, which has no Mark all as read.
   */
  fun unread(source: Source): Int = targets(source).sumOf { it.unread(shows) }

  /** The feeds a list spans. */
  private fun targets(source: Source): List<Feed> =
      when (source) {
        Source.All -> shownFeeds
        Source.Starred -> emptyList()
        is Source.OfFeed -> feeds.filter { it.id == source.id }
        is Source.Tagged -> feedsTagged(source.tag)
      }

  private val api: ApiClient
    get() = ApiClient(server, token)

  fun title(source: Source): String =
      when (source) {
        Source.All ->
            when (media) {
              true -> "All podcasts"
              false -> "All news"
              null -> "All items"
            }
        Source.Starred -> "Starred"
        is Source.OfFeed -> feedTitle(source.id)
        is Source.Tagged -> source.tag
      }

  fun feed(id: String): Feed? = feeds.firstOrNull { it.id == id }

  fun feedTitle(id: String): String = feed(id)?.title ?: id

  /** An item's artwork: the episode's own, else its feed's. */
  fun artwork(item: Item): Picture? =
      picture(item.media?.imageId, item.media?.image) ?: feed(item.feedId)?.let { artwork(it) }

  fun artwork(feed: Feed): Picture? = picture(feed.imageId, feed.image)

  /** Where the server's copies of artwork are, before their id. */
  val pictures: String?
    get() = api.pictures

  private fun picture(id: String?, image: String?): Picture? {
    val copy = id?.let { pictures?.plus(it) }
    return if (copy == null && image == null) null else Picture(copy, image)
  }

  fun item(id: Long): Item? =
      items.firstOrNull { it.id == id } ?: articles[id] ?: queue?.firstOrNull { it.id == id }

  /** An item, from the server if no list here has it; `null` if it can't be had. */
  suspend fun fetch(id: Long): Item? {
    item(id)?.let {
      return it
    }
    run { articles = articles + (id to outbox.applyTo(api.item(id))) }
    return item(id)
  }

  fun haptic(kind: Feedback.Kind) {
    feedback = Feedback(kind)
  }

  // Talking to the server

  /** Runs a request, showing any error instead of throwing it. */
  private suspend fun run(body: suspend () -> Unit) {
    try {
      body()
      errorMessage = null
      isOffline = false
      reached()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      if (e.isOffline()) {
        isOffline = true
        errorMessage = null
        serverProblem = null
      } else {
        errorMessage = e.message ?: e.toString()
        failed(e)
      }
    }
  }

  /** A request went through: the server is connected. */
  private fun reached() {
    lastContact = System.currentTimeMillis()
    serverProblem = null
  }

  /**
   * What a failed request says about the connection. Most HTTP errors (an item the server no longer
   * has, a request only admins may make) are about the request: the server answered, so it is
   * connected.
   */
  private fun failed(error: Exception) {
    isOffline = false
    val message = error.message ?: error.toString()
    when {
      error is ApiException.Status && error.code >= 500 -> {
        lastContact = System.currentTimeMillis()
        serverProblem = message
      }
      error is ApiException.Unauthorized ||
          error is ApiException.InvalidServer ||
          error is ApiException.NotConfigured -> serverProblem = message
      error is ApiException || error is kotlinx.serialization.SerializationException -> reached()
      // A TLS failure and the like.
      else -> serverProblem = message
    }
  }

  /** Asks the server who this device is, to show whether it is connected (Settings). */
  suspend fun checkConnection() {
    if (isConfigured) run { me = api.me() }
  }

  /**
   * Sends a change to the server, or keeps it in the outbox to send later if the server can't be
   * reached. Returns false only if the server refused it. Goes on if the caller is cancelled.
   */
  suspend fun send(change: Change): Boolean = scope.async { submit(change) }.await()

  private suspend fun submit(change: Change): Boolean {
    // While the outbox is being sent, queue behind it, so an older change to the same item can't
    // reach the server after this one.
    if (isFlushing) {
      keep(outbox.with(change))
      return true
    }
    // Kept on disk until the server has it: Android may end the app before then.
    keep(outbox.with(change))
    try {
      api.submit(change)
      errorMessage = null
      isOffline = false
      reached()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      if (e.isOffline()) isOffline = true else failed(e)
      if (e.isWorthRetrying()) return true
      errorMessage = e.message ?: e.toString()
      keep(outbox.without(change))
      return false
    }
    keep(outbox.without(change))
    return true
  }

  private fun keep(new: Outbox) {
    if (new == outbox) return
    outbox = new
    Cache.saveOutbox(context, scope, new)
  }

  /**
   * Sends the changes kept while offline, before anything is loaded so the server's unread counts
   * include them. Stops if the server still can't be reached. A change the server refuses (an item
   * it no longer has, say) is dropped, since sending it again won't help.
   */
  private suspend fun flushOutbox() {
    if (outbox.isEmpty || isFlushing) return
    isFlushing = true
    try {
      // One at a time, taking the next from the outbox each round, so changes made meanwhile are
      // sent too.
      while (true) {
        val change = outbox.changes.firstOrNull() ?: break
        try {
          api.submit(change, at = outbox.time(change))
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          if (e.isWorthRetrying()) break
        }
        keep(outbox.without(change))
      }
    } finally {
      isFlushing = false
    }
  }

  private fun saveCache() {
    Cache.save(context, scope, Snapshot(feeds, items, articles, queue, since))
  }

  private fun launch(body: suspend () -> Unit) = scope.launch { body() }

  fun reloadAsync() = launch { reload() }

  /** Loads everything again. With [prefetch], also articles to read offline. */
  suspend fun reload(prefetch: Boolean = true) {
    if (!isConfigured) {
      errorMessage = ApiException.NotConfigured().message
      return
    }
    isLoading = true
    try {
      // First, so the server's counts and items have it.
      commitMarkAll(thenReload = false)
      flushOutbox()
      run {
        // Before the lists, so nothing in between is missed.
        since = api.changes(null)?.next
        feeds = api.feeds()
        loadItems()
        loadQueue()
        loadLatest()
        if (me == null) me = api.me()
        // Older servers don't have the endpoint; that's not an error.
        if (serverVersion == null) serverVersion = quietly { api.version() }
      }
    } finally {
      isLoading = false
    }
    updateUnread()
    saveCache()
    syncDownloads()
    if (prefetch) prefetchUnread()
    if (syncAgain && since != null) sync(prefetch)
  }

  private suspend fun loadLatest() {
    latestUnread = api.items(Source.All, unreadOnly = true, limit = LATEST).items
    latestLoaded = true
  }

  private suspend fun syncDownloads() {
    quietly { api.unreadEpisodes(limit = 50) }
        ?.let { downloads.sync(it, playing = playback.item?.id, api = api) }
  }

  // Keeping up with the server: only what changed is asked for, when the server says something did
  // (while the app is open) or when the app comes back.

  /**
   * Brings everything up to date with the server, without moving what is on screen. Loads
   * everything instead if the server is too old (before 26.1) or can't tell what changed.
   */
  suspend fun sync(prefetch: Boolean = true) {
    if (!isConfigured) return
    // A list on its way may or may not have the changes, and a Mark all as read still waiting for
    // its toast isn't on the server: it reloads once sent.
    if (isSyncing || isLoading || pendingMarkAll != null) {
      syncAgain = true
      return
    }
    isSyncing = true
    var all = false
    try {
      while (true) {
        syncAgain = false
        val start = since
        if (start == null) {
          all = true
          break
        }
        flushOutbox()
        var answered = false
        run {
          val changes = api.changes(start)
          answered = true
          if (changes == null || changes.reset) {
            all = true
          } else {
            apply(changes, prefetch)
            since = changes.next
            if (changes.more) syncAgain = true
          }
        }
        // Offline, say: try again later, not at once.
        if (!answered || all || !syncAgain) break
      }
    } finally {
      isSyncing = false
    }
    if (all) reload(prefetch) else saveCache()
  }

  private suspend fun apply(news: Changes, prefetch: Boolean) {
    if (!latestLoaded) loadLatest()
    // What was changed here and not sent yet is newer.
    val changes =
        news.copy(
            items = news.items.map(outbox::applyTo),
            queue = news.queue.takeIf { outbox.queue == null },
        )
    val known = changes.items.mapNotNull { item(it.id) }.associateBy { it.id }
    val counts = changes.changeCounts { known[it] }
    queue?.let { old ->
      val new = changes.queueAfter(old) { item(it) }
      if (new == null) loadQueue() else if (new != old) queue = new
      playback.syncNext()
    }
    val whole = nextPage == null
    items = changes.applyTo(items, whole) { isListed(it) }
    latestUnread =
        changes
            .applyTo(latestUnread, whole = latestUnread.size < LATEST) { !it.read }
            .filter { !it.read }
            .take(LATEST)
    for (new in changes.items) {
      articles[new.id]?.let { articles = articles + (new.id to it.updated(new)) }
      if (new.read && playback.item?.id != new.id) downloads.remove(new.id)
    }
    if (counts) feeds = api.feeds()
    updateUnread()
    if (changes.items.any { it.id !in known && !it.read }) {
      syncDownloads()
      if (prefetch) prefetchUnread()
    }
  }

  /**
   * Whether the list showing has this item, as [loadItems] asks the server for it. Which items
   * match a search is for the server to say.
   */
  private fun isListed(item: Item): Boolean {
    val source = source ?: return false
    if (search != null || (media != null && media != item.isEpisode)) return false
    val listed =
        when (source) {
          Source.All -> true
          Source.Starred -> return item.starred
          is Source.OfFeed -> item.feedId == source.id
          is Source.Tagged -> feed(item.feedId)?.tags?.contains(source.tag) == true
        }
    return listed && (!unreadOnly || !item.read)
  }

  /**
   * The app is back: what changed meanwhile, and a list of unread items without those read since,
   * as when it is loaded.
   */
  suspend fun catchUp() {
    if (since == null || lastContact == null) {
      reload()
      return
    }
    sync()
    if (pendingMarkAll != null || !unreadOnly || search != null || source == Source.Starred) return
    items = items.filter { !it.read }
    // What is left may not fill the screen, so ask for the next page now.
    if (items.isEmpty()) run { loadItems() } else loadMoreIfNeeded(items.size - 1)
  }

  /**
   * Listens while the app is open, and syncs each time the server says something changed. Ends when
   * cancelled, or at once with a server that can't say (before 26.1).
   */
  suspend fun followChanges() {
    var failures = 0
    while (isConfigured) {
      var heard = false
      try {
        api.events().collect {
          heard = true
          sync()
        }
      } catch (e: CancellationException) {
        throw e
      } catch (_: ApiException.NotFound) {
        return
      } catch (_: Exception) {
        // Offline, or the server is restarting: listen again in a while.
      }
      failures = if (heard) 0 else failures + 1
      delay(minOf(60_000L, 1000L shl minOf(failures, 6)))
    }
  }

  /** The result of a request whose failure has no one to tell, or `null`. */
  private suspend fun <T> quietly(body: suspend () -> T): T? =
      try {
        body()
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        null
      }

  private suspend fun loadItems() {
    val source = source ?: return
    // A Mark all as read still waiting out its toast goes to the server first, so the items come
    // back read.
    commitMarkAll(thenReload = false)
    // So does one that couldn't be sent before.
    if (outbox.markAll.isNotEmpty()) flushOutbox()
    loads += 1
    val load = loads
    val before = since
    val page = api.items(source, unreadOnly, search, media)
    if (load != loads) return
    items = page.items.map(outbox::applyTo)
    nextPage = page.next
    // Changes merged into the old list meanwhile may be missing from this one: ask for them again.
    if (since != before) {
      since = before
      launch { sync() }
    }
  }

  /** The queue as the server has it, unless a change to it here is still to be sent. */
  private suspend fun loadQueue() {
    val loaded = api.queue()
    if (outbox.queue == null) queue = loaded?.map(outbox::applyTo)
    playback.syncNext()
  }

  /** For [PlaybackService], which may play on for hours with no screen to reload anything. */
  suspend fun refreshQueue() {
    quietly { loadQueue() }
  }

  fun select(source: Source?) {
    this.source = source
    selectedItem = null
    search = null
    items = emptyList()
    nextPage = null
    loads += 1
    if (source != null) launch { run { loadItems() } }
  }

  fun updateUnreadOnly(value: Boolean) = launch {
    unreadOnly = value
    run { loadItems() }
  }

  /** Shows news, podcasts or both. A list with nothing left to show goes back to all items. */
  fun updateShows(value: Shows) {
    if (value == shows) return
    shows = value
    prefs.edit {
      putBoolean("showNews", value.news)
      putBoolean("showPodcasts", value.podcasts)
    }
    val source = source ?: return
    val empty =
        when (source) {
          is Source.OfFeed -> feed(source.id)?.isShown(value) == false
          is Source.Tagged -> feedsTagged(source.tag).isEmpty()
          else -> false
        }
    if (empty) select(Source.All) else launch { run { loadItems() } }
  }

  fun updateSearch(text: String?) = launch {
    search = text?.trim()?.ifEmpty { null }
    run { loadItems() }
  }

  /** Loads the next page when [index] is among the last few items. */
  fun loadMoreIfNeeded(index: Int) {
    val next = nextPage ?: return
    val source = source ?: return
    if (loadingMore || index < items.size - 5) return
    loadingMore = true
    val load = loads
    launch {
      try {
        run {
          val page = api.items(source, unreadOnly, search, media, after = next)
          if (load == loads) {
            val have = items.map { it.id }.toSet()
            items = items + page.items.filter { it.id !in have }.map(outbox::applyTo)
            nextPage = page.next
          }
        }
      } finally {
        loadingMore = false
      }
    }
  }

  /**
   * The full item with content, from the server or the offline cache, and marks it read, unless it
   * is a podcast episode: those are read once played to the end.
   */
  suspend fun open(item: Item): Item {
    var full = articles[item.id] ?: item
    run {
      full = outbox.applyTo(api.item(item.id))
      articles = articles + (item.id to full)
    }
    if (!full.isEpisode) {
      setRead(full, true)
      full = full.copy(read = true)
    }
    saveCache()
    return full
  }

  /** Shows an item a widget opened, fetching it if no list here has it. */
  suspend fun reveal(id: Long) {
    if (fetch(id) == null) return
    if (source == null) select(Source.All)
    selectedItem = id
  }

  /** Downloads the content of unread items not cached yet, so they can be read offline. */
  private suspend fun prefetchUnread() {
    val missing = items.filter { !it.read && it.id !in articles }.take(30)
    if (missing.isEmpty()) return
    for (item in missing) {
      val full = quietly { api.item(item.id) } ?: break
      articles = articles + (item.id to outbox.applyTo(full))
    }
    saveCache()
  }

  // Read and starred

  /**
   * Marks an item read or unread: here at once, and on the server as soon as it can be reached.
   * Undone if the server refuses it.
   */
  suspend fun setRead(item: Item, value: Boolean) {
    // The list's copy, which may be newer than the caller's.
    if ((this.item(item.id) ?: item).read == value) return
    applyRead(item, value)
    if (!send(Change.Read(item.id, value))) applyRead(item, !value)
  }

  fun setReadAsync(item: Item, value: Boolean) = launch { setRead(item, value) }

  private fun applyRead(item: Item, value: Boolean) {
    update(item.id) { it.copy(read = value) }
    if (value) {
      // As on the server: read items leave Up Next.
      leaveQueue(item.id)
      latestUnread = latestUnread.filter { it.id != item.id }
      if (playback.item?.id != item.id) downloads.remove(item.id)
    }
    feeds = feeds.map {
      if (it.id == item.feedId) it.countUnread(if (value) -1 else 1, item.isEpisode) else it
    }
    updateUnread()
    saveCache()
  }

  /** Stars or unstars an item, as [setRead] does. */
  fun setStarred(item: Item, value: Boolean) = launch {
    update(item.id) { it.copy(starred = value) }
    saveCache()
    if (!send(Change.Starred(item.id, value))) {
      update(item.id) { it.copy(starred = !value) }
      saveCache()
    }
  }

  private fun update(id: Long, change: (Item) -> Item) {
    items = items.map { if (it.id == id) change(it) else it }
    queue = queue?.map { if (it.id == id) change(it) else it }
    articles[id]?.let { articles = articles + (id to change(it)) }
  }

  // Mark all as read

  /**
   * Marks every item in the list read: here at once, with Undo, and on the server once the toast
   * goes ([commitMarkAll]), or before anything else is loaded.
   */
  suspend fun markAllRead() {
    val source = source ?: return
    if (targets(source).none { it.unread(shows) > 0 }) return
    // An earlier one, still waiting, goes first.
    commitMarkAll(thenReload = false)
    val marked = targets(source).filter { it.unread(shows) > 0 }.associateBy { it.id }
    val count = marked.values.sumOf { it.unread(shows) }
    val media = media
    // Of a kind shown, in a feed being marked.
    val affected = { item: Item ->
      item.feedId in marked && (media == null || media == item.isEpisode)
    }
    val unread = items.filter { !it.read && affected(it) }.map { it.id }.toSet()
    // Not from a search, which isn't what is marked.
    val newest = if (search == null) items.firstOrNull()?.id else null
    val list = MarkRead(source, media, from = newest, at = System.currentTimeMillis() / 1000)
    pendingMarkAll = PendingMarkAll(list, marked, unread, queue, latestUnread)
    feeds = feeds.map { if (it.id in marked) it.allRead(media) else it }
    items = items.map { if (it.id in unread) it.copy(read = true) else it }
    articles = articles.mapValues { (id, item) ->
      if (id in unread) item.copy(read = true) else item
    }
    // As on the server: read items leave Up Next.
    queue = queue?.filterNot(affected)
    latestUnread = latestUnread.filterNot(affected)
    playback.syncNext()
    updateUnread()
    saveCache()
    offerUndo(Undoable.Kind.MarkAll, markedRead(count))
  }

  /**
   * Sends a Mark all as read that was waiting for its toast to go (or keeps it, like other changes,
   * until the server can be reached), then (with [thenReload]) reloads, for the server's counts.
   */
  private suspend fun commitMarkAll(thenReload: Boolean = true) {
    val pending = pendingMarkAll ?: return
    pendingMarkAll = null
    if (undoable?.kind == Undoable.Kind.MarkAll) hideUndo()
    keep(outbox.withoutRead(pending.items, pending.list.at ?: 0))
    send(Change.MarkAll(pending.list))
    if (thenReload) reload()
  }

  /** Undo for Mark all as read, before it was sent: the lists as they were. */
  private fun cancelMarkAll() {
    val pending = pendingMarkAll ?: return
    pendingMarkAll = null
    feeds = feeds.map { feed ->
      pending.before[feed.id]?.let {
        feed.copy(unread = it.unread, unreadEpisodes = it.unreadEpisodes)
      } ?: feed
    }
    items = items.map { if (it.id in pending.items) it.copy(read = false) else it }
    articles = articles.mapValues { (id, item) ->
      if (id in pending.items) item.copy(read = false) else item
    }
    queue = pending.queue
    latestUnread = pending.latestUnread
    playback.syncNext()
    updateUnread()
    saveCache()
  }

  // The Undo toast: a few seconds to take back marking items read in bulk.

  private fun markedRead(count: Int) =
      if (count == 1) "Marked 1 item as read" else "Marked $count items as read"

  /** Shows the toast, replacing any other: what that one offered stands. */
  private fun offerUndo(kind: Undoable.Kind, message: String) {
    undoable?.let { if (it.kind != kind) settle(it.kind) }
    undoable = Undoable(kind, message)
    undoTimer?.cancel()
    undoTimer = scope.launch {
      delay(UNDO_MS)
      // This job is done: hiding the toast mustn't cancel what follows.
      undoTimer = null
      dismissUndo()
    }
  }

  /**
   * The toast goes without Undo: what it offered stands. Also when the app goes to the background,
   * where the toast won't be seen.
   */
  fun dismissUndo() {
    val shown = undoable ?: return
    hideUndo()
    settle(shown.kind)
  }

  /** Takes back what the toast offers. */
  fun undo() {
    val shown = undoable ?: return
    hideUndo()
    haptic(Feedback.Kind.Undo)
    when (shown.kind) {
      Undoable.Kind.Scrolled -> {
        val ids = scrolledRead
        scrolledRead = emptyList()
        launch { for (id in ids) item(id)?.let { setRead(it, false) } }
      }
      Undoable.Kind.MarkAll -> cancelMarkAll()
    }
  }

  /**
   * Marks items read that scrolled off the top of the list, offering Undo for every one since the
   * toast last went.
   */
  fun markReadScrolledPast(passed: List<Item>) {
    val unread = passed.filter { !it.read }
    if (unread.isEmpty()) return
    launch { for (item in unread) setRead(item, true) }
    offerScrolledUndo(unread.map { it.id })
  }

  private fun offerScrolledUndo(ids: List<Long>) {
    scrolledRead = (scrolledRead + ids).distinct()
    offerUndo(Undoable.Kind.Scrolled, markedRead(scrolledRead.size))
  }

  private fun hideUndo() {
    undoTimer?.cancel()
    undoTimer = null
    undoable = null
  }

  private fun settle(kind: Undoable.Kind) {
    when (kind) {
      Undoable.Kind.Scrolled -> scrolledRead = emptyList()
      Undoable.Kind.MarkAll -> launch { commitMarkAll() }
    }
  }

  fun refreshServer() = launch {
    run { api.refresh() }
    delay(3000)
    reload()
  }

  // Podcasts

  /** Saves where playback stopped, here and on the server. */
  suspend fun savePosition(id: Long, seconds: Int) {
    update(id) { it.copy(position = seconds) }
    send(Change.Position(id, seconds))
  }

  /** An episode played to the end: read, its position forgotten, and out of Up Next. */
  suspend fun finished(item: Item) {
    update(item.id) { it.copy(position = 0) }
    val current = this.item(item.id) ?: item
    val queued = isQueued(item)
    if (!current.read) applyRead(current, true) else leaveQueue(item.id)
    if (playback.item?.id != item.id) downloads.remove(item.id)
    updateWidgets()
    send(Change.Position(item.id, 0))
    send(Change.Read(item.id, true))
    // Already read (played again), marking it read changed nothing on the server.
    if (current.read && queued) send(Change.Queue(queue.orEmpty().map { it.id }))
  }

  suspend fun chapters(id: Long): List<Chapter> = quietly { api.chapters(id) }.orEmpty()

  suspend fun transcript(item: Item): Transcript? {
    var transcript: Transcript? = null
    run { transcript = api.transcript(item.id) }
    return transcript
  }

  // Up Next

  fun isQueued(item: Item): Boolean = queue.orEmpty().any { it.id == item.id }

  /** Adds an episode to Up Next: to play next, or after the rest. Moves it if it is there. */
  fun enqueue(item: Item, next: Boolean = false) {
    val rest = queue.orEmpty().filter { it.id != item.id }
    updateQueue(if (next) listOf(item) + rest else rest + item)
  }

  fun dequeue(item: Item) = updateQueue(queue.orEmpty().filter { it.id != item.id })

  /**
   * Replaces Up Next (to reorder it, say): here at once, and on the server as soon as it can be
   * reached.
   */
  fun updateQueue(new: List<Item>) {
    val old = queue
    show(new)
    launch { if (!send(Change.Queue(new.map { it.id }))) show(old) }
  }

  private fun show(new: List<Item>?) {
    queue = new
    playback.syncNext()
    saveCache()
    updateWidgets()
  }

  /** Takes an episode out of Up Next here (the server does so itself). */
  private fun leaveQueue(id: Long) {
    if (queue.orEmpty().none { it.id == id }) return
    queue = queue?.filter { it.id != id }
    playback.syncNext()
  }

  // Pairing

  /** Asks the server to pair this device and waits for approval. */
  fun startPairing(newServer: String, name: String) {
    pairJob?.cancel()
    saveServer(newServer)
    pairCode = null
    pairStatus = "Contacting the server…"
    val client = ApiClient(server, null)
    pairJob = scope.launch {
      try {
        val start = client.pairStart(name)
        pairCode = start.code
        pairStatus = "Waiting for approval…"
        val deadline = System.currentTimeMillis() + start.expiresIn * 1000L
        while (System.currentTimeMillis() < deadline) {
          delay(2000)
          val approved = client.pairPoll(start.pollId)
          if (approved != null) {
            saveToken(approved.token)
            me = null
            pairCode = null
            pairStatus = "Paired as ${approved.name}."
            signedIn()
            return@launch
          }
        }
        pairCode = null
        pairStatus = "The code expired. Try again."
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        pairCode = null
        pairStatus =
            listOfNotNull(
                    e.message ?: e.toString(),
                    // Pairing is turned off.
                    ("Whoever runs it can add this device with `pressboxctl add-device`; enter " +
                            "the token they give you below.")
                        .takeIf { e is ApiException.Refused && e.code == 403 },
                )
                .joinToString(" ")
      }
    }
  }

  private suspend fun signedIn() {
    Unread.schedule(context, isConfigured)
    reload()
    if (errorMessage == null) showSettings = false
  }

  fun cancelPairing() {
    pairJob?.cancel()
    pairCode = null
    pairStatus = null
  }

  /** Signs in with a token from `pressboxctl add-device` instead of pairing. */
  fun useToken(newServer: String, newToken: String) = launch {
    saveServer(newServer)
    saveToken(newToken)
    me = null
    signedIn()
  }

  /**
   * Approves another device's pairing code, for [user] if given (admins only). Returns "device for
   * user" on success.
   */
  suspend fun approve(code: String, user: String?): String? {
    var result: String? = null
    run {
      val approved = api.approve(code, user)
      result = "${approved.name} for ${approved.user}"
    }
    return result
  }

  // Devices and feed requests, for Settings. These fail with an exception to show there.

  suspend fun devices(): List<Device> = api.devices()

  suspend fun removeDevice(device: Device) = api.removeDevice(device.name)

  suspend fun feedRequests(): List<FeedRequest> = api.feedRequests()

  suspend fun requestFeed(address: String): FeedRequest = api.requestFeed(address)

  suspend fun removeFeedRequest(request: FeedRequest) = api.removeFeedRequest(request.id)

  /**
   * Signs out: the server forgets this device's token, if it can be reached, and the app forgets
   * everything.
   */
  fun signOut() {
    val api = api
    forget()
    launch { quietly { api.signOut() } }
  }

  fun forget() {
    playback.discard()
    hideUndo()
    pendingMarkAll = null
    scrolledRead = emptyList()
    saveToken("")
    me = null
    serverVersion = null
    lastContact = null
    serverProblem = null
    feeds = emptyList()
    items = emptyList()
    articles = emptyMap()
    queue = null
    latestUnread = emptyList()
    latestLoaded = false
    since = null
    outbox = Outbox()
    source = null
    selectedItem = null
    loads += 1
    downloads.removeAll()
    Cache.clear(context, scope)
    Unread.schedule(context, isConfigured)
    Unread.cancel(context)
    updateWidgets()
  }

  private fun saveServer(value: String) {
    server = value.trim()
    prefs.edit { putString("server", server) }
    serverVersion = null
  }

  private fun saveToken(value: String) {
    token = value.trim()
    tokens.setToken(context, token)
  }

  // Settings

  fun updateLockEnabled(value: Boolean) {
    lockEnabled = value
    prefs.edit { putBoolean("lockEnabled", value) }
  }

  fun updateMarkReadOnScroll(value: Boolean) {
    markReadOnScroll = value
    prefs.edit { putBoolean("markReadOnScroll", value) }
  }

  fun updateNotifyUnread(value: Boolean) {
    notifyUnread = value
    prefs.edit { putBoolean(Unread.PREF, value) }
    updateUnread()
  }

  /** Turning notifications off in Android's settings doesn't tell the app, so this looks. */
  fun checkNotifyAllowed() {
    notifyAllowed = Unread.isShown(context)
  }

  private fun updateUnread() {
    Unread.show(context, if (notifyUnread) totalUnread else 0)
    checkNotifyAllowed()
    updateWidgets()
  }

  // Lock

  fun lockIfEnabled() {
    if (lockEnabled) isLocked = true
  }

  fun unlocked() {
    isLocked = false
  }

  // Widgets

  /** Writes what the widgets show, a moment after the last change: one action can change much. */
  fun updateWidgets() {
    widgetUpdate?.cancel()
    widgetUpdate = scope.launch {
      delay(300)
      WidgetStore.save(context, widgetSnapshot())
    }
  }

  private fun widgetSnapshot(): WidgetSnapshot {
    val entry = { item: Item -> WidgetSnapshot.Entry(item.id, item.title, feedTitle(item.feedId)) }
    // Nothing loaded: the episode last played, which the widget's button resumes.
    val playing = playback.item ?: playback.lastEpisode?.let { item(it) }
    return WidgetSnapshot(
        configured = isConfigured,
        unread = totalUnread,
        // Before the first reload since the app started, what they already show.
        latest =
            if (lastContact == null && isConfigured) WidgetStore.snapshot.value.latest
            else latestUnread.filter { !it.read }.map(entry),
        nowPlaying = playing?.let(entry),
        isPlaying = playback.isPlaying,
        position = if (playback.item != null) playback.position.toInt() else playing?.position ?: 0,
        duration = playback.duration?.toInt() ?: playing?.media?.duration,
        hasQueue = queue != null,
        upNext = queue.orEmpty().filter { it.id != playing?.id }.take(4).map(entry),
    )
  }

  companion object {
    /** How long the Undo toast stays. */
    const val UNDO_MS = 6000L

    /** How many of the newest unread items the widget can show. */
    private const val LATEST = 8
  }
}
