// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.capture

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class CaptureResolution(
    val width: Int, val height: Int, val pixelAspect: Float, val modes: List<VideoMode>,
) {
    val label get() = "$width × $height · ${aspectLabel(width, height, pixelAspect)}"

    val rateLabels: List<String> get() {
        val rates = modes.map { String.format(Locale.ROOT, "%.2f", it.frameRate).trimEnd('0').trimEnd('.') }
        val counts = rates.groupingBy { it }.eachCount()
        return rates.mapIndexed { index, fps ->
            if (counts[fps] == 1) "$fps fps" else "$fps fps (${modes[index].frameIntervalNanos} ns)"
        }
    }
}

private fun aspectLabel(width: Int, height: Int, pixelAspect: Float): String {
    fun label(x: Int, y: Int) = when {
        x == 8 && y == 5 -> "16:10"
        x == 5 && y == 8 -> "10:16"
        else -> "$x:$y"
    }
    var a = width
    var b = height
    while (b != 0) {
        val remainder = a % b
        a = b
        b = remainder
    }
    val grid = label(width / a, height / a)
    if (abs(pixelAspect - 1f) < 0.000001f) return grid
    // UVC supplies the picture aspect as two unsigned bytes. Recover that ratio from pixel aspect.
    val ratio = width * pixelAspect.toDouble() / height
    val denominator = (1..255).firstOrNull { d ->
        val n = (ratio * d).roundToInt()
        n in 1..255 && abs(n.toDouble() / d - ratio) <= ratio * 0.000001
    }
    val picture = if (denominator != null) label((ratio * denominator).roundToInt(), denominator)
        else String.format(Locale.ROOT, "%.3f:1", ratio)
    return "$grid grid · $picture picture"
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

internal fun captureResolutions(advertised: List<VideoMode>, format: VideoFormat, current: VideoMode?): List<CaptureResolution> {
    val descriptors = advertised.filter { it.format == format }
    return descriptors.groupBy { Triple(it.width, it.height, it.pixelAspect) }.map { (size, modes) ->
        val rates = modes.sortedWith(compareByDescending<VideoMode> { it.interval100ns }
            .thenBy { it != current }.thenBy { it.interfaceNumber }.thenBy { it.formatIndex }.thenBy { it.frameIndex })
            .distinctBy { it.interval100ns }
        CaptureResolution(size.first, size.second, size.third, rates)
    }.sortedWith(compareByDescending<CaptureResolution> { it.width.toLong() * it.height }
        .thenByDescending { it.width }.thenBy { it.pixelAspect })
}
