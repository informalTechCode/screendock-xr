// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.peer

import android.os.SystemClock

internal object WorkspaceHandoff : WorkspaceHandoffState(SystemClock::elapsedRealtimeNanos, PeerSession::clear)

/** Process-local activity registrations, including stopped viewers. Accessed only on the main looper. */
internal open class WorkspaceHandoffState(private val clock: () -> Long, private val cancelRestore: () -> Unit) {
    private val windows = mutableMapOf<Any, (() -> Unit) -> Unit>()
    private class Release(val removeTasks: () -> Unit) {
        val waiting = mutableSetOf<Any>()
        val replies = mutableListOf<(Boolean) -> Unit>()
    }
    private var release: Release? = null
    private var initiating = false
    private var latestRequest = 0L
    private var requester = ""

    fun register(window: Any, close: (() -> Unit) -> Unit) {
        windows[window] = close
        val pending = release ?: return
        pending.waiting.add(window)
        close { drained(pending, window) }
    }

    fun unregister(window: Any, afterReleases: (() -> Unit) -> Unit) {
        // Android can destroy a viewer before its worker threads have given back their USB interfaces.
        var waiting: (() -> Unit)? = null
        windows[window] = { ready -> waiting = ready }
        afterReleases {
            windows.remove(window)
            waiting?.invoke()
        }
    }

    fun begin(self: String): Long? {
        if (initiating || release != null) return null
        initiating = true
        requester = self
        latestRequest = clock()
        return latestRequest
    }

    fun finish(request: Long): Boolean {
        if (!initiating || latestRequest != request) return false
        initiating = false
        return true
    }

    fun closeViewers(sender: String, request: Long, removeTasks: () -> Unit, reply: (Boolean) -> Unit) {
        // All three processes share the device's monotonic clock. A delayed close from an earlier
        // confirmation must never close the viewer that won a later confirmation.
        if (clock() - request !in 0L..15_000_000_000L ||
            request < latestRequest || (request == latestRequest && sender < requester)) {
            reply(false)
            return
        }
        latestRequest = request
        requester = sender
        initiating = false
        release?.let { it.replies.add(reply); return }
        cancelRestore()
        val pending = Release(removeTasks)
        pending.replies.add(reply)
        release = pending
        val closing = windows.toMap()
        pending.waiting.addAll(closing.keys)
        if (closing.isEmpty()) finishRelease(pending)
        else for ((window, close) in closing) close { drained(pending, window) }
    }

    private fun drained(pending: Release, window: Any) {
        if (release === pending && pending.waiting.remove(window) && pending.waiting.isEmpty()) finishRelease(pending)
    }

    private fun finishRelease(pending: Release) {
        val success = try { pending.removeTasks(); true } catch (_: SecurityException) { false }
        release = null
        pending.replies.forEach { it(success) }
    }
}
