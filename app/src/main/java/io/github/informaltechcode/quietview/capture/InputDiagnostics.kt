// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.capture

import kotlin.math.abs

/** Device-independent mode identity. Descriptor indexes and endpoints belong to a single open. */
data class ModePreference @JvmOverloads constructor(
    val format: VideoFormat, val width: Int, val height: Int, val interval100ns: Int,
    val pixelAspect: Float? = null,
) {
    /** Older saved choices had no aspect and used the first matching descriptor. */
    fun matches(mode: VideoMode): Boolean = format == mode.format && width == mode.width && height == mode.height &&
        interval100ns == mode.interval100ns && (pixelAspect == null || pixelAspect == mode.pixelAspect)

    companion object {
        fun from(mode: VideoMode) = ModePreference(mode.format, mode.width, mode.height, mode.interval100ns, mode.pixelAspect)
    }
}

internal fun lowerBandwidthMode(current: VideoMode, advertised: List<VideoMode>): VideoMode? {
    // The descriptor's frame-size ceiling estimates USB payload. MJPEG payload varies with content.
    val load = current.maximumFrameBytes * current.frameRate
    return advertised.asSequence().filter { candidate ->
        var bytes = candidate.maximumFrameBytes.toDouble()
        if (current.format == VideoFormat.MJPEG && candidate.format == current.format && bytes == current.maximumFrameBytes.toDouble()) {
            // Some firmware supplies one MJPEG buffer ceiling for every resolution.
            bytes *= (candidate.width.toLong() * candidate.height).toDouble() / (current.width.toLong() * current.height)
        }
        candidate.width <= current.width && candidate.height <= current.height && bytes * candidate.frameRate < load &&
            ModePreference.from(candidate) != ModePreference.from(current)
    }.minWithOrNull(compareBy<VideoMode>(
        { (abs(it.frameRate - current.frameRate) - .1).coerceAtLeast(0.0) },
        { -it.width.toLong() * it.height }, { it.maximumFrameBytes }, { it.format.ordinal },
    ))
}

internal class FrameRateMeter {
    private var generation = -1
    private var sampledAt = 0L
    private var assembled = 0L
    private var decoded = 0L
    private var rates: Pair<Double, Double>? = null

    fun update(epoch: Int, nowMs: Long, incoming: Long, ready: Long): Pair<Double, Double>? {
        val elapsed = nowMs - sampledAt
        if (epoch != generation || elapsed < 0 || incoming < assembled || ready < decoded) {
            rates = null
        } else if (elapsed < 1_000) {
            return rates
        } else {
            rates = (incoming - assembled) * 1_000.0 / elapsed to (ready - decoded) * 1_000.0 / elapsed
        }
        generation = epoch
        sampledAt = nowMs
        assembled = incoming
        decoded = ready
        return rates
    }
}

internal class ModeTrial(val original: VideoMode, val originalPreference: ModePreference?) {
    private var firstFrameDeadline: Long? = null
    private var receivedFrame = false

    fun needsRollback(nowMs: Long, decoded: Boolean, failed: Boolean): Boolean {
        receivedFrame = receivedFrame || decoded
        if (receivedFrame) return false
        if (failed) return true
        val deadline = firstFrameDeadline ?: (nowMs + 5_000).also { firstFrameDeadline = it }
        return nowMs >= deadline
    }
}
