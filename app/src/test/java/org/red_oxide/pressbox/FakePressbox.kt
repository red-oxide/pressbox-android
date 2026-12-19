// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

package org.red_oxide.pressbox

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Looper
import java.io.ByteArrayOutputStream
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import org.junit.Assert.fail
import org.robolectric.Shadows.shadowOf

/** The Android that Robolectric plays; newer ones need a newer JDK than CI's. */
const val SDK = 35

/** A signed-in device, without the Keystore. */
class FakeTokens(private var token: String? = "secret") : Tokens {
  override fun token(context: Context): String? = token

  override fun setToken(context: Context, token: String) {
    this.token = token.ifEmpty { null }
  }
}

/** The app, signed in without the Keystore. */
class TestApp : PressboxApp() {
  override val store by lazy { Store(this, FakeTokens()) }
}

/** A small pressboxd: a blog, a podcast and a mixed feed, which changes as it is told. */
class FakePressbox {
  /** An HTTP status to answer every request with instead. */
  @Volatile var failing: Int? = null
  /** Answers "404" to changes, as for an item it no longer has. */
  @Volatile var refusing = false

  /** Is a pressbox 26.1, which says what changed, and lists devices and feed requests. */
  @Volatile var modern = false

  /** What to answer, in turn, about what changed; nothing, after that. */
  val news = CopyOnWriteArrayList<String>()
  /** What was asked for with "since". */
  val since = CopyOnWriteArrayList<String>()

  /** Changes asked for, as "PUT /api/v1/items/1/read {...}". */
  val changes = CopyOnWriteArrayList<String>()
  val mediaRequests = CopyOnWriteArrayList<RecordedRequest>()
  private val read = mutableSetOf<Int>()
  private var queue = listOf(12)

  private val server = MockWebServer()
  val url: String
    get() = server.url("/").toString()

  fun start() {
    server.dispatcher =
        object : Dispatcher() {
          override fun dispatch(request: RecordedRequest): MockResponse =
              synchronized(this@FakePressbox) { answer(request) }
        }
    server.start()
  }

  fun stop() = server.close()

  private fun json(body: String, code: Int = 200) =
      MockResponse.Builder().code(code).body(body).build()

  private fun answer(request: RecordedRequest): MockResponse {
    failing?.let {
      return json("{}", it)
    }
    val path = request.url.encodedPath
    if (path.startsWith("/art/")) return art(path.last().code)
    if (path.startsWith("/media/")) return media(request)
    if (request.method != "GET") {
      if (refusing) return json("{}", 404)
      if (path == "/api/v1/feed-requests") return json(REQUEST, 201)
      val body = request.body?.utf8() ?: ""
      changes += "${request.method} $path $body".trim()
      val id = Regex("/items/(\\d+)/read").find(path)?.groupValues?.get(1)?.toInt()
      when {
        id != null -> if ("true" in body) read += id else read -= id
        path.endsWith("/items/read-all") -> {
          val from = Regex("\"from\":(\\d+)").find(body)?.groupValues?.get(1)?.toInt()
          val episodes = Regex("\"media\":(\\w+)").find(body)?.groupValues?.get(1)?.toBoolean()
          read +=
              ids.drop(ids.indexOf(from).coerceAtLeast(0)).filter {
                episodes == null || isEpisode(it) == episodes
              }
        }
        path == "/api/v1/queue" ->
            queue = Regex("\\d+").findAll(body).map { it.value.toInt() }.toList()
      }
      return json(if ("read-all" in path) """{"updated":1}""" else """{"items":[]}""")
    }
    val query = request.url
    return when {
      path == "/api/v1/feeds" -> json(feeds())
      path == "/api/v1/items" -> {
        val items = ids.filter { id ->
          (query.queryParameter("unread") != "true" || id !in read) &&
              (query.queryParameter("feed")?.let { it == feedOf(id) } ?: true) &&
              (query.queryParameter("media")?.let { it.toBoolean() == isEpisode(id) } ?: true) &&
              query.queryParameter("starred") != "true"
        }
        json("""{"items":[${items.joinToString(",") { item(it) }}]}""")
      }
      modern && path == "/api/v1/changes" -> {
        val asked = query.queryParameter("since")
        if (asked != null) since += asked
        json(if (asked == null || news.isEmpty()) NOTHING else news.removeAt(0))
      }
      modern && path == "/api/v1/devices" ->
          json(
              """[{"name":"phone","user":"chris","created":0,"last_seen":1790000000},
                  {"name":"old laptop","user":"chris","created":0}]"""
          )
      modern && path == "/api/v1/feed-requests" -> json("[$REQUEST]")
      path == "/api/v1/queue" ->
          json("""{"items":[${queue.filter { it !in read }.joinToString(",") { item(it) }}]}""")
      path == "/api/v1/me" -> json("""{"user":"chris","admin":true,"device":"phone"}""")
      path == "/api/v1/version" -> json("""{"version":"26.0.0","api":1}""")
      path.endsWith("/chapters") ->
          json("""{"chapters":[{"start":0,"title":"Intro"},{"start":600,"title":"Main"}]}""")
      path.startsWith("/api/v1/items/") -> json(item(path.substringAfterLast('/').toInt(), true))
      else -> json("{}", 404)
    }
  }

