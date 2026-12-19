// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

package org.red_oxide.pressbox

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** [ApiClient] against a fake server: the requests it builds, and what it makes of the answers. */
class ApiClientTest {
  private val server = MockWebServer()
  private val api by lazy { ApiClient(server.url("/").toString(), "secret") }

  @Before fun start() = server.start()

  @After fun stop() = server.close()

  private fun answer(body: String = "", code: Int = 200) =
      server.enqueue(MockResponse.Builder().code(code).body(body).build())

  private fun request(): RecordedRequest = server.takeRequest()

  private val RecordedRequest.query: Map<String, String?>
    get() = url.queryParameterNames.associateWith { url.queryParameter(it) }

  private fun error(work: suspend () -> Unit): Throwable? =
      runCatching { runBlocking { work() } }.exceptionOrNull()

  @Test
  fun sendsTheTokenAndDecodesSnakeCase() = runBlocking {
    answer(
        """[{"id":"news","title":"News","url":"u","site_url":"s","tags":["a"],"unread":2,"total":5,
           "episodes":1,"unread_episodes":1,"something_new":true}]"""
    )
    val feed = api.feeds().single()
    assertEquals("s", feed.siteUrl)
    assertEquals(1, feed.unreadEpisodes)
    val request = request()
    assertEquals("GET", request.method)
    assertEquals("/api/v1/feeds", request.url.encodedPath)
    assertEquals("Bearer secret", request.headers["Authorization"])
  }

  @Test
  fun keepsTheServersPath() = runBlocking {
    answer("[]")
    ApiClient(server.url("/pressbox//").toString(), null).feeds()
    val request = request()
    assertEquals("/pressbox/api/v1/feeds", request.url.encodedPath)
    assertNull(request.headers["Authorization"])
  }

  @Test
  fun needsAServer() {
    assertTrue(error { ApiClient(" ", null).feeds() } is ApiException.NotConfigured)
    assertTrue(error { ApiClient("example", null).feeds() } is ApiException.InvalidServer)
  }

  @Test
  fun filtersLists() = runBlocking {
    val page = """{"items":[],"next_cursor":"c2"}"""
    answer(page)
    val got = api.items(Source.OfFeed("news"), unreadOnly = true, after = NextPage.Cursor("c1"))
    assertEquals(NextPage.Cursor("c2"), got.next)
    assertEquals(
        mapOf("limit" to "100", "feed" to "news", "unread" to "true", "cursor" to "c1"),
        request().query,
    )
    answer(page)
    api.items(Source.Tagged("tech"), unreadOnly = false, media = false)
    assertEquals(mapOf("limit" to "100", "tag" to "tech", "media" to "false"), request().query)
    answer(page)
    api.items(Source.All, unreadOnly = true, search = "nix")
    assertEquals(
        "search has read items too",
        mapOf("limit" to "100", "q" to "nix"),
        request().query,
    )
    answer(page)
    api.unreadEpisodes(limit = 5)
    assertEquals(mapOf("limit" to "5", "unread" to "true", "media" to "true"), request().query)
  }

  @Test
  fun submitsEachKindOfChange() = runBlocking {
    for ((change, path, body) in
        listOf(
            Triple(Change.Read(1, true), "/api/v1/items/1/read", """{"value":true}"""),
            Triple(Change.Starred(2, false), "/api/v1/items/2/starred", """{"value":false}"""),
            Triple(Change.Position(3, 90), "/api/v1/items/3/position", """{"position":90}"""),
            Triple(Change.Queue(listOf(3, 1)), "/api/v1/queue", """{"ids":[3,1]}"""),
        )) {
      answer("""{"items":[]}""")
      api.submit(change)
      val request = request()
      assertEquals("PUT $path", "${request.method} ${request.url.encodedPath}")
      assertEquals(body, request.body?.utf8())
    }
  }

  @Test
  fun marksAListRead() = runBlocking {
    answer("""{"updated":4}""")
    assertEquals(4, api.markRead(MarkRead(Source.Tagged("tech"), media = true)))
    val request = request()
    assertEquals("/api/v1/items/read-all", request.url.encodedPath)
    assertEquals(
        Json.parseToJsonElement("""{"tag":"tech","unread":true,"media":true}""").jsonObject,
        Json.parseToJsonElement(request.body!!.utf8()).jsonObject,
    )
  }

  @Test
  fun turnsStatusesIntoErrors() {
    for ((code, retry) in
        listOf(401 to true, 403 to false, 404 to false, 500 to false, 502 to true)) {
      answer(code = code)
      val error = error { api.feeds() }!!
      assertTrue("$code", error is ApiException)
      assertEquals("$code", retry, error.isWorthRetrying())
      assertEquals("$code", false, error.isOffline())
    }
    server.close()
    assertTrue(error { api.feeds() }!!.isOffline())
  }

  @Test
  fun tellsTheServersReason() {
    answer("""{"error":"pairing is turned off on this server"}""", code = 403)
    val error = error { api.pairStart("phone") }
    assertTrue(error is ApiException.Refused && error.code == 403)
    assertEquals("Pairing is turned off on this server.", error?.message)
  }

  @Test
  fun saysWhenAChangeWasMade() = runBlocking {
    val change = Change.Read(1, true)
    val outbox = Outbox().with(change, at = 700)
    answer()
    api.submit(change, outbox.time(change))
    assertEquals("""{"value":true,"at":700}""", request().body?.utf8())
    assertNull(outbox.without(change).time(change))
  }

  @Test
  fun hearsOfChanges() = runBlocking {
    answer(": hello\n\nevent: change\ndata: {}\n\n")
    assertEquals(1, api.events().toList().size)
    assertEquals("/api/v1/events", request().url.encodedPath)
    answer(code = 404)
    assertTrue(error { api.events().collect {} } is ApiException.NotFound)
  }

  @Test
  fun devicesAndFeedRequests() = runBlocking {
    answer("""[{"name":"my phone","user":"chris","created":0,"last_seen":5}]""")
    assertEquals(5L, api.devices().single().lastSeen)
    request()
    answer(code = 204)
    api.removeDevice("my phone/2?")
    val removed = request()
    assertEquals("DELETE", removed.method)
    assertEquals("/api/v1/devices/my%20phone%2F2%3F", removed.url.encodedPath)
    answer(FakePressbox.REQUEST)
    assertEquals("X Files", api.requestFeed("x.example").feeds.single().title)
    assertEquals("""{"url":"x.example"}""", request().body?.utf8())
    answer(code = 404)
    assertNull(api.changes("n1"))
    assertEquals(mapOf("since" to "n1"), request().query)
  }

  @Test
  fun whatAnItemDoesntHave() = runBlocking {
    answer(code = 404)
    assertTrue(api.chapters(7).isEmpty())
    answer(code = 404)
    assertNull(api.transcript(7))
    answer(code = 404)
    assertNull(api.queue())
  }
}
