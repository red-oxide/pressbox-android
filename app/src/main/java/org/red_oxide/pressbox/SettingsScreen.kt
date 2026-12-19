// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

package org.red_oxide.pressbox

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(store: Store) {
  val palette = Theme.palette
  var confirmForget by rememberSaveable { mutableStateOf(false) }
  var page by rememberSaveable { mutableStateOf<Page?>(null) }
  if (store.isConfigured) {
    when (page) {
      Page.Devices -> return DevicesScreen(store, onBack = { page = null })
      Page.Requests -> return FeedRequestsScreen(store, onBack = { page = null })
      null -> {}
    }
  }
  BackHandler(enabled = store.isConfigured) { store.showSettings = false }
  DisposableEffect(Unit) { onDispose { store.cancelPairing() } }
  LaunchedEffect(Unit) { store.checkConnection() }
  // Also back from Android's settings, where notifications may have been turned on.
  LifecycleResumeEffect(Unit) {
    store.checkNotifyAllowed()
    onPauseOrDispose {}
  }

  Scaffold(
      topBar = {
        TopAppBar(
            title = { Text("Settings") },
            actions = {
              TextButton(onClick = { store.showSettings = false }, enabled = store.isConfigured) {
                Text("Done")
              }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = palette.background),
        )
      },
      containerColor = palette.background,
  ) { padding ->
    Column(
        Modifier.padding(padding)
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 24.dp)
    ) {
      if (store.isConfigured) {
        Section("Server") {
          ConnectionStatus(store)
          Labeled("Address", store.server)
          store.serverVersion?.let { Labeled("Version", "pressboxd ${it.version}") }
          store.me?.let { me ->
            Labeled("Signed in as", if (me.admin) "${me.user} (admin)" else me.user)
            me.device?.let { Labeled("This device", it) }
          }
        }
        Section {
          Opens("Signed-in devices") { page = Page.Devices }
          Opens("Ask for a feed") { page = Page.Requests }
        }
        ApproveSection(store)
        Toggles(store)
        PlaybackSection(store.playback)
        DownloadsSection(store.downloads)
        Section(
            footer =
                "Removes this device from the server, and what is saved here. If the server can't " +
                    "be reached, sign this device out from another one."
        ) {
          OutlinedButton(
              onClick = { confirmForget = true },
              modifier = Modifier.padding(horizontal = 16.dp),
          ) {
            Text("Sign out", color = palette.error)
          }
        }
      } else {
        PairSection(store)
      }
      store.errorMessage?.let {
        Text(it, color = palette.error, modifier = Modifier.padding(16.dp))
      }
      AboutSection()
    }
  }

  if (confirmForget) {
    AlertDialog(
        onDismissRequest = { confirmForget = false },
        title = { Text("Sign out of this server?") },
        confirmButton = {
          TextButton(
              onClick = {
                confirmForget = false
                store.signOut()
              }
          ) {
            Text("Sign out", color = palette.error)
          }
        },
        dismissButton = { TextButton(onClick = { confirmForget = false }) { Text("Cancel") } },
    )
  }
}

/** What Settings opens about the server. */
private enum class Page {
  Devices,
  Requests,
}

/** A row that opens a page. */
@Composable
private fun Opens(label: String, onClick: () -> Unit) {
  Row(
      Modifier.fillMaxWidth()
          .clickable(role = Role.Button, onClick = onClick)
          .heightIn(min = 48.dp)
          .padding(horizontal = 16.dp, vertical = 12.dp),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(label, modifier = Modifier.weight(1f))
    Icon(
        Icons.AutoMirrored.Outlined.KeyboardArrowRight,
        contentDescription = null,
        tint = Theme.palette.mutedText,
    )
  }
}

@Composable
private fun Section(
    title: String? = null,
    footer: String? = null,
    content: @Composable () -> Unit,
) {
  Column(Modifier.fillMaxWidth().padding(top = 20.dp)) {
    if (title != null) {
      Text(
          title,
          style = MaterialTheme.typography.titleSmall,
          color = MaterialTheme.colorScheme.primary,
          modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
      )
    }
    content()
    if (footer != null) {
      Text(
          footer,
          style = MaterialTheme.typography.bodySmall,
          color = Theme.palette.mutedText,
          modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
      )
    }
  }
}

