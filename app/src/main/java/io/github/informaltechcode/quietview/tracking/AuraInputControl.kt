// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.tracking

/** One control connection. A mode change needs an acknowledgement followed by an independent input query. */
internal class AuraInputControl(private val attached: () -> Boolean, private val changed: () -> Unit) {
    private enum class Phase { QUEUED, AWAITING_ACK, AWAITING_READBACK }
    data class Command(val bytes: ByteArray, val writesInput: Boolean)

    private var closed = false
    private var inputIdentified = false
    private var phase: Phase? = null
    private var target = GlassesDisplayMode.UNKNOWN
    private var observed = GlassesDisplayMode.UNKNOWN
    private var observedAt = 0L
    private var error: String? = null
    private var sequence = 0
    private var replyDeadline = 0L
    private var nextQuery = 0L
    private var switchDeadline = 0L

    @Synchronized fun request(mode: GlassesDisplayMode): Boolean {
        if (!available() || phase != null || mode == GlassesDisplayMode.UNKNOWN) return false
        target = mode
        phase = Phase.QUEUED
        error = null
        changed()
        return true
    }

    @Synchronized fun nextCommand(now: Long): Command? {
        if (closed) return null
        if (phase == Phase.QUEUED) {
            phase = Phase.AWAITING_ACK
            observed = GlassesDisplayMode.UNKNOWN
            switchDeadline = now + 3_000_000_000L
            replyDeadline = now + 600_000_000L
            return Command(AuraFrames.setInput(nextSequence(), target), true)
        }
        if (phase == Phase.AWAITING_ACK && now >= replyDeadline ||
            phase == Phase.AWAITING_READBACK && now >= switchDeadline) {
            finish("Glasses did not confirm ${target.label()}. Choose an input mode to retry.")
            nextQuery = now
        }
        if (now < replyDeadline || now < nextQuery) return null
        replyDeadline = now + 350_000_000L
        nextQuery = now + if (phase == Phase.AWAITING_READBACK) 350_000_000L else QUERY_INTERVAL
        return Command(AuraFrames.modeQuery(nextSequence()), false)
    }

    private fun nextSequence(): Int {
        sequence = if (sequence == Int.MAX_VALUE) 1 else sequence + 1
        return sequence
    }

    @Synchronized fun awaitingReply(now: Long) = !closed && phase != Phase.QUEUED && now < replyDeadline

    @Synchronized fun available() = !closed && inputIdentified

    fun canRestoreDisplay() = available() && attached()

    @Synchronized fun reply(command: Int, frames: AuraFrames, now: Long) {
        if (!awaitingReply(now)) return
        if (phase == Phase.AWAITING_ACK) {
            val accepted = frames.inputAck(command, sequence) ?: return
            if (accepted) phase = Phase.AWAITING_READBACK
            else finish("Glasses rejected the ${target.label()} input request. Choose an input mode to retry.")
            nextQuery = 0L
        } else {
            val mode = frames.mode(command, sequence) ?: return
            val previous = confirmedMode(now)
            observed = mode
            observedAt = now
            if (mode != GlassesDisplayMode.UNKNOWN) inputIdentified = true
            if (phase == Phase.AWAITING_READBACK && mode == target) finish(null)
            else if (error != null && mode == target) finish(null)
            else if (previous != mode) changed()
        }
        replyDeadline = 0L
    }

    private fun finish(message: String?) {
        phase = null
        error = message
        replyDeadline = 0L
        changed()
    }

    @Synchronized fun close() {
        closed = true
        observed = GlassesDisplayMode.UNKNOWN
        phase = null
    }

    @Synchronized fun confirmedMode(now: Long): GlassesDisplayMode =
        if (closed || now - observedAt > QUERY_INTERVAL * 2) GlassesDisplayMode.UNKNOWN else observed

    @Synchronized fun forSurface(width: Int, height: Int, now: Long): GlassesDisplayMode? {
        if (closed || phase != null) return null
        val mode = confirmedMode(now)
        // A mode transition can replace the Android display after the glasses have already answered.
        if (mode == GlassesDisplayMode.MONO && width.toDouble() >= 2.8 * height) return null
        return mode.forSurface(width, height)
    }

    @Synchronized fun describe(width: Int, height: Int, now: Long): String {
        if (phase != null) return "Switching to ${target.label()}…"
        error?.let { return it }
        val mode = confirmedMode(now)
        if (mode == GlassesDisplayMode.UNKNOWN) return "Waiting for the glasses to report their input mode"
        if (forSurface(width, height, now) == null) return "Glasses report ${mode.label()}. Waiting for a matching display signal."
        return "${mode.label()} active"
    }

    private fun GlassesDisplayMode.label() = if (this == GlassesDisplayMode.SIDE_BY_SIDE) "Side-by-side" else "2D"

    private companion object {
        const val QUERY_INTERVAL = 2_000_000_000L
    }
}