  /** Says item [id] changed, as it is here now. */
  fun changed(id: Int, starred: Boolean = false, next: String = "n2") {
    val json =
        synchronized(this) { item(id) }.replace(""""starred":false""", """"starred":$starred""")
    news += """{"items":[$json],"removed":[],"next":"$next","more":false,"reset":false}"""
  }

  /** Reads an item on another device. */
  fun readElsewhere(id: Int) {
    synchronized(this) { read += id }
  }

  /** News 1 to 3, and episodes 11 to 14; 14 is in the mixed feed, with 3. */
  private val ids = listOf(1, 11, 2, 12, 3, 13, 14)

  private fun isEpisode(id: Int) = id > 10

  private fun feedOf(id: Int) =
      when (id) {
        3,
        14 -> "mixed"
        in 1..2 -> "blog"
        else -> "pod"
      }

  private fun feeds(): String {
    fun feed(id: String, title: String, tags: String, image: Boolean): String {
      val mine = ids.filter { feedOf(it) == id }
      val unread = mine.filter { it !in read }
      val art = if (image) ""","image":"${server.url("/art/${id.first()}")}"""" else ""
      return """{"id":"$id","title":"$title","url":"u","tags":$tags,"unread":${unread.size},
          "total":${mine.size},"episodes":${mine.count { isEpisode(it) }},
          "unread_episodes":${unread.count { isEpisode(it) }}$art}"""
    }
    return listOf(
            feed("blog", "A quiet blog", """["reading"]""", image = false),
            feed("pod", "Ballpark Radio", """["listening"]""", image = true),
            feed("mixed", "Project news", """["reading","listening"]""", image = true),
        )
        .joinToString(",", "[", "]")
  }

  private fun item(id: Int, full: Boolean = false): String {
    val media =
        if (isEpisode(id))
            ""","media":{"enclosures":[{"url":"${server.url("/media/$id.mp3")}","mime":"audio/mpeg"},
               {"url":"${server.url("/media/$id.mp4")}","mime":"video/mp4"}],"duration":3600,
               "season":2,"episode":$id,"chapters":"c"},"position":${if (id == 12) 754 else 0}"""
        else ""
    val content =
        if (full) ""","content":"<p>The text of item $id, with <a href='x'>a link</a>.</p>""""
        else ""
    val title = if (isEpisode(id)) "Episode $id: extra innings" else "Article $id, and what changed"
    val published = System.currentTimeMillis() / 1000 - id * 3600
    return """{"id":$id,"feed_id":"${feedOf(id)}","title":"$title","url":"https://x.invalid/$id",
        "published":$published,"read":${id in read},"starred":false$media$content}"""
  }

  /** The episodes' files, all the same, with byte ranges. */
  private fun media(request: RecordedRequest): MockResponse {
    mediaRequests += request
    val from = request.headers["Range"]?.removePrefix("bytes=")?.removeSuffix("-")?.toInt()
    return MockResponse.Builder()
        .code(if (from == null) 200 else 206)
        .body(Buffer().write(MEDIA, from ?: 0, MEDIA.size - (from ?: 0)))
        .build()
  }

  private fun art(seed: Int): MockResponse {
    val bitmap = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(Color.HSVToColor(floatArrayOf(seed * 37f % 360, 0.5f, 0.6f)))
    canvas.drawCircle(120f, 70f, 50f, Paint().apply { color = Color.WHITE })
    val out = ByteArrayOutputStream()
    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
    return MockResponse.Builder()
        .addHeader("Content-Type", "image/png")
        .body(Buffer().write(out.toByteArray()))
        .build()
  }

  companion object {
    const val NOTHING = """{"items":[],"removed":[],"next":"n1","more":false,"reset":false}"""
    const val REQUEST =
        """{"id":4,"user":"chris","url":"https://x.example","requested":0,
            "feeds":[{"url":"https://x.example/feed","title":"X Files","format":"RSS"}]}"""
    val MEDIA = ByteArray(200_000) { (it % 251).toByte() }
  }
}

/** Lets the main thread work until [done], while other threads talk to the fake server. */
fun waitUntil(what: String, done: () -> Boolean) {
  val deadline = System.nanoTime() + 10_000_000_000
  while (!done()) {
    if (System.nanoTime() > deadline) fail("Still waiting: $what")
    shadowOf(Looper.getMainLooper()).idle()
    Thread.sleep(5)
  }
}

/** Moves the main thread's clock on. */
fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