@Composable
private fun Labeled(label: String, value: String) {
  Row(
      Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    Text(label)
    Spacer(Modifier.width(16.dp))
    SelectionContainer { Text(value, color = Theme.palette.mutedText) }
  }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
  Row(
      Modifier.fillMaxWidth()
          .clickable { onChange(!checked) }
          .padding(horizontal = 16.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(label, modifier = Modifier.weight(1f))
    Switch(checked = checked, onCheckedChange = onChange)
  }
}

@Composable
private fun Toggles(store: Store) {
  val context = LocalContext.current
  val askNotifications =
      rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) store.updateNotifyUnread(true)
        else store.errorMessage = "Allow notifications for pressbox in the system settings."
      }
  Section(
      footer =
          "Scrolled past means off the top of the list while you scroll. The unread count is a " +
              "silent notification, which your launcher shows as a badge; it is updated in the " +
              "background from time to time, and Android decides how often."
  ) {
    ToggleRow("Require unlock", store.lockEnabled) { store.updateLockEnabled(it) }
    ToggleRow("Mark as read when scrolled past", store.markReadOnScroll) {
      store.updateMarkReadOnScroll(it)
    }
    ToggleRow("Unread count on app icon", store.notifyUnread) { enabled ->
      if (
          enabled &&
              !Unread.canNotify(context) &&
              Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
      ) {
        askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
      } else {
        store.updateNotifyUnread(enabled)
      }
    }
    if (store.notifyUnread && !store.notifyAllowed) {
      // On here but off in Android's settings, so it doesn't show: say so, with the way there.
      Column(Modifier.padding(horizontal = 16.dp)) {
        Text(
            "Notifications are off for pressbox in Android's settings, so the count doesn't show.",
            color = Theme.palette.error,
        )
        TextButton(
            onClick = {
              context.startActivity(
                  Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                      .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
              )
            }
        ) {
          Text("Turn on notifications in settings")
        }
      }
    }
  }
}

/**
 * Whether the server can be reached: connected, offline (with changes waiting to sync), or a
 * problem such as a rejected token; and when it last answered. Check now asks it again.
 */
@Composable
private fun ConnectionStatus(store: Store) {
  val palette = Theme.palette
  val scope = rememberCoroutineScope()
  var checking by remember { mutableStateOf(false) }
  // Keeps "5 minutes ago" true.
  var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
  LaunchedEffect(store.lastContact) {
    while (true) {
      now = System.currentTimeMillis()
      delay(10_000)
    }
  }
  val contact =
      store.lastContact?.let {
        if (now - it < DateUtils.MINUTE_IN_MILLIS) "just now"
        else DateUtils.getRelativeTimeSpanString(it, now, DateUtils.MINUTE_IN_MILLIS).toString()
      }
  val waiting = store.outbox.changes.size
  val problem = store.serverProblem
  val (color, title, detail) =
      when {
        store.isOffline ->
            Triple(
                palette.star,
                "Offline",
                listOfNotNull(
                        if (contact != null) "Last reached $contact."
                        else if (waiting == 0) "Not reached since pressbox opened." else null,
                        when (waiting) {
                          0 -> null
                          1 -> "1 change waiting to sync."
                          else -> "$waiting changes waiting to sync."
                        },
                    )
                    .joinToString(" "),
            )
        problem != null -> Triple(palette.error, "Can't use the server", problem)
        contact != null -> Triple(palette.read, "Connected", "Last answered $contact.")
        else -> Triple(palette.mutedText, "Checking…", null)
      }
  Row(
      Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(Modifier.size(10.dp).background(color, CircleShape))
    Spacer(Modifier.width(10.dp))
    Column(Modifier.weight(1f)) {
      Text(title)
      if (detail != null) {
        Text(detail, style = MaterialTheme.typography.bodySmall, color = palette.mutedText)
      }
    }
    TextButton(
        onClick = {
          scope.launch {
            checking = true
            store.checkConnection()
            checking = false
          }
        },
        enabled = !checking && !store.isLoading,
    ) {
      Text("Check now")
    }
  }
}

