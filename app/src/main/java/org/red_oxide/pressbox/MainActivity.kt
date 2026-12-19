// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

package org.red_oxide.pressbox

import android.app.PictureInPictureParams
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LifecycleStartEffect
import kotlinx.coroutines.launch

class MainActivity : FragmentActivity() {
  private val store by lazy { (application as PressboxApp).store }

  /**
   * The prompt is showing. Its screen-lock page is an activity of its own, which stops and starts
   * this one: that must neither lock again nor ask twice.
   */
  private var authenticating = false

  override fun onCreate(savedInstanceState: Bundle?) {
    enableEdgeToEdge()
    super.onCreate(savedInstanceState)
    lifecycle.addObserver(
        object : DefaultLifecycleObserver {
          override fun onStart(owner: LifecycleOwner) {
            if (store.isLocked && !authenticating) unlock()
            store.playback.onStart()
            if (store.isConfigured) {
              store.scope.launch {
                store.catchUp()
                // After reloading: the position saved on the server is the latest.
                store.playback.restore()
              }
            }
          }

          override fun onStop(owner: LifecycleOwner) {
            if (!authenticating) store.lockIfEnabled()
            store.dismissUndo()
            store.playback.onStop()
            Unread.schedule(applicationContext, store.isConfigured)
          }
        }
    )
    addOnPictureInPictureModeChangedListener { inPictureInPicture = it.isInPictureInPictureMode }
    if (savedInstanceState == null) {
      // Swiped away and opened again while an episode played on: start afresh.
      if (store.source != null) store.select(null)
      store.selectedItem = null
      openLink(intent)
    } else {
      restore(savedInstanceState)
    }
    setContent {
      PressboxTheme {
        // Hears of changes while the app is open, on whichever server it uses.
        LifecycleStartEffect(store.server, store.token) {
          val following = store.scope.launch { store.followChanges() }
          onStopOrDispose { following.cancel() }
        }
        // Keep the app's content out of the recent apps screen while locking.
        LaunchedEffect(store.lockEnabled) {
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setRecentsScreenshotEnabled(!store.lockEnabled)
          }
        }
        // Leaving the app while a video plays keeps it in a small window.
        val playback = store.playback
        val inWindow =
            playback.isVideo && playback.isPlaying && (playback.fullScreen || playback.showPlayer)
        LaunchedEffect(inWindow) {
          setPictureInPictureParams(
              PictureInPictureParams.Builder()
                  .setAspectRatio(Rational(16, 9))
                  .setAutoEnterEnabled(inWindow)
                  .build()
          )
        }
        if (inPictureInPicture) VideoSurface(store, Modifier.fillMaxSize(), controls = false)
        else App(store, onUnlock = ::unlock)
      }
    }
  }

  private var inPictureInPicture by mutableStateOf(false)

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    openLink(intent)
  }

  /** Opens the item a widget links to. */
  private fun openLink(intent: Intent?) {
    val id = WidgetStore.itemId(intent?.dataString) ?: return
    store.playback.showPlayer = false
    store.scope.launch { store.reveal(id) }
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putString("source", store.source?.key)
    outState.putLong("item", store.selectedItem ?: 0)
  }

  /** Android closed the app in the background: back to the list and item it had open. */
  private fun restore(state: Bundle) {
    if (store.source != null || store.selectedItem != null || !store.isConfigured) return
    val source = Source.from(state.getString("source"))
    val item = state.getLong("item")
    if (source != null) store.select(source)
    if (item != 0L) store.scope.launch { store.reveal(item) }
  }

  /** Asks for a fingerprint, face or the screen lock. With none set up, there's nothing to ask. */
  private fun unlock() {
    if (authenticating) return
    val authenticators = BIOMETRIC_WEAK or DEVICE_CREDENTIAL
    val available = BiometricManager.from(this).canAuthenticate(authenticators)
    if (available != BiometricManager.BIOMETRIC_SUCCESS) {
      store.unlocked()
      return
    }
    authenticating = true
    val prompt =
        BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
              override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                authenticating = false
                store.unlocked()
              }

              override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                // Cancelled or failed for good: the lock screen's Unlock button tries again.
                authenticating = false
              }
            },
        )
    prompt.authenticate(
        BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock your feeds")
            .setAllowedAuthenticators(authenticators)
            .build()
    )
  }
}

/**
 * Feeds, items and the article. On a phone (or a narrow window) they're stacked, one screen at a
 * time, with Back (and Home) in each bottom bar; wider, they sit side by side.
 */
@Composable
fun App(store: Store, onUnlock: () -> Unit) {
  Haptics(store)
  val screens = rememberSaveableStateHolder()
  Box(Modifier.fillMaxSize().background(Theme.palette.background)) {
    // Instead of the screens, not over them: their sheets and menus are windows of their own, which
    // would show above it.
    if (store.isLocked) LockScreen(onUnlock)
    else screens.SaveableStateProvider("app") { Screens(store) }
  }
}

