// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

package org.red_oxide.pressbox

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage

// Tiles for the feed list and the item lists: a grid that fits as many columns
// as the width allows, three on a phone and more on a tablet.

object Tiles {
  val spacing = 12.dp
  val margin = 16.dp
  val shape = RoundedCornerShape(14.dp)

  /** At most this narrow, so three fit across a 360 dp phone with the margins and spacing. */
  val columns = GridCells.Adaptive(minSize = 96.dp)
}

/**
 * A square tile with its text on it: the [image] with the text over a shade at the bottom, or, with
 * no image (until it loads, or if it can't), an orange tile with a large [icon] over the text.
 */
@Composable
fun Tile(
    title: String,
    icon: ImageVector,
    image: String?,
    modifier: Modifier = Modifier,
    /** A line above the title: an item's feed and age. */
    detail: String? = null,
    /** The dot of an unread item, beside the detail. */
    unread: Boolean = false,
    /** A bolder title, for unread items. */
    emphasized: Boolean = true,
    /** The ring of the tile open beside this one. */
    selected: Boolean = false,
    corners: @Composable BoxScope.() -> Unit = {},
) {
  val palette = Theme.palette
  var loaded by remember(image) { mutableStateOf(false) }
  Box(
      Modifier.clip(Tiles.shape)
          .then(modifier)
          .aspectRatio(1f)
          .background(palette.tile)
          .then(if (selected) Modifier.border(3.dp, palette.accent, Tiles.shape) else Modifier)
  ) {
    if (!loaded) {
      Icon(
          icon,
          contentDescription = null,
          tint = Color.White,
          modifier = Modifier.align(Alignment.TopCenter).padding(top = 18.dp).size(34.dp),
      )
    }
    if (image != null) {
      AsyncImage(
          model = image,
          contentDescription = null,
          contentScale = ContentScale.Crop,
          onSuccess = { loaded = true },
          onError = { loaded = false },
          modifier = Modifier.fillMaxSize(),
      )
    }
    Column(
        Modifier.align(Alignment.BottomStart)
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    0f to Color.Transparent,
                    0.35f to Color.Black.copy(alpha = 0.55f),
                    1f to Color.Black.copy(alpha = 0.8f),
                )
            )
            // The lead-in of the shade, above the text.
            .padding(top = 16.dp)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      if (detail != null) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          if (unread) {
            Box(
                Modifier.size(7.dp)
                    .background(if (loaded) palette.accent else Color.White, CircleShape)
                    .semantics { contentDescription = "Unread" }
            )
          }
          Text(
              detail,
              style = MaterialTheme.typography.labelSmall,
              color = Color.White.copy(alpha = 0.85f),
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
          )
        }
      }
      Text(
          title,
          style = MaterialTheme.typography.labelLarge,
          fontWeight = if (emphasized) FontWeight.Bold else FontWeight.Medium,
          color = Color.White,
          maxLines = if (loaded) 3 else 2,
          overflow = TextOverflow.Ellipsis,
      )
    }
    corners()
  }
}

/** A count in the corner of a tile. */
@Composable
fun BoxScope.TileBadge(count: Int, description: String) {
  if (count <= 0) return
  Text(
      count.toString(),
      style = MaterialTheme.typography.labelMedium,
      fontWeight = FontWeight.Bold,
      color = Light.accent,
      modifier =
          Modifier.align(Alignment.TopEnd)
              .padding(6.dp)
              .background(Color.White, CircleShape)
              .padding(horizontal = 7.dp, vertical = 2.dp)
              .semantics { contentDescription = "$count $description" },
  )
}
