// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

package org.red_oxide.pressbox

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.Request

/** Which file of an episode [Downloads] saves, and what it is called. */
object DownloadFiles {
  /**
   * The enclosure to save: the audio (or the video), not a stream (HLS), which can't be saved as
   * one file.
   */
  fun enclosure(item: Item, video: Boolean): Enclosure? {
    val files = item.media?.enclosures.orEmpty().filter { !isStream(it) }
    if (video) return files.firstOrNull { it.isVideo }
    return files.firstOrNull { !it.isVideo } ?: files.firstOrNull { it.isVideo }
  }

  private fun isStream(enclosure: Enclosure): Boolean =
      enclosure.mime?.lowercase()?.contains("mpegurl") == true ||
          enclosure.url.lowercase().contains(".m3u8")

  fun extension(enclosure: Enclosure): String {
    val name = enclosure.url.substringBefore('?').substringBefore('#').substringAfterLast('/')
    val ext = name.substringAfterLast('.', "").lowercase()
    if (ext.length in 1..4 && ext.all { it in 'a'..'z' || it in '0'..'9' }) return ext
    return when (enclosure.mime?.lowercase()) {
      "audio/mp4",
      "audio/x-m4a",
      "audio/aac" -> "m4a"
      "video/mp4" -> "mp4"
      "video/quicktime" -> "mov"
      "audio/ogg",
      "audio/opus" -> "ogg"
      "audio/wav",
      "audio/x-wav" -> "wav"
      else -> if (enclosure.isVideo) "mp4" else "mp3"
    }
  }
}

/** An episode saved on the device. */
@Serializable
data class Download(
    val id: Long,
    val video: Boolean,
    /** Its name in [Downloads.folder]. */
    val file: String,
    /** Downloaded because it was among the newest unread, not asked for. */
    val automatic: Boolean,
    val bytes: Long,
)

/** A download asked for and not finished yet. */
@Serializable
data class DownloadTask(
    val id: Long,
    val url: String,
    val video: Boolean,
    val automatic: Boolean,
    val extension: String,
) {
  val file: String
    get() = "$id-${if (video) "video" else "audio"}.$extension"
}

@Serializable
data class DownloadIndex(
    val saved: List<Download> = emptyList(),
    val tasks: List<DownloadTask> = emptyList(),
)

/** What [Downloads] knows of an episode. */
sealed interface DownloadState {
  data object None : DownloadState

  /** [fraction] is 0 to 1; 0 while waiting for the network. */
  data class Downloading(val fraction: Float) : DownloadState

  data class Saved(val download: Download) : DownloadState

  data class Failed(val message: String) : DownloadState
}

/**
 * Episodes saved on the device, to play without a connection.
 *
 * Each download is a WorkManager job ([DownloadWorker]), so it carries on (and finishes) with the
 * app closed, and waits for the network chosen in Settings. Audio is downloaded unless video is
 * asked for. With [automatic] on, each refresh downloads the newest unread episodes. Cleanup: a
 * download goes once its episode is read (finished here or anywhere else), and an automatic one
 * also once it is no longer among the newest unread.
 *
 * Used from the main thread.
 */
class Downloads(private val context: Context, private val scope: CoroutineScope) {
  private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

  /** Saved episodes, by item id. */
  var saved by mutableStateOf(mapOf<Long, Download>())
    private set

  /** Downloads under way, by item id. */
  private var tasks: Map<Long, DownloadTask> = emptyMap()

  /** How far each download under way has got, 0 to 1. */
  var progress by mutableStateOf(mapOf<Long, Float>())
    private set

  /** Downloads that failed, and why. */
  private var failures by mutableStateOf(mapOf<Long, String>())

  /** Download the newest unread episodes after each refresh. */
  var automatic by mutableStateOf(prefs.getBoolean("downloadAutomatically", true))
    private set

  /** Download over cellular (and other metered networks) as well as Wi-Fi. */
  var cellular by mutableStateOf(prefs.getBoolean("downloadOverCellular", false))
    private set

  val folder: File
    get() = folder(context)

  init {
    val index =
        try {
          ApiClient.json.decodeFromString(
              DownloadIndex.serializer(),
              indexFile(context).readText(),
          )
        } catch (_: Exception) {
          DownloadIndex()
        }
    // Drop entries whose file is gone.
    saved = index.saved.filter { File(folder, it.file).exists() }.associateBy { it.id }
    tasks = index.tasks.associateBy { it.id }
    progress = tasks.mapValues { 0f }
    // WorkManager still has these, unless the app was force stopped in between.
    for (task in tasks.values) enqueue(task, ExistingWorkPolicy.KEEP)
  }

