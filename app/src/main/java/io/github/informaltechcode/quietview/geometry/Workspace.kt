// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.geometry

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

const val INPUT_LIMIT = 5
const val MIN_PANEL_SIZE = .18f
const val MAX_PANEL_SIZE = 3f
const val CENTERED_ROW_DEPTH = 2.2f
/** Closest and farthest horizontal distance of a panel center from the viewer. */
const val MIN_PANEL_DISTANCE = .55f
const val MAX_PANEL_DISTANCE = 12f
const val MAX_FACING_ANGLE = 80f
private const val ROW_GAP = .12f
private const val ARRANGED_ROW_RADIUS = 2.3f

/** An angle in degrees in the range [-180, 180). */
fun wrapDegrees(degrees: Float): Float {
    val turned = (degrees + 180f) % 360f
    return (if (turned < 0f) turned + 360f else turned) - 180f
}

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

    /** Horizontal distance from the viewer to the panel center, in meters. */
    val distance: Float get() = hypot(x, depth)

    /** Direction of the panel center in degrees clockwise from straight ahead, seen from above. */
    val azimuth: Float get() = Math.toDegrees(atan2(x, depth).toDouble()).toFloat()

    /**
     * Circles the viewer by [degrees] to the right. Distance, height and the panel's angle to the
     * viewer stay the same, so a panel that faces the viewer keeps facing it at the side or behind.
     */
    fun orbit(degrees: Float): Plane {
        if (degrees == 0f) return this
        val angle = Math.toRadians(azimuth.toDouble() + degrees)
        val radius = distance.toDouble()
        return copy(x = (radius * sin(angle)).toFloat(), depth = (radius * cos(angle)).toFloat(),
            yaw = wrapDegrees(yaw - degrees)).bounded()
    }

    /** Moves the panel toward or away from the viewer along its current direction. */
    fun atDistance(target: Float): Plane {
        val current = distance
        val next = target.coerceIn(MIN_PANEL_DISTANCE, MAX_PANEL_DISTANCE)
        if (current < .0001f) return copy(x = 0f, depth = next)
        return copy(x = x * next / current, depth = depth * next / current)
    }

    /** Turns the panel by [degrees], keeping it within [MAX_FACING_ANGLE] of facing the viewer. */
    fun turned(degrees: Float): Plane {
        val facing = wrapDegrees(yaw + azimuth + degrees).coerceIn(-MAX_FACING_ANGLE, MAX_FACING_ANGLE)
        return copy(yaw = wrapDegrees(facing - azimuth))
    }

    fun bounded(): Plane {
        // Panels can surround the viewer. Only the distance is limited, along the current direction.
        val current = distance
        val finite = current.isFinite()
        val radius = if (finite) current.coerceIn(MIN_PANEL_DISTANCE, MAX_PANEL_DISTANCE) else CENTERED_ROW_DEPTH
        val (nextX, nextDepth) = when {
            !finite || current < .0001f -> 0f to radius
            radius == current -> x to depth
            else -> x * radius / current to depth * radius / current
        }
        return copy(
            x = nextX,
            y = y.coerceIn(-3f, 3f),
            depth = nextDepth,
            yaw = if (yaw.isFinite()) wrapDegrees(yaw) else 0f,
            size = Size(size.width.coerceIn(MIN_PANEL_SIZE, MAX_PANEL_SIZE), size.height.coerceIn(MIN_PANEL_SIZE, MAX_PANEL_SIZE)),
            brightness = brightness.coerceIn(10, 100),
            label = label.filterNot(Char::isISOControl).trim().take(60),
        )
    }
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

/**
 * Wraps the displays around the viewer at [radius], each turned to face the viewer. The middle display,
 * or the gap between the middle displays, is straight ahead.
 */
fun curvedRow(planes: List<Plane>, radius: Float = CENTERED_ROW_DEPTH): List<Plane> = arc(planes.sortedBy { it.slot }, radius)

private fun arc(row: List<Plane>, radius: Float): List<Plane> {
    if (row.isEmpty()) return row
    fun halfAngle(width: Float) = Math.toDegrees(atan2(width / 2.0, radius.toDouble()))
    val gap = 2.0 * halfAngle(ROW_GAP)
    val middle = row.size / 2
    var leftEdge = if (row.size % 2 == 0) gap / 2.0 else -halfAngle(row[middle].size.width)
    leftEdge -= (0 until middle).sumOf { 2.0 * halfAngle(row[it].size.width) + gap }
    return row.map { plane ->
        val half = halfAngle(plane.size.width)
        val center = leftEdge + half
        leftEdge += 2.0 * half + gap
        val angle = Math.toRadians(center)
        plane.copy(x = (radius * sin(angle)).toFloat(), y = 0f, depth = (radius * cos(angle)).toFloat(),
            yaw = (0.0 - center).toFloat()).bounded()
    }
}

fun arrange(planes: List<Plane>, arrangement: Arrangement): List<Plane> = when (arrangement) {
    Arrangement.ROW -> arc(planes, ARRANGED_ROW_RADIUS)
    Arrangement.STACK -> planes.mapIndexed { index, original ->
        val offset = index - (planes.count { it.slot >= 0 } - 1) / 2f
        original.copy(x = offset * .22f, y = -offset * .55f, depth = 2.3f + index * .15f, yaw = 0f).bounded()
    }
}

fun initialPlane(slot: Int): Plane = when (slot) {
    0 -> Plane(slot, x = -.71f, yaw = 7f)
    1 -> Plane(slot, x = .71f, yaw = -7f)
    2 -> Plane(slot, x = -1.58f, y = -.77f, depth = 2.65f, yaw = 18f)
    3 -> Plane(slot, x = 0f, y = -.77f)
    else -> Plane(slot, x = 1.58f, y = -.77f, depth = 2.65f, yaw = -18f)
}
