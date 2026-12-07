// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.tracking

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.sqrt
import kotlin.math.tan

private const val REPORT_BYTES = 64

/** Shortest Rokid combined report: type, timestamp, both vectors and the key field. */
internal const val ROKID_COMBINED_BYTES = 47

internal fun verticalFov(diagonal: Float, width: Int = 1920, height: Int = 1080): Float {
    val aspect = width.toDouble() / height
    return Math.toDegrees(2 * atan(tan(Math.toRadians(diagonal.toDouble()) / 2) / sqrt(1 + aspect * aspect))).toFloat()
}

internal class Report(private val data: ByteArray) {
    fun u8(offset: Int): Int = data[offset].toInt() and 255
    fun u16(offset: Int): Int = u8(offset) or (u8(offset + 1) shl 8)
    fun u32(offset: Int): Long = u16(offset).toLong() or (u16(offset + 2).toLong() shl 16)
    fun i64(offset: Int): Long = u32(offset) or (u32(offset + 4) shl 32)
    fun f32(offset: Int): Float = Float.fromBits(u32(offset).toInt())
    fun vector(offset: Int): Vector3 = Vector3(f32(offset), f32(offset + 4), f32(offset + 8))
}

internal object VitureV2 {
    private const val ACK_IMU = 0x2301
    private const val REPORT_DISPLAY = 0x5141
    private const val REPORT_POSE = 0x7308

    sealed interface Event {
        data class Ack(val accepted: Boolean) : Event
        data class DisplayMode(val mode: GlassesDisplayMode) : Event
        data class Pose(val tick: Long, val orientation: Quaternion) : Event
    }

    fun start(): ByteArray = byteArrayOf(0x10, 0, 1, 3, 2, 0, 3, 0, 1, 2)
    fun stop(): ByteArray = byteArrayOf(0x10, 0, 1, 3, 2, 0, 0, 0, 0, 0)
    fun queryDisplay(): ByteArray = byteArrayOf(0x10, 0, 0x41, 0x31, 0, 0, 0, 0)

    fun parse(bytes: ByteArray, length: Int): Event? {
        if (length !in 8..minOf(REPORT_BYTES, bytes.size)) return null
        val r = Report(bytes)
        if (r.u16(0) != 0x0010) return null
        val payloadLength = r.u16(4)
        if (payloadLength > length - 8) return null
        var checksum = 0
        for (i in 8 until 8 + payloadLength) checksum += r.u8(i)
        if (checksum != r.u16(6)) return null
        return when (r.u16(2)) {
            ACK_IMU -> if (payloadLength == 1) Event.Ack(r.u8(8) == 0) else null
            REPORT_DISPLAY -> {
                if (payloadLength < 2 || r.u8(8) != 0) return null
                Event.DisplayMode(when (r.u8(9)) {
                    0x31, 0x33, 0x34 -> GlassesDisplayMode.MONO
                    0x32, 0x35 -> GlassesDisplayMode.SIDE_BY_SIDE
                    else -> GlassesDisplayMode.UNKNOWN
                })
            }
            REPORT_POSE -> {
                if (payloadLength != 24) return null
                // Protocol is WXYZ. The original compatible renderer uses these Y-up axes directly.
                val orientation = Quaternion(r.f32(20), r.f32(24), r.f32(28), r.f32(16)).normalized()
                    ?: return null
                Event.Pose(r.u32(12), orientation)
            }
            else -> null
        }
    }
}

internal data class ImuSample(val tick: Long, val acceleration: Vector3, val rotationRate: Vector3)

internal object RayNeoAir {
    const val GET_INFO = 0
    const val OPEN_IMU = 1
    const val CLOSE_IMU = 2
    const val AIR_4_PRO_BOARD = 0x3A

    data class DeviceInfo(val board: Int, val mode: GlassesDisplayMode)

    fun command(command: Int): ByteArray = ByteArray(REPORT_BYTES).apply {
        this[0] = 0x66
        this[1] = command.toByte()
    }

    /** Air byte 2 is the packet length. GT byte 2 carries its board ID, so GT packets must be complete. */
    private fun packet(bytes: ByteArray, length: Int, kind: Int, minimum: Int, gt: Boolean = false): Report? {
        if (length !in minimum..minOf(REPORT_BYTES, bytes.size) || gt && length != REPORT_BYTES) return null
        val report = Report(bytes)
        return report.takeIf { it.u8(0) == 0x99 && it.u8(1) == kind && (gt || it.u8(2) in minimum..length) }
    }

    fun acknowledges(bytes: ByteArray, length: Int, command: Int, gt: Boolean = false): Boolean =
        packet(bytes, length, 0xC8, 9, gt)?.u8(8) == command

    fun deviceInfo(bytes: ByteArray, length: Int): DeviceInfo? {
        val r = packet(bytes, length, 0xC8, 44)?.takeIf { it.u8(8) == GET_INFO } ?: return null
        val mode = when (r.u8(43)) {
            0 -> GlassesDisplayMode.MONO
            1 -> GlassesDisplayMode.SIDE_BY_SIDE
            else -> GlassesDisplayMode.UNKNOWN
        }
        return DeviceInfo(r.u8(21), mode)
    }