  fun updateAutomatic(value: Boolean) {
    automatic = value
    prefs.edit { putBoolean("downloadAutomatically", value) }
  }

  /** Changes the network to use, also for the downloads already waiting. */
  fun updateCellular(value: Boolean) {
    cellular = value
    prefs.edit { putBoolean("downloadOverCellular", value) }
    for (task in tasks.values) enqueue(task, ExistingWorkPolicy.REPLACE)
  }

  fun state(id: Long): DownloadState {
    progress[id]?.let {
      return DownloadState.Downloading(it)
    }
    saved[id]?.let {
      return DownloadState.Saved(it)
    }
    failures[id]?.let {
      return DownloadState.Failed(it)
    }
    return DownloadState.None
  }

  /**
   * The saved file to play: for audio any download of the episode (a video file plays its sound
   * too), for video only a video one.
   */
  fun file(id: Long, video: Boolean): File? =
      saved[id]?.takeIf { !video || it.video }?.let { File(folder, it.file) }

  val bytesUsed: Long
    get() = saved.values.sumOf { it.bytes }

  /**
   * Saves an episode's audio, or its video. A download already saved or under way is left alone,
   * unless this asks for video and that is audio.
   */
  fun download(item: Item, video: Boolean = false, automatic: Boolean = false) {
    val enclosure = DownloadFiles.enclosure(item, video) ?: return
    saved[item.id]?.let { if (it.video || !video) return }
    tasks[item.id]?.let {
      if (it.video || !video) return
      partial(it).delete()
    }
    val task =
        DownloadTask(
            id = item.id,
            url = enclosure.url,
            video = video,
            automatic = automatic && item.id !in saved,
            extension = DownloadFiles.extension(enclosure),
        )
    tasks = tasks + (item.id to task)
    progress = progress + (item.id to 0f)
    failures = failures - item.id
    saveIndex()
    enqueue(task, ExistingWorkPolicy.REPLACE)
  }

  private fun enqueue(task: DownloadTask, policy: ExistingWorkPolicy) {
    val network = if (cellular) NetworkType.CONNECTED else NetworkType.UNMETERED
    val request =
        OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(workDataOf(DownloadWorker.ID to task.id))
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(network)
                    .setRequiresStorageNotLow(true)
                    .build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
    WorkManager.getInstance(context).enqueueUniqueWork(workName(task.id), policy, request)
  }

  /** Cancels or deletes an episode's download. */
  fun remove(id: Long) {
    if (id !in tasks && id !in saved && id !in failures) return
    val task = tasks[id]
    if (task != null) {
      WorkManager.getInstance(context).cancelUniqueWork(workName(id))
      partial(task).delete()
    }
    saved[id]?.let { File(folder, it.file).delete() }
    tasks = tasks - id
    progress = progress - id
    failures = failures - id
    saved = saved - id
    saveIndex()
  }

  fun removeAll() {
    for (id in saved.keys + tasks.keys + failures.keys) remove(id)
  }

  /**
   * After a refresh: downloads the newest unread episodes (if [automatic]), and removes downloads
   * that are done with, except the one playing ([playing]). [unread] is the newest unread episodes,
   * newest first.
   */
  suspend fun sync(unread: List<Item>, playing: Long?, api: ApiClient) {
    val wanted =
        unread.filter { DownloadFiles.enclosure(it, video = false) != null }.take(AUTOMATIC)
    val wantedIds = wanted.map { it.id }.toSet()
    val unreadIds = unread.map { it.id }.toSet()
    // Automatic downloads no longer among the newest unread.
    for (task in tasks.values) if (task.automatic && task.id !in wantedIds) remove(task.id)
    for (download in saved.values) {
      if (download.id == playing) continue
      if (download.automatic) {
        if (download.id !in wantedIds) remove(download.id)
      } else if (download.id !in unreadIds) {
        // One asked for: gone once read, here or anywhere else.
        try {
          if (api.item(download.id).read) remove(download.id)
        } catch (e: CancellationException) {
          throw e
        } catch (_: ApiException.NotFound) {
          remove(download.id)
        } catch (_: Exception) {
          // Offline: check again next time.
        }
      }
    }
    if (automatic) for (item in wanted) download(item, automatic = true)
  }

  // From DownloadWorker

  fun task(id: Long): DownloadTask? = tasks[id]

  /** Where a download is written until it is complete. */
  fun partial(task: DownloadTask): File = File(folder, task.file + ".part")

  fun wrote(task: DownloadTask, fraction: Float) {
    if (tasks[task.id] == task) progress = progress + (task.id to fraction)
  }

