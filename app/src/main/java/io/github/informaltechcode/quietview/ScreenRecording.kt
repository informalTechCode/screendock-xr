// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import android.view.Window
import android.view.WindowManager

internal fun Window.setScreenRecordingAllowed(allowed: Boolean) {
    val secure = WindowManager.LayoutParams.FLAG_SECURE
    setFlags(if (allowed) 0 else secure, secure)
}
