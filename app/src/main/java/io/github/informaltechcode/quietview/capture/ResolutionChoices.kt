// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.capture

import kotlin.math.abs

internal data class ResolutionRate(val fps: Int, val mode: VideoMode)
internal data class CaptureResolution(val width: Int, val height: Int, val rates: List<ResolutionRate>) {
    val dimensions get() = "$width × $height"
    val label get() = "$dimensions · ${rates.joinToString(" / ") { it.fps.toString() }} fps"
}

/** Accept both whole and fractional (30000/1001 or 60000/1001) timings at their advertised interval. */
internal fun nominalCaptureRate(interval100ns: Int): Int? {
    val fps = 10_000_000.0 / interval100ns
    return when {
        abs(fps - 30) <= .1 -> 30
        abs(fps - 60) <= .1 -> 60
        else -> null
    }
}

internal fun captureResolutions(advertised: List<VideoMode>, current: VideoMode?): List<CaptureResolution> {
    val supported = advertised.mapNotNull { mode -> nominalCaptureRate(mode.interval100ns)?.let { ResolutionRate(it, mode) } }
    return supported.groupBy { it.mode.width to it.mode.height }.map { (size, modes) ->
        val rates = modes.groupBy { it.fps }.toSortedMap().map { (fps, alternatives) ->
            // Keep the current descriptor when possible. Prefer compressed video for a new choice.
            alternatives.minWith(compareBy<ResolutionRate>(
                { it.mode != current }, { it.mode.format != VideoFormat.MJPEG }, { abs(it.mode.frameRate - fps) },
                { it.mode.interfaceNumber }, { it.mode.formatIndex }, { it.mode.frameIndex }, { it.mode.interval100ns },
            ))
        }
        CaptureResolution(size.first, size.second, rates)
    }.sortedWith(compareByDescending<CaptureResolution> { it.width.toLong() * it.height }.thenByDescending { it.width })
}