/** A setting with a few values, chosen from a menu. */
@Composable
private fun <T> Choice(
    label: String,
    value: T,
    choices: List<T>,
    name: (T) -> String,
    onChange: (T) -> Unit,
) {
  var expanded by remember { mutableStateOf(false) }
  Row(
      Modifier.fillMaxWidth()
          .clickable(role = Role.DropdownList) { expanded = true }
          .heightIn(min = 48.dp)
          .padding(horizontal = 16.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(label, modifier = Modifier.weight(1f))
    Box {
      Text(name(value), color = MaterialTheme.colorScheme.primary)
      DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
        for (choice in choices) {
          DropdownMenuItem(
              text = { Text(name(choice)) },
              leadingIcon = { RadioButton(selected = choice == value, onClick = null) },
              onClick = {
                expanded = false
                onChange(choice)
              },
          )
        }
      }
    }
  }
}

/** How far the skip buttons jump, and the speed for podcasts without their own. */
@Composable
private fun PlaybackSection(playback: Playback) {
  Section(
      "Podcasts",
      footer =
          "Speed is for podcasts you haven't given their own: change the speed in the player and " +
              "that podcast keeps it.",
  ) {
    val seconds = { value: Int -> "$value seconds" }
    Choice("Skip back", playback.skipBack, Playback.SKIP_CHOICES, seconds) {
      playback.updateSkipBack(it)
    }
    Choice("Skip forward", playback.skipForward, Playback.SKIP_CHOICES, seconds) {
      playback.updateSkipForward(it)
    }
    Choice("Speed", playback.defaultSpeed, playbackSpeeds.sorted(), ::speedLabel) {
      playback.updateDefaultSpeed(it)
    }
  }
}

/**
 * Episodes saved to play offline: automatic downloads, the network they use, and the space they
 * take.
 */
@Composable
private fun DownloadsSection(downloads: Downloads) {
  val context = LocalContext.current
  val count = downloads.saved.size
  Section(
      "Downloads",
      footer =
          "The audio of the ${Downloads.AUTOMATIC} newest unread episodes is downloaded as they " +
              "come in; download video, or any other episode, from its page. Downloads are " +
              "removed once an episode is finished or read, and automatic ones once they're no " +
              "longer among the newest unread.",
  ) {
    ToggleRow("Download new episodes", downloads.automatic) { downloads.updateAutomatic(it) }
    Choice(
        "Download over",
        downloads.cellular,
        listOf(false, true),
        { if (it) "Wi-Fi and cellular" else "Wi-Fi only" },
    ) {
      downloads.updateCellular(it)
    }
    val size = Formatter.formatShortFileSize(context, downloads.bytesUsed)
    Labeled(
        "Saved",
        when (count) {
          0 -> "None"
          1 -> "1 episode, $size"
          else -> "$count episodes, $size"
        },
    )
    OutlinedButton(
        onClick = { downloads.removeAll() },
        enabled = count > 0 || downloads.progress.isNotEmpty(),
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
      Text("Remove all downloads")
    }
  }
}

private const val REPOSITORY = "https://github.com/red-oxide/pressbox-android"

/** The app's version and build, and where it comes from. */
@Composable
private fun AboutSection() {
  val context = LocalContext.current
  val uris = LocalUriHandler.current
  val version = remember {
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    "${info.versionName} (${info.longVersionCode})"
  }
  Section(
      "About",
      footer = "pressbox is free software, under the GNU General Public License v3.0.",
  ) {
    Labeled("Version", version)
    for ((label, url) in
        listOf(
            "Source code" to REPOSITORY,
            "Changelog" to "$REPOSITORY/blob/master/CHANGELOG.md",
            "License" to "$REPOSITORY/blob/master/LICENSES/GPL-3.0-only.txt",
            "red-oxide.org" to "https://red-oxide.org",
        )) {
      Text(
          label,
          color = MaterialTheme.colorScheme.primary,
          modifier =
              Modifier.fillMaxWidth()
                  .clickable(role = Role.Button) { uris.openUri(url) }
                  .padding(horizontal = 16.dp, vertical = 12.dp),
      )
    }
  }
}

