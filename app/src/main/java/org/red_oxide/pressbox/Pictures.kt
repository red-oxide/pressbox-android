// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

package org.red_oxide.pressbox

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.session.CacheBitmapLoader
import coil3.compose.AsyncImage
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import com.google.common.util.concurrent.MoreExecutors
import java.util.concurrent.Executors

/** Where to get a feed's or an episode's artwork. */
data class Picture(
    /** The server's copy, scaled down (pressbox 26.1 on). */
    val copy: String?,
    /** Where the feed has it. */
    val original: String?,
)

/**
 * A picture: the server's copy, which needs the token, or the original if the server has none or
 * can't get it. [onLoaded] says whether there is one to see.
 */
@Composable
fun PictureImage(
    store: Store,
    picture: Picture?,
    modifier: Modifier = Modifier,
    onLoaded: (Boolean) -> Unit = {},
) {
  var failed by remember(picture) { mutableStateOf(false) }
  val copy = picture?.copy?.takeUnless { failed }
  val url = copy ?: picture?.original ?: return
  val context = LocalContext.current
  val request =
      remember(url, copy, store.token) {
        ImageRequest.Builder(context)
            .data(url)
            .apply {
              if (copy != null) {
                httpHeaders(
                    NetworkHeaders.Builder().set("Authorization", "Bearer ${store.token}").build()
                )
              }
            }
            .build()
      }
  AsyncImage(
      model = request,
      contentDescription = null,
      contentScale = ContentScale.Crop,
      onSuccess = { onLoaded(true) },
      onError = {
        onLoaded(false)
        if (copy != null) failed = true
      },
      modifier = modifier,
  )
}

/** Loads artwork for the notification and the lock screen, with the token for the server's. */
@OptIn(UnstableApi::class)
fun artworkLoader(store: Store, context: Context): CacheBitmapLoader {
  val source: DataSource.Factory =
      ResolvingDataSource.Factory(DefaultDataSource.Factory(context)) { spec ->
        if (store.isServerPicture(spec.uri)) {
          spec.withAdditionalHeaders(mapOf("Authorization" to "Bearer ${store.token}"))
        } else {
          spec
        }
      }
  val executor = MoreExecutors.listeningDecorator(Executors.newSingleThreadExecutor())
  return CacheBitmapLoader(DataSourceBitmapLoader(executor, source))
}

private fun Store.isServerPicture(uri: Uri): Boolean =
    pictures?.let { uri.toString().startsWith(it) } == true