@Composable
private fun Screens(store: Store) {
  val playback = store.playback
  BoxWithConstraints(Modifier.fillMaxSize()) {
    val stacked = maxWidth < 600.dp
    val threePanes = maxWidth >= 1000.dp
    // An episode's bottom bar has Play, so on a phone the mini player stays off its page.
    val episodeOpen = store.selectedItem?.let { store.item(it) }?.isEpisode == true
    val mini = playback.item != null && !store.showSettings && !(stacked && episodeOpen)
    Column(Modifier.fillMaxSize()) {
      // While an episode plays, its bar takes the bottom edge, so the screens' own bottom bars
      // leave the navigation bar's inset to it.
      Box(
          Modifier.weight(1f)
              .then(
                  if (mini) Modifier.consumeWindowInsets(WindowInsets.navigationBars) else Modifier
              )
      ) {
        when {
          store.showSettings -> SettingsScreen(store)
          threePanes -> ThreePanes(store)
          !stacked -> TwoPanes(store)
          else -> Stacked(store)
        }
      }
      if (mini) MiniPlayer(store, Modifier.navigationBarsPadding())
    }
  }
  if (playback.fullScreen && playback.isVideo) {
    BackHandler { playback.fullScreen = false }
    HideSystemBars()
    VideoSurface(store, Modifier.fillMaxSize())
  } else if (playback.showPlayer) {
    NowPlaying(store)
  }
}

/** Plays the haptics the store asks for. */
@Composable
private fun Haptics(store: Store) {
  val view = LocalView.current
  val feedback = store.feedback
  LaunchedEffect(feedback) {
    val constant =
        when (feedback?.kind) {
          null -> return@LaunchedEffect
          Feedback.Kind.Toggle -> HapticFeedbackConstants.CLOCK_TICK
          Feedback.Kind.Added -> HapticFeedbackConstants.CONTEXT_CLICK
          Feedback.Kind.Done -> HapticFeedbackConstants.CONFIRM
          Feedback.Kind.Undo -> HapticFeedbackConstants.GESTURE_END
        }
    view.performHapticFeedback(constant)
  }
}

/** While a video fills the screen; swiping from an edge shows them for a moment. */
@Composable
private fun HideSystemBars() {
  val window = LocalActivity.current?.window ?: return
  DisposableEffect(window) {
    val bars = WindowCompat.getInsetsController(window, window.decorView)
    bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    bars.hide(WindowInsetsCompat.Type.systemBars())
    onDispose { bars.show(WindowInsetsCompat.Type.systemBars()) }
  }
}

@Composable
private fun Stacked(store: Store) {
  val home = {
    store.selectedItem = null
    store.select(null)
  }
  val item = store.selectedItem
  val source = store.source
  // Keeps each screen's scroll position while another covers it.
  val screens = rememberSaveableStateHolder()
  LaunchedEffect(source) { if (source == null) screens.removeState("items") }
  when {
    item != null -> {
      BackHandler { store.selectedItem = null }
      CompositionLocalProvider(
          LocalNavigation provides Navigation(back = { store.selectedItem = null }, home = home)
      ) {
        ArticleScreen(store, item)
      }
    }
    source != null -> {
      BackHandler { store.select(null) }
      CompositionLocalProvider(LocalNavigation provides Navigation(back = { store.select(null) })) {
        screens.SaveableStateProvider("items") { ItemListScreen(store) }
      }
    }
    else -> screens.SaveableStateProvider("feeds") { FeedListScreen(store) }
  }
}

/** A list on the left (feeds, or a feed's items), and the article on the right. */
@Composable
private fun TwoPanes(store: Store) {
  Row(Modifier.fillMaxSize()) {
    Box(Modifier.width(360.dp).fillMaxHeight()) {
      if (store.source == null) {
        FeedListScreen(store)
      } else {
        BackHandler { store.select(null) }
        CompositionLocalProvider(
            LocalNavigation provides Navigation(back = { store.select(null) })
        ) {
          ItemListScreen(store)
        }
      }
    }
    VerticalDivider()
    ArticlePane(store)
  }
}

@Composable
private fun ThreePanes(store: Store) {
  Row(Modifier.fillMaxSize()) {
    Box(Modifier.width(300.dp).fillMaxHeight()) { FeedListScreen(store) }
    VerticalDivider()
    Box(Modifier.width(380.dp).fillMaxHeight()) {
      if (store.source != null) ItemListScreen(store)
    }
    VerticalDivider()
    ArticlePane(store)
  }
}

@Composable
private fun ArticlePane(store: Store) {
  Box(Modifier.fillMaxSize()) {
    val item = store.selectedItem
    if (item != null) {
      BackHandler { store.selectedItem = null }
      ArticleScreen(store, item)
    } else {
      NoArticle()
    }
  }
}

/** Covers the app while it's locked. */
@Composable
private fun LockScreen(onUnlock: () -> Unit) {
  BackHandler {}
  Column(
      Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainer),
      verticalArrangement = Arrangement.Center,
      horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.size(40.dp))
    Spacer(Modifier.size(16.dp))
    Text("pressbox is locked", style = MaterialTheme.typography.titleMedium)
    Spacer(Modifier.size(16.dp))
    Button(onClick = onUnlock) { Text("Unlock") }
  }
}
