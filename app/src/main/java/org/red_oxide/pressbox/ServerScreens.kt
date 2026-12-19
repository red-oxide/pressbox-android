// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

package org.red_oxide.pressbox

import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch

// What Settings opens about the server: the devices signed in, and the feeds asked for.

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ServerPage(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
  BackHandler(onBack = onBack)
  Scaffold(
      topBar = {
        TopAppBar(
            title = { Text(title) },
            navigationIcon = {
              IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
              }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = Theme.palette.background),
        )
      },
      containerColor = Theme.palette.background,
  ) { padding ->
    Column(
        Modifier.padding(padding)
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 24.dp)
    ) {
      content()
    }
  }
}

/** Runs a request, and returns what to say if it fails, or `null`. */
private suspend fun trying(what: String, request: suspend () -> Unit): String? =
    try {
      request()
      null
    } catch (e: CancellationException) {
      throw e
    } catch (_: ApiException.NotFound) {
      "The server is too old to $what. It needs pressbox 26.1.0."
    } catch (e: Exception) {
      e.message ?: e.toString()
    }

@Composable
private fun Note(text: String) {
  Text(
      text,
      style = MaterialTheme.typography.bodySmall,
      color = Theme.palette.mutedText,
      modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
  )
}

@Composable
private fun Problem(text: String?) {
  if (text != null) Text(text, color = Theme.palette.error, modifier = Modifier.padding(16.dp))
}

/** Two lines, and a button. */
@Composable
private fun Entry(title: String, detail: String, action: @Composable () -> Unit) {
  Row(
      Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(Modifier.weight(1f)) {
      Text(title)
      Text(
          detail,
          style = MaterialTheme.typography.bodySmall,
          color = Theme.palette.mutedText,
      )
    }
    Spacer(Modifier.width(8.dp))
    action()
  }
}

/** The devices signed in, to sign one out. */
@Composable
fun DevicesScreen(store: Store, onBack: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var devices by remember { mutableStateOf<List<Device>?>(null) }
  var problem by remember { mutableStateOf<String?>(null) }
  var removing by remember { mutableStateOf<Device?>(null) }
  LaunchedEffect(Unit) { problem = trying("list devices") { devices = store.devices() } }

  ServerPage("Signed-in devices", onBack) {
    // Whose it is only matters where there are others'.
    val others = devices.orEmpty().any { it.user != store.me?.user }
    for (device in devices.orEmpty()) {
      val used =
          device.lastSeen?.let {
            val day = DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR
            "last used ${DateUtils.formatDateTime(context, it * 1000, day)}"
          } ?: "never used"
      Entry(device.name, if (others) "${device.user}, $used" else used) {
        // This one signs out with Sign out, which clears the app too.
        if (device.name == store.me?.device) {
          Text(
              "This device",
              color = Theme.palette.mutedText,
              modifier = Modifier.padding(horizontal = 8.dp),
          )
        } else {
          TextButton(onClick = { removing = device }) {
            Text("Sign out", color = Theme.palette.error)
          }
        }
      }
    }
    Problem(problem)
    Note("Signing a device out makes the server forget it. It can pair again.")
  }

  removing?.let { device ->
    AlertDialog(
        onDismissRequest = { removing = null },
        title = { Text("Sign ${device.name} out?") },
        confirmButton = {
          TextButton(
              onClick = {
                removing = null
                scope.launch {
                  problem =
                      trying("sign devices out") {
                        store.removeDevice(device)
                        devices = devices?.minus(device)
                      }
                }
              }
          ) {
            Text("Sign out", color = Theme.palette.error)
          }
        },
        dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
    )
  }
}

/** Asks the server for a feed, and lists the ones asked for and not added yet. */
@Composable
fun FeedRequestsScreen(store: Store, onBack: () -> Unit) {
  val scope = rememberCoroutineScope()
  var address by rememberSaveable { mutableStateOf("") }
  var asking by remember { mutableStateOf(false) }
  var requests by remember { mutableStateOf(emptyList<FeedRequest>()) }
  var problem by remember { mutableStateOf<String?>(null) }
  LaunchedEffect(Unit) { problem = trying("ask for feeds") { requests = store.feedRequests() } }

  val ask: () -> Unit = {
    if (address.isNotBlank() && !asking) {
      asking = true
      scope.launch {
        problem =
            trying("ask for feeds") {
              val request = store.requestFeed(address.trim())
              requests = requests.filter { it.id != request.id } + request
              address = ""
            }
        asking = false
      }
    }
  }

  ServerPage("Ask for a feed", onBack) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      OutlinedTextField(
          value = address,
          onValueChange = { address = it },
          label = { Text("Feed or site") },
          placeholder = { Text("example.org") },
          singleLine = true,
          enabled = !asking,
          keyboardOptions =
              KeyboardOptions(
                  keyboardType = KeyboardType.Uri,
                  autoCorrectEnabled = false,
                  imeAction = ImeAction.Send,
              ),
          keyboardActions = KeyboardActions(onSend = { ask() }),
          modifier = Modifier.weight(1f),
      )
      Spacer(Modifier.width(8.dp))
      if (asking) CircularProgressIndicator(Modifier.size(32.dp))
      else FilledTonalButton(onClick = ask, enabled = address.isNotBlank()) { Text("Ask") }
    }
    Problem(problem)
    Note(
        "The address of a feed, or of a site that has one. Feeds are added on the server: " +
            "whoever runs it sees what you ask for."
    )
    for (request in requests) {
      Entry(
          request.feeds.joinToString { it.title ?: it.url },
          if (request.user == store.me?.user) request.url
          else "${request.url}, asked by ${request.user}",
      ) {
        TextButton(
            onClick = {
              scope.launch {
                problem =
                    trying("ask for feeds") {
                      store.removeFeedRequest(request)
                      requests = requests - request
                    }
              }
            }
        ) {
          Text("Take back")
        }
      }
    }
  }
}
