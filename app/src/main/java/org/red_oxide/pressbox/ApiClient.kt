// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

package org.red_oxide.pressbox

import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody

sealed class ApiException(message: String) : Exception(message) {
  class NotConfigured : ApiException("Set the server address in Settings.")

  class InvalidServer : ApiException("The server address isn't a valid URL.")

  class Unauthorized :
      ApiException("The server rejected this device's token. Pair it again in Settings.")

  class Forbidden : ApiException("Only admins can approve devices for other users.")

  class NotFound : ApiException("Not found. The code may be wrong or expired.")

  /** Refused, with the server's own reason, as in "pairing is turned off on this server". */
  class Refused(val code: Int, reason: String) :
      ApiException(reason.replaceFirstChar { it.uppercase() }.trimEnd('.') + ".")

  class Status(val code: Int) : ApiException("The server returned HTTP $code.")
}

/** Talks to pressboxd's HTTP API. */
class ApiClient(private val server: String, private val token: String?) {
  companion object {
    val json = Json {
      ignoreUnknownKeys = true
      explicitNulls = false
    }

    /** Also what downloads are made from (see [DownloadWorker]). */
    val http: OkHttpClient =
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .build()

    /** For events: no limit on the whole call, and something arrives every 25 seconds. */
    private val listening: OkHttpClient =
        http.newBuilder().callTimeout(0, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()

    /** The server may have to fetch something first. */
    private val patient: OkHttpClient =
        http
            .newBuilder()
            .callTimeout(60, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()

    private val jsonType = "application/json".toMediaType()

    /** Whether an http address is on the local network or a tailnet. */
    fun isLocalHttp(server: String): Boolean {
      val url = server.trim().toHttpUrlOrNull() ?: return true
      if (url.scheme != "http") return true
      val host = url.host
      if (host == "localhost" || host.endsWith(".local") || host.endsWith(".ts.net")) return true
      val octets = host.split(".").mapNotNull { it.toIntOrNull() }
      if (octets.size != 4) return false
      val (a, b) = octets[0] to octets[1]
      return a == 10 ||
          a == 127 ||
          (a == 172 && b in 16..31) ||
          (a == 192 && b == 168) ||
          (a == 100 && b in 64..127)
    }
  }

  private fun url(path: String, query: List<Pair<String, String>> = emptyList()): HttpUrl {
    val base = server.trim()
    if (base.isEmpty()) throw ApiException.NotConfigured()
    val parsed = base.trimEnd('/').toHttpUrlOrNull() ?: throw ApiException.InvalidServer()
    val prefix = parsed.encodedPath.trimEnd('/')
    val builder = parsed.newBuilder().encodedPath(prefix + path)
    for ((name, value) in query) builder.addQueryParameter(name, value)
    return builder.build()
  }

  /** Where the server's copies of artwork are, before their id; `null` without a server. */
  val pictures: String?
    get() =
        try {
          url("/api/v1/images/").toString()
        } catch (_: ApiException) {
          null
        }

  private fun request(
      method: String,
      path: String,
      query: List<Pair<String, String>> = emptyList(),
      body: String? = null,
  ): Request {
    val requestBody: RequestBody? =
        when {
          body != null -> body.toRequestBody(jsonType)
          method == "POST" || method == "PUT" -> ByteArray(0).toRequestBody(null)
          else -> null
        }
    return Request.Builder()
        .url(url(path, query))
        .method(method, requestBody)
        .apply { if (!token.isNullOrEmpty()) header("Authorization", "Bearer $token") }
        .build()
  }

  /** Sends a request and returns the body and HTTP status. */
  private suspend fun raw(
      method: String,
      path: String,
      query: List<Pair<String, String>> = emptyList(),
      body: String? = null,
      client: OkHttpClient = http,
  ): Pair<String, Int> {
    val request = request(method, path, query, body)
    return withContext(Dispatchers.IO) {
      client.newCall(request).execute().use { response ->
        response.body.string() to response.code
      }
    }
  }

  private suspend fun send(
      method: String,
      path: String,
      query: List<Pair<String, String>> = emptyList(),
      body: String? = null,
      client: OkHttpClient = http,
  ): String {
    val (data, status) = raw(method, path, query, body, client)
    if (status !in 200..299) throw failure(status, data)
    return data
  }

  /** The exception for an answer that isn't a success. */
  private fun failure(status: Int, body: String): ApiException {
    val reason =
        try {
          decode<ErrorBody>(body).error
        } catch (_: Exception) {
          ""
        }
    return when {
      status == 401 -> ApiException.Unauthorized()
      status == 404 -> ApiException.NotFound()
      status in 400..499 && reason.isNotBlank() -> ApiException.Refused(status, reason)
      status == 403 -> ApiException.Forbidden()
      else -> ApiException.Status(status)
    }
  }

  private inline fun <reified T> decode(data: String): T =
      json.decodeFromString(serializer<T>(), data)

  private inline fun <reified T> encode(value: T): String =
      json.encodeToString(serializer<T>(), value)

  suspend fun feeds(): List<Feed> = decode(send("GET", "/api/v1/feeds"))

  /** A page of a list. [media]: only episodes (true), only the rest (false), or both. */
  suspend fun items(
      source: Source,
      unreadOnly: Boolean,
      search: String? = null,
      media: Boolean? = null,
      after: NextPage? = null,
      limit: Int = 100,
  ): ItemPage {
    val query = mutableListOf("limit" to limit.toString())
    when (source) {
      Source.All -> {}
      Source.Starred -> query += "starred" to "true"
      is Source.OfFeed -> query += "feed" to source.id
      is Source.Tagged -> query += "tag" to source.tag
    }
    if (!search.isNullOrEmpty()) {
      query += "q" to search
    } else if (unreadOnly && source != Source.Starred) {
      query += "unread" to "true"
    }
    if (media != null) query += "media" to media.toString()
    when (after) {
      is NextPage.Cursor -> query += "cursor" to after.cursor
      is NextPage.Offset -> query += "offset" to after.offset.toString()
      null -> {}
    }
    return decode(send("GET", "/api/v1/items", query))
  }

  /** The newest unread episodes (items with media), newest first. */
  suspend fun unreadEpisodes(limit: Int): List<Item> =
      items(Source.All, unreadOnly = true, media = true, limit = limit).items

  suspend fun item(id: Long): Item = decode(send("GET", "/api/v1/items/$id"))

  // `at` is when the change was made, in Unix seconds, if that was a while ago: the server then
  // leaves anything newer from another device alone.

  suspend fun setRead(id: Long, value: Boolean, at: Long? = null) {
    send("PUT", "/api/v1/items/$id/read", body = encode(Flag(value, at)))
  }

  suspend fun setStarred(id: Long, value: Boolean, at: Long? = null) {
    send("PUT", "/api/v1/items/$id/starred", body = encode(Flag(value, at)))
  }

  /** Saves where playback of an item's media stopped, in seconds. */
  suspend fun setPosition(id: Long, position: Int, at: Long? = null) {
    send("PUT", "/api/v1/items/$id/position", body = encode(Position(position, at)))
  }

  /** An item's chapters; none if it has no chapters file. */
  suspend fun chapters(id: Long): List<Chapter> =
      try {
        decode<Chapters>(send("GET", "/api/v1/items/$id/chapters")).chapters
      } catch (_: ApiException.NotFound) {
        emptyList()
      }

  /** An item's transcript; `null` if it has none. */
  suspend fun transcript(id: Long): Transcript? =
      try {
        decode<Transcript>(send("GET", "/api/v1/items/$id/transcript"))
      } catch (_: ApiException.NotFound) {
        null
      }

  /** The Up Next queue, in order; `null` from a server without one. */
  suspend fun queue(): List<Item>? =
      try {
        decode<Queue>(send("GET", "/api/v1/queue")).items
      } catch (_: ApiException.NotFound) {
        null
      }

  /** Replaces the Up Next queue with [ids], in order; returns what the server kept. */
  suspend fun setQueue(ids: List<Long>, at: Long? = null): List<Item> =
      decode<Queue>(send("PUT", "/api/v1/queue", body = encode(QueueOrder(ids, at)))).items

  /** Marks every unread item a list shows read, in one request however many pages it has. */
  suspend fun markRead(list: MarkRead): Int =
      decode<Updated>(send("POST", "/api/v1/items/read-all", body = encode(list))).updated

  /** Sends a change, made at [at] (Unix seconds) if not just now. */
  suspend fun submit(change: Change, at: Long? = null) {
    when (change) {
      is Change.Read -> setRead(change.id, change.value, at)
      is Change.Starred -> setStarred(change.id, change.value, at)
      is Change.Position -> setPosition(change.id, change.seconds, at)
      is Change.Queue -> setQueue(change.ids, at)
      is Change.MarkAll -> markRead(change.list)
    }
  }

  /**
   * What changed since [since], the `next` of an earlier answer; without it, only where to start
   * from. `null` from servers before 26.1.
   */
  suspend fun changes(since: String?): Changes? =
      try {
        decode<Changes>(send("GET", "/api/v1/changes", listOfNotNull(since?.let { "since" to it })))
      } catch (_: ApiException.NotFound) {
        null
      }

  /**
   * Something each time the server says something changed, for as long as the connection lasts.
   * Fails with [ApiException.NotFound] on servers before 26.1.
   */
  fun events(): Flow<Unit> =
      callbackFlow {
            val call = listening.newCall(request("GET", "/api/v1/events"))
            launch(Dispatchers.IO) {
              try {
                call.execute().use { response ->
                  if (response.code != 200) throw failure(response.code, "")
                  val lines = response.body.source()
                  while (true) {
                    val line = lines.readUtf8Line() ?: break
                    // Each event has one line of data. What it says is of no use here: the changes
                    // themselves are asked for.
                    if (line.startsWith("data:")) trySend(Unit)
                  }
                }
                close()
              } catch (e: Exception) {
                close(e)
              }
            }
            awaitClose { call.cancel() }
          }
          .buffer(Channel.CONFLATED)

  // Devices

  /**
   * The devices signed in: everyone's for an admin. Fails with [ApiException.NotFound] on servers
   * before 26.1, as [feedRequests] does.
   */
  suspend fun devices(): List<Device> = decode(send("GET", "/api/v1/devices"))

  /** Signs another device out. */
  suspend fun removeDevice(name: String) {
    send("DELETE", "/api/v1/devices/${pathSegment(name)}")
  }

  /** Signs this device out: its token stops working. */
  suspend fun signOut() {
    send("DELETE", "/api/v1/me")
  }

  // Feed requests

  /** The feeds asked for and not followed yet: everyone's for an admin. */
  suspend fun feedRequests(): List<FeedRequest> = decode(send("GET", "/api/v1/feed-requests"))

  /** Asks for the feeds at [address], a feed's or its site's, which the server looks for first. */
  suspend fun requestFeed(address: String): FeedRequest =
      decode(
          send(
              "POST",
              "/api/v1/feed-requests",
              body = encode(NewFeedRequest(address)),
              client = patient,
          )
      )

  suspend fun removeFeedRequest(id: Long) {
    send("DELETE", "/api/v1/feed-requests/$id")
  }

  suspend fun refresh() {
    send("POST", "/api/v1/refresh")
  }

  // Pairing

  /** Asks the server to pair this device; show the returned code to the user. */
  suspend fun pairStart(name: String): PairStart =
      decode(send("POST", "/api/v1/pair", body = encode(PairRequest(name))))

  /**
   * The token once approved, `null` while still waiting. Throws [ApiException.NotFound] if the
   * request was denied or expired.
   */
  suspend fun pairPoll(pollId: String): PairApproved? {
    val (data, status) = raw("GET", "/api/v1/pair/${pathSegment(pollId)}")
    return when (status) {
      200 -> decode(data)
      202 -> null
      else -> throw failure(status, data)
    }
  }

  suspend fun version(): ServerVersion = decode(send("GET", "/api/v1/version"))

  suspend fun me(): Me = decode(send("GET", "/api/v1/me"))

  /** Approves a pairing code, for [user] if given (admins only). */
  suspend fun approve(code: String, user: String? = null): Approved {
    val cleanCode = code.trim().uppercase()
    val cleanUser = user?.trim()?.ifEmpty { null }
    return decode(
        send(
            "POST",
            "/api/v1/pairings/${pathSegment(cleanCode)}/approve",
            body = encode(ApproveRequest(cleanUser)),
        )
    )
  }

  private fun pathSegment(value: String): String =
      HttpUrl.Builder()
          .scheme("http")
          .host("x")
          .addPathSegment(value)
          .build()
          .encodedPathSegments
          .first()
}

/**
 * Errors that mean "no connection": show cached data instead of an error. A TLS failure is the
 * server's problem, not the network's.
 */
fun Throwable.isOffline(): Boolean = this is IOException && this !is SSLException

/**
 * The server never took the change that was sent: it couldn't be reached, is down or busy, or wants
 * this device to sign in again. Sending it later may work, as it won't for one the server looked at
 * and refused.
 */
fun Throwable.isWorthRetrying(): Boolean =
    when (this) {
      is IOException,
      is ApiException.Unauthorized,
      is ApiException.NotConfigured,
      is ApiException.InvalidServer -> true
      is ApiException.Status -> code == 408 || code == 429 || code >= 500
      is ApiException.Refused -> code == 408 || code == 429
      else -> false
    }
