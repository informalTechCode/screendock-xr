// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.audio

import android.os.SystemClock

/** Main thread only. Leave the USB interface closed while a newly connected card settles. */
internal class CardAudioReopen(
    private val postDelayed: (Runnable, Long) -> Unit,
    private val remove: (Runnable) -> Unit,
    private val nowMs: () -> Long = SystemClock::elapsedRealtime,
) {
    private var pending: Runnable? = null
    private var attempts = 0
    private var lastAttemptMs = 0L

    fun schedule(stillSelected: () -> Boolean, reopen: () -> Unit): Boolean {
        if (pending != null) return false
        val now = nowMs()
        if (now - lastAttemptMs >= 60_000L) attempts = 0
        val delay = when (attempts) {
            0 -> 500L
            1 -> 1_500L
            else -> return false
        }
        val task = object : Runnable {
            override fun run() {
                if (pending !== this) return
                pending = null
                if (stillSelected()) reopen()
            }
        }
        attempts++
        lastAttemptMs = now
        pending = task
        postDelayed(task, delay)
        return true
    }

    fun reset() {
        pending?.let(remove)
        pending = null
        attempts = 0
    }
}
