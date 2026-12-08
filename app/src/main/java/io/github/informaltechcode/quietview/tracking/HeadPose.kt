// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.tracking

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** A head-to-world rotation in a right-handed, Y-up space with -Z forward. */
data class Quaternion(val x: Float, val y: Float, val z: Float, val w: Float) {
    fun inverse(): Quaternion = Quaternion(-x, -y, -z, w)

    operator fun times(other: Quaternion): Quaternion = Quaternion(
        w * other.x + x * other.w + y * other.z - z * other.y,
        w * other.y - x * other.z + y * other.w + z * other.x,
        w * other.z + x * other.y - y * other.x + z * other.w,
        w * other.w - x * other.x - y * other.y - z * other.z,
    )

    internal fun normalized(): Quaternion? {
        val squared = x * x + y * y + z * z + w * w
        if (!squared.isFinite() || squared !in 0.64f..1.44f) return null
        val scale = 1f / sqrt(squared)
        return Quaternion(x * scale, y * scale, z * scale, w * scale)
    }

    internal fun rotationDistance(other: Quaternion): Float {
        val dot = x * other.x + y * other.y + z * other.z + w * other.w
        return 2f * acos(abs(dot).coerceIn(0f, 1f))
    }

    internal fun rotate(v: Vector3): Vector3 {
        val imaginary = Vector3(x, y, z)
        val twice = imaginary.cross(v) * 2f
        return v + twice * w + imaginary.cross(twice)
    }

    companion object {
        val IDENTITY = Quaternion(0f, 0f, 0f, 1f)

        internal fun axisAngle(unitAxis: Vector3, angle: Float): Quaternion {
            val sine = sin(angle * 0.5f)
            return Quaternion(unitAxis.x * sine, unitAxis.y * sine, unitAxis.z * sine, cos(angle * 0.5f))
        }

        internal fun align(from: Vector3, to: Vector3): Quaternion {
            val axis = from.cross(to)
            val sine = axis.length()
            val cosine = from.dot(to)
            if (sine > 1e-5f) return axisAngle(axis * (1f / sine), atan2(sine, cosine))
            return if (cosine < 0f) axisAngle(Vector3(1f, 0f, 0f), Math.PI.toFloat()) else IDENTITY
        }
    }
}

data class HeadPose(val orientation: Quaternion, val timestampNanos: Long)

enum class TrackingStatus {
    IDLE, PERMISSION_REQUIRED, CONNECTING, WAITING_FOR_POSE, TRACKING, TRACKING_LOST,
    PERMISSION_DENIED, BUSY_OR_UNAVAILABLE, XREAL_LINK_UNAVAILABLE,
}

enum class GlassesDisplayMode {
    UNKNOWN, MONO, SIDE_BY_SIDE;

    /** A wide raster alone cannot establish stereo. Null means wait for a matching mode. */
    internal fun forSurface(width: Int, height: Int, stereoHeight: Int? = null): GlassesDisplayMode? {
        if (width <= 0 || height <= 0) return null
        val aspect = width.toFloat() / height
        return when (this) {
            MONO -> MONO
            UNKNOWN -> MONO.takeIf { aspect < 2.8f }
            SIDE_BY_SIDE -> SIDE_BY_SIDE.takeIf {
                if (stereoHeight != null) width == 3840 && height == stereoHeight
                else width >= 2560 && width % 2 == 0 && aspect in 3.4f..3.8f
            }
        }
    }
}

internal data class Vector3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(other: Vector3) = Vector3(x + other.x, y + other.y, z + other.z)
    operator fun minus(other: Vector3) = Vector3(x - other.x, y - other.y, z - other.z)
    operator fun times(scale: Float) = Vector3(x * scale, y * scale, z * scale)
    fun dot(other: Vector3) = x * other.x + y * other.y + z * other.z
    fun length() = sqrt(dot(this))
    fun cross(other: Vector3) = Vector3(
        y * other.z - z * other.y,
        z * other.x - x * other.z,
        x * other.y - y * other.x,
    )

    companion object {
        val ZERO = Vector3(0f, 0f, 0f)
        val UP = Vector3(0f, 1f, 0f)
    }
}

/** Cross-thread handoff with one pose and one origin. Times are host CLOCK_MONOTONIC. */
internal class PoseTimeline {
    private var raw: HeadPose? = null
    private var relative: HeadPose? = null
    private var origin = Quaternion.IDENTITY

    @Synchronized
    fun accept(orientation: Quaternion, timestampNanos: Long): Boolean {
        val unit = orientation.normalized() ?: return false
        val before = raw
        if (before == null) {
            origin = unit
        } else {
            val gap = timestampNanos - before.timestampNanos
            if (gap <= 0) return false
            if (gap > STALE_NANOS) {
                // Preserve view direction across a device clock reset or sensor recalibration.
                origin = unit * (relative?.orientation ?: Quaternion.IDENTITY).inverse()
            } else if (unit.rotationDistance(before.orientation) > maxOf(0.3f, gap * 18e-9f)) {
                return false
            }
        }
        raw = HeadPose(unit, timestampNanos)
        relative = HeadPose(origin.inverse() * unit, timestampNanos)
        return true
    }

    @Synchronized
    fun latest(nowNanos: Long): HeadPose? = relative?.takeIf { nowNanos - it.timestampNanos in 0..STALE_NANOS }

    @Synchronized
    fun lastStable(): HeadPose? = relative

    @Synchronized
    fun recenter(nowNanos: Long): Boolean {
        val sample = raw?.takeIf { nowNanos - it.timestampNanos in 0..STALE_NANOS } ?: return false
        origin = sample.orientation
        relative = HeadPose(Quaternion.IDENTITY, sample.timestampNanos)
        return true
    }

    companion object {
        const val STALE_NANOS = 350_000_000L
    }
}