    fun sample(bytes: ByteArray, length: Int, gt: Boolean = false): ImuSample? {
        val r = packet(bytes, length, 0x65, 56, gt) ?: return null
        return ImuSample(r.u32(40), r.vector(4), r.vector(16) * (PI.toFloat() / 180f))
    }
}

internal enum class RokidDisplayMode(val layout: GlassesDisplayMode, val stereoHeight: Int? = null) {
    UNKNOWN(GlassesDisplayMode.UNKNOWN),
    MONO(GlassesDisplayMode.MONO),
    SBS_1080(GlassesDisplayMode.SIDE_BY_SIDE, 1080),
    SBS_1200(GlassesDisplayMode.SIDE_BY_SIDE, 1200);

    companion object {
        fun fromReport(value: Int, max: Boolean): RokidDisplayMode = when (value) {
            0, 3 -> MONO
            1 -> SBS_1080
            4, 5 -> if (max) SBS_1200 else UNKNOWN
            else -> UNKNOWN
        }
    }
}

/** [shortCombined] accepts Max 2 combined reports that end after the documented fields. */
internal class RokidReports(private val shortCombined: Boolean = false) {
    data class Part(val tick: Long, val value: Vector3)

    private var acceleration: Part? = null
    private var gyro: Part? = null

    fun sample(bytes: ByteArray, length: Int): ImuSample? {
        if (bytes.size < REPORT_BYTES || length > REPORT_BYTES) return null
        val combinedMinimum = if (shortCombined) ROKID_COMBINED_BYTES else REPORT_BYTES
        val r = Report(bytes)
        return when (r.u8(0)) {
            17 -> if (length < combinedMinimum) null
                else ImuSample(r.i64(1), r.vector(9), r.vector(21)).takeIf { it.tick >= 0 }
            4 -> {
                if (length != REPORT_BYTES) return null
                val sample = Part(r.i64(9), r.vector(21)).takeIf { it.tick >= 0 } ?: return null
                when (r.u8(1)) {
                    1 -> acceleration = sample
                    2 -> gyro = sample
                    else -> return null
                }
                val a = acceleration ?: return null
                val g = gyro ?: return null
                if (a.tick != g.tick) return null
                acceleration = null
                gyro = null
                // Both layouts use the fusion clock in nanoseconds. Match the Air split-report
                // microsecond clock to the Max combined-report nanosecond clock.
                if (a.tick <= Long.MAX_VALUE / 1000L) ImuSample(a.tick * 1000L, a.value, g.value) else null
            }
            else -> null
        }
    }
}

/** Gravity-stabilized gyro integration. Heading is relative and can drift. */
internal class InertialOrientation(private val sensorToHead: Quaternion) {
    private var orientation: Quaternion? = null
    private var bias = Vector3.ZERO

    fun update(sample: ImuSample, seconds: Float): Quaternion? {
        val acceleration = sensorToHead.rotate(sample.acceleration)
        val gyro = sensorToHead.rotate(sample.rotationRate)
        val magnitude = acceleration.length()
        val speed = gyro.length()
        if (!magnitude.isFinite() || !speed.isFinite() || magnitude > 80f || speed > 50f) return null
        val gravity = magnitude in 7.8f..11.8f
        if (orientation == null) {
            if (!gravity) return null
            orientation = Quaternion.align(acceleration * (1f / magnitude), Vector3.UP)
        }
        val current = orientation ?: return null
        if (seconds !in 0.0001f..0.1f) return current
        if (abs(magnitude - 9.81f) < 0.8f && speed < 0.06f) {
            bias += (gyro - bias) * (seconds * 0.4f)
        }
        var angular = gyro - bias
        if (gravity) {
            val measuredUp = acceleration * (1f / magnitude)
            val expectedUp = current.inverse().rotate(Vector3.UP)
            angular += measuredUp.cross(expectedUp) * 2f
        }
        val rate = angular.length()
        if (rate > 1e-5f) {
            orientation = (current * Quaternion.axisAngle(angular * (1f / rate), rate * seconds)).normalized()
                ?: return null
        }
        return orientation
    }
}

/** Serial device counter for ordering. The anchor time always comes from the host clock. */
internal class DeviceTicks(private val wrapsAt32Bits: Boolean) {
    private var tick = -1L
    private var validAt = 0L

    fun advance(value: Long, nowNanos: Long): Long? {
        if (value == tick) return null
        val first = tick == -1L || nowNanos - validAt > PoseTimeline.STALE_NANOS
        val delta = when {
            first -> 0L
            wrapsAt32Bits -> (value - tick) and 0xFFFF_FFFFL
            else -> value - tick
        }
        if (!first && (delta <= 0 || wrapsAt32Bits && delta >= 0x8000_0000L)) return null
        tick = value
        validAt = nowNanos
        return delta
    }
}
