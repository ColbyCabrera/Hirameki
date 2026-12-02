// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Ashish Yadav <mailtoashish693@gmail.com>

package com.ichi2.anki.progress

import android.view.Window
import android.view.WindowManager
import androidx.annotation.MainThread
import java.util.WeakHashMap

private val touchBlockCounts = WeakHashMap<Window, Int>()

/**
 * Blocks touches on this [Window] using a per-window reference count so overlapping progress
 * observers and legacy `withProgressDialog` calls cannot prematurely clear `FLAG_NOT_TOUCHABLE`.
 */
@MainThread
fun Window.blockTouches() {
    val count = touchBlockCounts[this] ?: 0
    if (count == 0) addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
    touchBlockCounts[this] = count + 1
}

/**
 * Releases one touch-block reference acquired by [blockTouches], clearing `FLAG_NOT_TOUCHABLE`
 * only when the last active holder releases.
 */
@MainThread
fun Window.unblockTouches() {
    val count = touchBlockCounts[this] ?: return
    if (count > 1) {
        touchBlockCounts[this] = count - 1
        return
    }
    touchBlockCounts.remove(this)
    clearFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
}
