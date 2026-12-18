// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

package org.red_oxide.pressbox

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The unread count, Android's take on the iOS app's icon badge: a silent notification carrying the
 * count, which launchers show as a badge (a dot, or the number on launchers that show numbers).
 * [RefreshWorker] keeps it current while the app isn't open.
 */
object Unread {
  const val PREF = "notifyUnread"
  private const val CHANNEL = "unread"
  private const val NOTIFICATION = 1
  private const val WORK = "refresh"

  fun canNotify(context: Context): Boolean =
      ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
          PackageManager.PERMISSION_GRANTED

  /** Whether Android shows the count: the permission, and the app's and the channel's switches. */
  fun isShown(context: Context): Boolean {
    if (!canNotify(context)) return false
    val manager = NotificationManagerCompat.from(context)
    val channel = manager.getNotificationChannelCompat(CHANNEL)
    return manager.areNotificationsEnabled() &&
        channel?.importance != NotificationManager.IMPORTANCE_NONE
  }

  private fun ensureChannel(context: Context) {
    val channel =
        NotificationChannel(CHANNEL, "Unread count", NotificationManager.IMPORTANCE_LOW).apply {
          description = "How many items are unread, shown as a badge on the app icon."
          setShowBadge(true)
          enableVibration(false)
          setSound(null, null)
        }
    context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
  }

  /** Shows [count] unread, or removes the notification at zero. */
  // The permission is checked by canNotify, which lint can't see through.
  @SuppressLint("MissingPermission")
  fun show(context: Context, count: Int) {
    val manager = NotificationManagerCompat.from(context)
    if (count <= 0 || !canNotify(context)) {
      manager.cancel(NOTIFICATION)
      return
    }
    ensureChannel(context)
    val open =
        PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    val notification =
        NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (count == 1) "1 unread item" else "$count unread items")
            .setNumber(count)
            .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setContentIntent(open)
            .build()
    try {
      manager.notify(NOTIFICATION, notification)
    } catch (_: SecurityException) {
      // Permission withdrawn between the check and here.
    }
  }

  fun cancel(context: Context) {
    NotificationManagerCompat.from(context).cancel(NOTIFICATION)
  }

  /** Starts the periodic refresh, or stops it with no server to ask ([configured]). */
  fun schedule(context: Context, configured: Boolean) {
    val work = WorkManager.getInstance(context)
    if (!configured) {
      work.cancelUniqueWork(WORK)
      return
    }
    val request =
        PeriodicWorkRequestBuilder<RefreshWorker>(30, TimeUnit.MINUTES)
            .setConstraints(
                Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            )
            .build()
    work.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
  }
}

/**
 * The background refresh, about every half hour (Android decides exactly when): sends changes made
 * offline, and updates the unread count, the widgets and the downloads.
 */
class RefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    withContext(Dispatchers.Main) {
      val store = applicationContext.store
      if (store.isConfigured) store.reload(prefetch = false)
    }
    return Result.success()
  }
}