  /** The whole file is at [partial]: keeps it, unless the download was cancelled meanwhile. */
  fun finished(task: DownloadTask) {
    val partial = partial(task)
    if (tasks[task.id] != task) {
      partial.delete()
      return
    }
    val file = File(folder, task.file)
    val bytes = partial.length()
    if (!partial.renameTo(file)) {
      failed(task, "The file couldn't be saved.")
      return
    }
    // Video replacing audio.
    saved[task.id]?.let { if (it.file != task.file) File(folder, it.file).delete() }
    saved = saved + (task.id to Download(task.id, task.video, task.file, task.automatic, bytes))
    tasks = tasks - task.id
    progress = progress - task.id
    saveIndex()
  }

  fun failed(task: DownloadTask, message: String) {
    partial(task).delete()
    if (tasks[task.id] != task) return
    tasks = tasks - task.id
    progress = progress - task.id
    failures = failures + (task.id to message)
    saveIndex()
  }

  private fun saveIndex() {
    val index = DownloadIndex(saved.values.toList(), tasks.values.toList())
    Cache.write(indexFile(context), scope) {
      ApiClient.json.encodeToString(DownloadIndex.serializer(), index)
    }
  }

  companion object {
    /** How many of the newest unread episodes are downloaded automatically. */
    const val AUTOMATIC = 10

    private fun workName(id: Long) = "download-$id"

    /** In the app's own files, which are kept out of backups. */
    private fun folder(context: Context) = File(context.filesDir, "episodes").apply { mkdirs() }

    private fun indexFile(context: Context) = File(context.filesDir, "pressbox-downloads.json")
  }
}

/**
 * Downloads one episode. Android stops a job after ten minutes, or when the network it needs goes;
 * it then runs again, and carries on from what it had if the server allows that.
 */
class DownloadWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    val (downloads, task) =
        withContext(Dispatchers.Main) {
          val downloads = applicationContext.store.downloads
          downloads to downloads.task(inputData.getLong(ID, 0))
        }
    // Cancelled.
    if (task == null) return Result.success()
    return try {
      slots.withPermit { fetch(downloads, task) }
      withContext(Dispatchers.Main) { downloads.finished(task) }
      Result.success()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      val passing =
          (e is IOException && e !is NoSpace) || (e is ApiException.Status && e.code >= 500)
      if (passing && runAttemptCount < ATTEMPTS) return Result.retry()
      withContext(Dispatchers.Main) {
        downloads.failed(task, e.message ?: "The download failed.")
      }
      Result.failure()
    }
  }

  private suspend fun fetch(downloads: Downloads, task: DownloadTask) =
      withContext(Dispatchers.IO) {
        val file = downloads.partial(task)
        val have = file.length()
        // The episode's own host, which must not get the pressbox token.
        val request =
            Request.Builder()
                .url(task.url)
                // Byte ranges are of the file as it is, not compressed.
                .header("Accept-Encoding", "identity")
                .apply { if (have > 0) header("Range", "bytes=$have-") }
                .build()
        client.newCall(request).execute().use { response ->
          if (response.code == 416) {
            // Nothing after what we have, or a file that has changed: start over.
            file.delete()
            throw IOException("The download has to start over.")
          }
          if (!response.isSuccessful) throw ApiException.Status(response.code)
          val resumed = response.code == 206
          val start = if (resumed) have else 0L
          val length = response.body.contentLength()
          val total = if (length > 0) start + length else -1L
          if (length > 0 && downloads.folder.usableSpace < length + SPARE) throw NoSpace()
          FileOutputStream(file, resumed).use { out ->
            val input = response.body.byteStream()
            val buffer = ByteArray(64 * 1024)
            var written = start
            var shown = -1
            while (true) {
              currentCoroutineContext().ensureActive()
              val read = input.read(buffer)
              if (read < 0) break
              out.write(buffer, 0, read)
              written += read
              val percent = if (total > 0) (written * 100 / total).toInt() else 0
              if (percent != shown) {
                shown = percent
                withContext(Dispatchers.Main) { downloads.wrote(task, percent / 100f) }
              }
            }
            if (total > 0 && written < total) throw IOException("The connection was lost.")
          }
        }
      }

  private class NoSpace : IOException("There isn't enough free space.")

  companion object {
    const val ID = "id"
    private const val ATTEMPTS = 10
    /** Space to leave free, in bytes. */
    private const val SPARE = 100L * 1024 * 1024
    /** A few at a time. */
    private val slots = Semaphore(3)

    private val client by lazy {
      ApiClient.http
          .newBuilder()
          .callTimeout(0, TimeUnit.SECONDS)
          .readTimeout(60, TimeUnit.SECONDS)
          .build()
    }
  }
}
