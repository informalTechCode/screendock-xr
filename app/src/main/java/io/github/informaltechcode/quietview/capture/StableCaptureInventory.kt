// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.capture

/** Gives a hub time to enumerate its downstream devices before the viewer chooses an input. */
internal class StableCaptureInventory {
    private var previousKeys = emptySet<String>()
    private var unchangedSinceMs = 0L

    fun ready(connectionKeys: Set<String>, nowMs: Long): Boolean {
        if (connectionKeys != previousKeys) {
            previousKeys = connectionKeys.toSet()
            unchangedSinceMs = nowMs
        }
        return connectionKeys.isNotEmpty() && nowMs - unchangedSinceMs >= SETTLE_MS
    }

    fun reset() {
        previousKeys = emptySet()
        unchangedSinceMs = 0L
    }

    private companion object {
        const val SETTLE_MS = 1_500L
    }
}
