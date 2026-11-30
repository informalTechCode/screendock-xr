// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.capture

import kotlin.math.abs

enum class ClockConfidence { ARRIVAL, ACQUIRING, DEVICE }

/** Maps a 32-bit UVC PTS counter into the host CLOCK_MONOTONIC domain. */
internal class FrameClock(private val clockHz: Long, private val cadence: Long) {
    private val nominal = if (clockHz in 1_000..200_000_000) 1_000_000_000.0 / clockHz else 0.0
    private var scale = nominal
    private var lastRaw = -1L
    private var ticks = 0L
    private var baseTicks = 0L
    private var offset = 0.0
    private var lastReceipt = 0L
    private var lastEstimate = 0L
    private var lastValid = 0L
    private var lockFrames = 0
    private var rejected = 0
    private var windowStart = 0L
    private var candidateReceipt = 0L
    private var candidateTicks = 0L
    private var candidateError = Double.POSITIVE_INFINITY
    private var anchorReceipt = 0L
    private var anchorTicks = 0L
    private var jitter = 0.0

    var lastUnwrappedPts: Long? = null
        private set

    val confidence: ClockConfidence get() = when {
        lockFrames >= 12 && rejected < 2 -> ClockConfidence.DEVICE
        lockFrames > 0 && rejected < 2 -> ClockConfidence.ACQUIRING
        else -> ClockConfidence.ARRIVAL
    }
    val driftPpm: Double get() = if (confidence == ClockConfidence.DEVICE) (scale / nominal - 1.0) * 1_000_000 else 0.0
    val uncertaintyNanos: Long get() = when (confidence) {
        ClockConfidence.DEVICE -> jitter.toLong().coerceAtLeast(100_000L)
        else -> cadence
    }

    fun observe(raw: Long, receipt: Long): Long {
        lastUnwrappedPts = null
        if (lastReceipt != 0L && (receipt < lastReceipt || receipt - lastReceipt > maxOf(500_000_000, cadence * 8))) {
            reset()
        }
        lastReceipt = receipt
        if (nominal == 0.0 || raw < 0L || raw > MASK || raw == 0L && lastRaw < 0xffff_0000L) return fallback(receipt)
        if (lastRaw < 0) return seed(raw, receipt)

        val delta = (raw - lastRaw) and MASK
        val deltaNanos = delta * nominal
        if (deltaNanos < cadence / 8 || deltaNanos > maxOf(cadence * 60.0, 1_000_000_000.0)) {
            if (rejected >= 3 || receipt - lastValid > maxOf(cadence * 5, 250_000_000)) {
                reset()
                return seed(raw, receipt)
            }
            return fallback(receipt)
        }

        lastRaw = raw
        ticks += delta
        lastValid = receipt
        val relative = ticks - baseTicks
        val predicted = relative * scale + offset
        val residual = receipt - predicted
        if (abs(residual) > maxOf(cadence * 3.0, 100_000_000.0)) {
            if (rejected >= 3) {
                reset()
                return seed(raw, receipt)
            }
            return fallback(receipt)
        }

        // Transport queueing normally moves observations later. Follow low-delay samples more
        // strongly, and adjust slope only over a multi-second baseline.
        val correctionRate = if (residual < 0) 0.12 else 0.007
        offset += (correctionRate * residual).coerceIn(-600_000.0, 120_000.0)
        jitter += (abs(residual) - jitter) * 0.03
        updateScale(receipt, residual)
        lockFrames = (lockFrames + 1).coerceAtMost(1000)
        rejected = 0
        lastUnwrappedPts = ticks
        val estimate = (relative * scale + offset).toLong().coerceIn(receipt - cadence * 3, receipt)
        return remember(if (confidence == ClockConfidence.DEVICE) estimate else receipt)
    }

    private fun updateScale(receipt: Long, residual: Double) {
        if (receipt - windowStart >= 1_000_000_000L) {
            if (anchorReceipt == 0L) {
                anchorReceipt = candidateReceipt
                anchorTicks = candidateTicks
            } else if (candidateReceipt - anchorReceipt >= 3_000_000_000L && candidateTicks > anchorTicks) {
                val observedScale = (candidateReceipt - anchorReceipt).toDouble() / (candidateTicks - anchorTicks)
                if (observedScale in nominal * 0.99..nominal * 1.01) {
                    val correction = (observedScale - scale).coerceIn(-nominal * 0.0003, nominal * 0.0003) * 0.25
                    val nextScale = (scale + correction).coerceIn(nominal * 0.998, nominal * 1.002)
                    offset += (ticks - baseTicks) * (scale - nextScale)
                    scale = nextScale
                }
                anchorReceipt = candidateReceipt
                anchorTicks = candidateTicks
            }
            windowStart = receipt
            candidateError = Double.POSITIVE_INFINITY
        }
        if (residual < candidateError) {
            candidateReceipt = receipt
            candidateTicks = ticks
            candidateError = residual
        }
    }

    private fun fallback(receipt: Long): Long {
        rejected++
        if (rejected >= 3) lockFrames = 0
        val expected = lastEstimate + cadence
        val estimate = if (lastEstimate == 0L || abs(receipt - expected) > cadence * 3) receipt
        else minOf(receipt, (expected * 0.75 + receipt * 0.25).toLong())
        return remember(estimate)
    }

    private fun seed(raw: Long, receipt: Long): Long {
        lastRaw = raw
        lastValid = receipt
        ticks = raw
        baseTicks = ticks
        windowStart = receipt
        candidateReceipt = receipt
        candidateTicks = ticks
        candidateError = 0.0
        anchorReceipt = 0L
        anchorTicks = 0L
        jitter = 0.0
        offset = receipt.toDouble()
        lockFrames = 1
        rejected = 0
        lastUnwrappedPts = ticks
        return remember(receipt)
    }

    private fun remember(estimate: Long): Long {
        lastEstimate = maxOf(estimate, lastEstimate)
        return lastEstimate
    }

    private fun reset() {
        lastRaw = -1
        ticks = 0
        scale = nominal
        lockFrames = 0
        rejected = 0
    }

    companion object { private const val MASK = 0xffff_ffffL }
}
