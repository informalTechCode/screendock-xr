// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.geometry

import kotlin.math.abs
import kotlin.math.min

const val INPUT_LIMIT = 5
const val MIN_PANEL_SIZE = .18f
const val MAX_PANEL_SIZE = 3f
const val CENTERED_ROW_DEPTH = 2.2f
private const val ROW_GAP = .12f
private const val MAX_PANEL_X = (INPUT_LIMIT - 1) * (MAX_PANEL_SIZE + ROW_GAP) / 2f

data class Size(val width: Float, val height: Float)

object Aspect {
    fun ratio(width: Int, height: Int, pixelRatio: Float = 1f, rotation: Int = 0): Float? {
        if (width <= 0 || height <= 0 || !pixelRatio.isFinite() || pixelRatio <= 0f) return null
        val ratio = width.toFloat() / height * pixelRatio
        if (!ratio.isFinite() || ratio <= 0f) return null
        return when (Math.floorMod(rotation, 360)) {
            0, 180 -> ratio
            90, 270 -> (1f / ratio).takeIf(Float::isFinite)
            else -> null
        }
    }

    /** Aspect after framing an upright phone centered in an orientation-corrected landscape signal. */
    fun displayRatio(sourceRatio: Float, framing: PictureFraming): Float {
        if (sourceRatio <= 1f) return sourceRatio
        return when (framing) {
            PictureFraming.FULL -> sourceRatio
            PictureFraming.PORTRAIT -> 1f / sourceRatio
            PictureFraming.TALL_PHONE -> 9f / 20f
        }
    }

    fun contain(view: Size, ratio: Float): Size {
        if (!ratio.isFinite() || ratio <= 0 || !view.width.isFinite() ||
            !view.height.isFinite() || view.width <= 0 || view.height <= 0
        ) return Size(0f, 0f)
        val width = min(view.width, view.height * ratio)
        return Size(width, width / ratio)
    }

    fun fitWindow(size: Size, ratio: Float, minSize: Float = MIN_PANEL_SIZE, maxSize: Float = MAX_PANEL_SIZE): Size? {
        val fit = contain(size, ratio)
        if (fit.width !in minSize..maxSize || fit.height !in minSize..maxSize) return null
        return if (abs(fit.width - size.width) < .001f && abs(fit.height - size.height) < .001f) size else fit
    }

    /** Trim the panel to the visible picture, enlarging only when a native handle would be too small. */
    fun capturePanel(size: Size, ratio: Float): Size {
        if (!ratio.isFinite() || ratio <= 0f) return size
        val supported = ratio.coerceIn(MIN_PANEL_SIZE / MAX_PANEL_SIZE, MAX_PANEL_SIZE / MIN_PANEL_SIZE)
        val fit = contain(size, supported)
        val scale = maxOf(1f, MIN_PANEL_SIZE / minOf(fit.width, fit.height))
        return Size((fit.width * scale).coerceIn(MIN_PANEL_SIZE, MAX_PANEL_SIZE),
            (fit.height * scale).coerceIn(MIN_PANEL_SIZE, MAX_PANEL_SIZE))
    }
}

enum class PictureFraming {
    FULL, PORTRAIT, TALL_PHONE;

    companion object {
        fun fromStored(value: String?): PictureFraming = entries.firstOrNull { it.name == value } ?: FULL
    }
}

enum class PictureRotation(val clockwiseDegrees: Int) {
    NONE(0), RIGHT(90), HALF_TURN(180), LEFT(270);

    fun orient(ratio: Float): Float = if (clockwiseDegrees % 180 == 0) ratio else 1f / ratio

    companion object {
        fun fromStored(value: Int): PictureRotation = entries.firstOrNull { it.clockwiseDegrees == value } ?: NONE
    }
}

data class Plane(
    val slot: Int,
    val x: Float = 0f,
    val y: Float = 0f,
    val depth: Float = 2.2f,
    val yaw: Float = 0f,
    val size: Size = Size(1.25f, .78f),
    val locked: Boolean = false,
    val brightness: Int = 100,
    val label: String = "",
    val framing: PictureFraming = PictureFraming.FULL,
    val pictureRotation: PictureRotation = PictureRotation.NONE,
) {
    fun pictureRatio(sourceRatio: Float): Float = Aspect.displayRatio(pictureRotation.orient(sourceRatio), framing)

    fun enlargedInPlace(): Plane {
        val scale = min(1.5f, MAX_PANEL_SIZE / maxOf(size.width, size.height))
        return copy(size = Size(size.width * scale, size.height * scale))
    }

    fun bounded() = copy(
        x = x.coerceIn(-MAX_PANEL_X, MAX_PANEL_X),
        y = y.coerceIn(-3f, 3f),
        depth = depth.coerceIn(.55f, 10f),
        yaw = yaw.coerceIn(-80f, 80f),
        size = Size(size.width.coerceIn(MIN_PANEL_SIZE, MAX_PANEL_SIZE), size.height.coerceIn(MIN_PANEL_SIZE, MAX_PANEL_SIZE)),
        brightness = brightness.coerceIn(10, 100),
        label = label.filterNot(Char::isISOControl).trim().take(60),
    )
}

enum class Arrangement { ROW, STACK }

/** Centers the middle display, or the gap between the middle displays, on the viewing direction. */
fun centeredRow(planes: List<Plane>): List<Plane> {
    val row = planes.sortedBy { it.slot }
    if (row.isEmpty()) return row
    val middle = row.size / 2
    val middleLeftEdge = if (row.size % 2 == 0) ROW_GAP / 2.0 else -row[middle].size.width / 2.0
    var leftEdge = middleLeftEdge - (0 until middle).sumOf { row[it].size.width.toDouble() + ROW_GAP }
    return row.map { plane ->
        val width = plane.size.width.toDouble()
        val center = leftEdge + width / 2.0
        leftEdge += width + ROW_GAP
        plane.copy(x = center.toFloat(), y = 0f, depth = CENTERED_ROW_DEPTH, yaw = 0f)
    }
}

fun arrange(planes: List<Plane>, arrangement: Arrangement): List<Plane> {
    val visible = planes.count { it.slot >= 0 }
    return planes.mapIndexed { index, original ->
        val offset = index - (visible - 1) / 2f
        when (arrangement) {
            Arrangement.ROW -> original.copy(x = offset * 1.42f, y = 0f, depth = 2.3f + abs(offset) * .18f, yaw = -offset * 13f)
            Arrangement.STACK -> original.copy(x = offset * .22f, y = -offset * .55f, depth = 2.3f + index * .15f, yaw = 0f)
        }.bounded()
    }
}

fun initialPlane(slot: Int): Plane = when (slot) {
    0 -> Plane(slot, x = -.71f, yaw = 7f)
    1 -> Plane(slot, x = .71f, yaw = -7f)
    2 -> Plane(slot, x = -1.58f, y = -.77f, depth = 2.65f, yaw = 18f)
    3 -> Plane(slot, x = 0f, y = -.77f)
    else -> Plane(slot, x = 1.58f, y = -.77f, depth = 2.65f, yaw = -18f)
}
