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

/**
 * VITURE One, Pro and Luma framing. A frame starts `FF`, a type byte and a CRC-16 (polynomial 0x1021, seed 0)
 * covering every byte from the little-endian length at offset 4 to the end of the payload. The length counts
 * the 12 header bytes before the payload. The message ID sits at offset 14 and the payload starts at offset 18.
 */
internal object VitureMcu {
    const val ENABLE_IMU = 0x0015
    const val IMU_RATE = 0x0018
    const val IMU_RATE_240_HZ = 3
    const val COMMAND_GAP_MILLIS = 60L
    private const val COMMAND = 0xFE
    private const val MOTION = 0xFC
    private const val LENGTH_OFFSET = 4
    private const val PAYLOAD_OFFSET = 18
    private const val COUNTED_HEADER = 12

    private val crcTable = IntArray(256) { index ->
        var crc = index shl 8
        repeat(8) { crc = if (crc and 0x8000 != 0) crc shl 1 xor 0x1021 else crc shl 1 }
        crc and 0xFFFF
    }

    internal fun crc16(bytes: ByteArray, from: Int, until: Int): Int {
        var crc = 0
        for (i in from until until) crc = crc shl 8 and 0xFFFF xor crcTable[crc ushr 8 xor (bytes[i].toInt() and 255)]
        return crc
    }

    fun command(messageId: Int, vararg payload: Int): ByteArray {
        require(PAYLOAD_OFFSET + payload.size <= REPORT_BYTES)
        val frame = ByteArray(REPORT_BYTES)
        fun putU16(offset: Int, value: Int) {
            frame[offset] = value.toByte()
            frame[offset + 1] = (value shr 8).toByte()
        }
        frame[0] = 0xFF.toByte()
        frame[1] = COMMAND.toByte()
        putU16(LENGTH_OFFSET, payload.size + COUNTED_HEADER)
        putU16(14, messageId)
        payload.forEachIndexed { i, value -> frame[PAYLOAD_OFFSET + i] = value.toByte() }
        putU16(2, crc16(frame, LENGTH_OFFSET, PAYLOAD_OFFSET + payload.size))
        return frame
    }

    /** Head orientation from a checked motion frame, or null for any other or damaged frame. */
    fun orientation(bytes: ByteArray, length: Int): Quaternion? {
        if (length !in PAYLOAD_OFFSET..minOf(REPORT_BYTES, bytes.size)) return null
        val r = Report(bytes)
        if (r.u8(0) != 0xFF || r.u8(1) != MOTION) return null
        val counted = r.u16(LENGTH_OFFSET)
        val end = LENGTH_OFFSET + 2 + counted
        if (counted < COUNTED_HEADER || end > length || crc16(bytes, LENGTH_OFFSET, end) != r.u16(2)) return null
        val size = counted - COUNTED_HEADER
        fun f32(offset: Int): Float = Float.fromBits(
            (0 until 4).fold(0) { bits, i -> bits shl 8 or (bytes[PAYLOAD_OFFSET + offset + i].toInt() and 255) },
        )
        if (size >= 36) {
            // Big-endian W, X, Y, Z in X forward, Y left, Z up. Head axes are X right, Y up, Z back.
            val w = f32(20)
            val forward = f32(24)
            val left = f32(28)
            val up = f32(32)
            val norm = sqrt(w * w + forward * forward + left * left + up * up)
            // Only the short format carries Euler angles. Never reinterpret a bad quaternion.
            return if (norm > .9f && norm < 1.1f) Quaternion(-left, up, -forward, w).normalized() else null
        }
        if (size < 12) return null
        val roll = f32(0)
        val pitch = f32(4)
        val yaw = f32(8)
        if (!roll.isFinite() || !pitch.isFinite() || !yaw.isFinite()) return null
        return eulerOrientation(roll, pitch, yaw)
    }

    /** Degrees: yaw about up, then roll about forward, then pitch about left. */
    internal fun eulerOrientation(roll: Float, pitch: Float, yaw: Float): Quaternion {
        fun turn(axis: Vector3, degrees: Float) = Quaternion.axisAngle(axis, Math.toRadians(degrees.toDouble()).toFloat())
        return turn(Vector3(0f, 1f, 0f), yaw) * turn(Vector3(0f, 0f, -1f), roll) * turn(Vector3(-1f, 0f, 0f), pitch)
    }
}

internal data class ImuSample(val tick: Long, val acceleration: Vector3, val rotationRate: Vector3)

/** GT and GT Max gyro readings are unreliable just after OPEN_IMU. Count only fresh motion reports. */
internal class RayNeoMotionClock(gt: Boolean, ackNanos: Long) {
    val readyAt = ackNanos + if (gt) 4_000_000_000L else 0L
    private val ticks = DeviceTicks(wrapsAt32Bits = true)
    private var remaining = if (gt) 150 else 0
    private var started = false

    fun advance(tick: Long, at: Long): Float? {
        val delta = ticks.advance(tick, at) ?: return null
        if (remaining > 0) {
            remaining--
            return null
        }
        if (at < readyAt) return null
        if (started) return delta * 0.0001f
        // Initialize from gravity without integrating over the last discarded interval.
        started = true
        return 0f
    }
}

internal object RayNeoAir {
    const val GET_INFO = 0
    const val OPEN_IMU = 1
    const val CLOSE_IMU = 2
    const val AIR_4_PRO_BOARD = 0x3A
    const val GT_BOARD = 0x40

    /** GT Max sensor axes as head axes: head (X, Y, Z) is sensor (-Y, Z, -X). */
    private val GT_MAX_AXES = Quaternion(-.5f, .5f, .5f, .5f)

    /**
     * Sensor-to-head mount. Air 4 Pro tilts -20° about X and other Air models are unrotated. A GT (board 0x40)
     * tilts -25° about X. Other GT boards (GT Max) permute their axes, then tilt 35° about X.
     */
    fun mount(gt: Boolean, board: Int?): Quaternion {
        fun tilt(degrees: Double) = Quaternion.axisAngle(Vector3(1f, 0f, 0f), Math.toRadians(degrees).toFloat())
        return when {
            gt && board == GT_BOARD -> tilt(-25.0)
            gt -> tilt(35.0) * GT_MAX_AXES
            board == AIR_4_PRO_BOARD -> tilt(-20.0)
            else -> Quaternion.IDENTITY
        }
    }

    /** GT acknowledgments and motion packets carry the board ID in byte 2. */
    fun gtBoard(bytes: ByteArray, length: Int): Int? =
        (packet(bytes, length, 0x65, 56, gt = true) ?: packet(bytes, length, 0xC8, 9, gt = true))?.u8(2)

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