@Composable
private fun PairSection(store: Store) {
  val palette = Theme.palette
  val context = LocalContext.current
  var server by rememberSaveable { mutableStateOf(store.server) }
  var deviceName by rememberSaveable {
    mutableStateOf(
        Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
            ?: Build.MODEL
    )
  }
  var manualToken by rememberSaveable { mutableStateOf("") }
  var showToken by rememberSaveable { mutableStateOf(false) }

  Section(
      "Connect to pressbox",
      footer =
          if (!ApiClient.isLocalHttp(server))
              "This is plain http to an address that isn't on your network: the token and your " +
                  "feeds would travel unencrypted. Use https, for example with tailscale serve."
          else "Plain http is fine on your local network or tailnet; use https otherwise.",
  ) {
    OutlinedTextField(
        value = server,
        onValueChange = { server = it },
        label = { Text("Server") },
        placeholder = { Text("https://rss.example.org") },
        singleLine = true,
        keyboardOptions =
            KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    )
    OutlinedTextField(
        value = deviceName,
        onValueChange = { deviceName = it },
        label = { Text("Device name") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    )
  }
  Section {
    Column(Modifier.padding(horizontal = 16.dp)) {
      val code = store.pairCode
      if (code != null) {
        SelectionContainer {
          Text(
              code,
              fontSize = 40.sp,
              fontWeight = FontWeight.Bold,
              fontFamily = FontFamily.Monospace,
          )
        }
        Text(
            "Approve it on the server with `pressboxctl approve $code`, or from another paired " +
                "device.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.size(8.dp))
        OutlinedButton(onClick = { store.cancelPairing() }) { Text("Cancel") }
      } else {
        Button(
            onClick = { store.startPairing(server, deviceName) },
            enabled = server.isNotBlank(),
        ) {
          Text("Pair this device")
        }
      }
      store.pairStatus?.let {
        Text(it, color = palette.mutedText, modifier = Modifier.padding(top = 8.dp))
      }
    }
  }
  Section {
    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
    Row(
        Modifier.fillMaxWidth()
            .clickable { showToken = !showToken }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      Text("Use a token instead", modifier = Modifier.weight(1f))
      Icon(
          if (showToken) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
          contentDescription = null,
      )
    }
    if (showToken) {
      OutlinedTextField(
          value = manualToken,
          onValueChange = { manualToken = it },
          label = { Text("Token from pressboxctl add-device") },
          singleLine = true,
          visualTransformation = PasswordVisualTransformation(),
          keyboardOptions =
              KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
          modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
      )
      FilledTonalButton(
          onClick = { store.useToken(server, manualToken) },
          enabled = manualToken.isNotBlank() && server.isNotBlank(),
          modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
      ) {
        Text("Use token")
      }
    }
  }
}

@Composable
private fun ApproveSection(store: Store) {
  val scope = rememberCoroutineScope()
  var code by rememberSaveable { mutableStateOf("") }
  var user by rememberSaveable { mutableStateOf("") }
  var status by rememberSaveable { mutableStateOf<String?>(null) }
  Section(
      "Approve a device",
      footer =
          "Enter the code another device shows while pairing. It's added to your account unless " +
              "you name another user.",
  ) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      OutlinedTextField(
          value = code,
          onValueChange = { code = it },
          label = { Text("Code, e.g. K7W-4QX") },
          singleLine = true,
          textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
          keyboardOptions =
              KeyboardOptions(
                  capitalization = KeyboardCapitalization.Characters,
                  autoCorrectEnabled = false,
              ),
          modifier = Modifier.weight(1f),
      )
      Spacer(Modifier.width(8.dp))
      FilledTonalButton(
          onClick = {
            scope.launch {
              store.approve(code, user)?.let {
                status = "Paired $it."
                code = ""
                user = ""
              }
            }
          },
          enabled = code.trim().length >= 6,
      ) {
        Text("Approve")
      }
    }
    if (store.me?.admin == true) {
      OutlinedTextField(
          value = user,
          onValueChange = { user = it },
          label = { Text("For user (blank: you)") },
          singleLine = true,
          keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
          modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
      )
    }
    status?.let {
      Text(
          it,
          color = Theme.palette.mutedText,
          modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
      )
    }
  }
}
