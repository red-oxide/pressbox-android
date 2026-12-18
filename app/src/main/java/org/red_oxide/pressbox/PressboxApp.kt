// SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
// SPDX-License-Identifier: GPL-3.0-only

package org.red_oxide.pressbox

import android.app.Application
import android.content.Context

/**
 * Holds the [Store], one for the whole app: its screens, [PlaybackService], the widgets and the
 * background jobs all run in this process, and share it.
 */
open class PressboxApp : Application() {
  open val store by lazy { Store(this) }
}

/** The app's state. Use it from the main thread. */
val Context.store: Store
  get() = (applicationContext as PressboxApp).store
