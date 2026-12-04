// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.capture

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import io.github.informaltechcode.quietview.render.RenderFrame
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Values match USBDEVFS_GET_SPEED, which reports the active link rather than a descriptor version. */
enum class UsbSpeed { UNKNOWN, LOW, FULL, HIGH, WIRELESS, SUPER, SUPER_PLUS }

class UsbStreamException internal constructor(val error: Int, message: String) : IOException(message)

internal const val USB_BANDWIDTH_ERROR = 28 // ENOSPC

/** Valid only for this attachment. Android can assign a different address after reconnect. */
internal val UsbDevice.connectionKey get() = "$deviceName/$vendorId/$productId"

object UvcCapture {
    fun devices(attached: Collection<UsbDevice>): List<UsbDevice> = attached.filter(UvcDescriptors::isCameraDevice)
        .sortedWith(compareBy({ it.productName.orEmpty() }, { it.vendorId }, { it.productId }, { it.deviceName }))

    /** Negotiation is synchronous. On success the session exclusively owns the open USB descriptor. */
    fun open(connection: UsbDeviceConnection, mode: VideoMode, allowKernelHandoff: Boolean = false): UvcSession {
        var handle = 0L
        var reservation = 0L
        try {
            val endpointValues = mode.endpoints.flatMap {
                listOf(it.alternate, it.address, it.transferType, it.bytesPerService)
            }.toIntArray()
            val opened = NativeUsb.openVideo(
                connection.fileDescriptor, mode.interfaceNumber, mode.controlInterfaceId, mode.uvcVersion, mode.formatIndex,
                mode.frameIndex, mode.interval100ns, mode.maximumFrameBytes, endpointValues, allowKernelHandoff,
                mode.singleControlStream,
            )
            if (isUsbError(opened)) throw captureError(-opened.toInt())
            handle = opened
            val frameCapacity = NativeUsb.videoFrameCapacity(handle)
            val requiredBytes = mode.reservedBytes(frameCapacity)
            if (!FrameMemory.reserve(requiredBytes)) throw captureError(12)
            reservation = requiredBytes
            val allocation = NativeUsb.allocateVideoFrame(handle)
            if (allocation < 0) throw captureError(-allocation)
            val clock = NativeUsb.videoClock(handle).takeIf { it in 1_000..200_000_000 } ?: mode.clockHz
            val speed = UsbSpeed.entries.getOrElse(NativeUsb.videoSpeed(handle)) { UsbSpeed.UNKNOWN }
            val session = UvcSession(
                handle, mode, speed, NativeUsb.videoKernelHandoff(handle), clock, frameCapacity, reservation,
            )
            // The native duplicate is now the only reference to this USB file description. A
            // separate audio open has its own file description and completion queue.
            connection.close()
            handle = 0L
            reservation = 0L
            session.start()
            return session
        } catch (failure: Throwable) {
            if (handle != 0L) NativeUsb.closeVideo(handle)
            if (reservation != 0L) FrameMemory.release(reservation)
            throw failure
        }
    }
}

data class CaptureStats(
    val assembledFrames: Long,
    val incompleteFrames: Long,
    val transportErrors: Long,
    val rejectedFrames: Long,
    val decodeFailures: Long,
    val staleFrameDrops: Long,
    val decodedFrames: Long,
    val clockConfidence: ClockConfidence,
    val driftPpm: Double,
    val clockUncertaintyNanos: Long,
    val reservedBytes: Long,
)

class VideoFrame internal constructor(
    private val owner: UvcSession,
    internal val slot: DecodedSlot,
    private val mode: VideoMode,
    override val sequence: Long,
    override val receivedNanos: Long,
    val estimatedNanos: Long,
    val readyNanos: Long,
    val rawPts: Long?,
    val unwrappedPts: Long?,
    val rawScr: Long?,
    val rawSof: Int?,
) : RenderFrame {
    override val width: Int get() = mode.width
    override val height: Int get() = mode.height
    override val bitmap: Bitmap? get() = slot.bitmap
    override val yuy2: ByteBuffer? get() = slot.raw?.asReadOnlyBuffer()
    override val pixelAspect: Float get() = mode.pixelAspect
    override val bt709: Boolean get() = mode.bt709

    /** Release exactly once per acquisition, after all synchronous texture uploads finish. */
    override fun close() = owner.release(slot)
}

internal class DecodedSlot {
    var users = 0
    var bitmap: Bitmap? = null
    var raw: ByteBuffer? = null

    fun discard() {
        bitmap?.recycle()
        bitmap = null
        raw = null
    }
}

class UvcSession internal constructor(
    private var nativeHandle: Long,
    val mode: VideoMode,
    val speed: UsbSpeed,
    val kernelHandoff: Boolean,
    clockHz: Long,
    private val frameCapacity: Int,
    private val reservation: Long,
) : Closeable {
    private val nativeLock = Any()
    private val frameLock = Object()
    private val closed = AtomicBoolean(false)
    private val workers = AtomicInteger(2)
    private val terminated = CountDownLatch(1)
    private var encodedSlots = Array(2) { EncodedSlot(frameCapacity) }
    private val decodedSlots = Array(3) { DecodedSlot() }
    private val clock = FrameClock(clockHz, mode.frameIntervalNanos)
    private val staleNanos = (mode.frameIntervalNanos * 4).coerceIn(200_000_000L, 4_000_000_000L)

    private var nativeFinalStats = LongArray(3)
    private var pending: EncodedSlot? = null
    private var newest: VideoFrame? = null
    private var decoding: DecodedSlot? = null
    private var rejected = 0L
    private var decodeFailures = 0L
    private var dropped = 0L
    private var decoded = 0L
    private var clockConfidence = ClockConfidence.ARRIVAL
    private var driftPpm = 0.0
    private var clockUncertainty = mode.frameIntervalNanos
    private var released = false

    @Volatile var failure: String? = null
        private set
    @Volatile internal var failureCode: Int? = null
        private set

    internal fun start() {
        var decoderStarted = false
        try {
            Thread(::decode, "ScreenDock XR video decode").start()
            decoderStarted = true
            Thread(::transport, "ScreenDock XR USB video").start()
        } catch (failure: Throwable) {
            close()
            synchronized(nativeLock) {
                NativeUsb.closeVideo(nativeHandle)
                nativeHandle = 0L
            }
            if (!decoderStarted) workerStopped()
            workerStopped()
            throw failure
        }
    }

    fun latest(nowNanos: Long = System.nanoTime()): VideoFrame? = synchronized(frameLock) {
        val frame = newest
        if (closed.get() || frame == null || nowNanos - frame.receivedNanos > staleNanos) return@synchronized null
        frame.slot.users++
        frame
    }

    fun hasRecentFrame(nowNanos: Long = System.nanoTime()): Boolean = synchronized(frameLock) {
        !closed.get() && newest?.let { nowNanos - it.receivedNanos <= staleNanos } == true
    }

    internal fun hasDecodedFrame(): Boolean = synchronized(frameLock) { decoded > 0 }

    fun statistics(): CaptureStats {
        val native = synchronized(nativeLock) {
            if (nativeHandle == 0L) nativeFinalStats else NativeUsb.videoStats(nativeHandle)
        }
        return synchronized(frameLock) {
            CaptureStats(
                native[0], native[1], native[2], rejected, decodeFailures, dropped, decoded,
                clockConfidence, driftPpm, clockUncertainty, reservation,
            )
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        synchronized(nativeLock) {
            if (nativeHandle != 0L) NativeUsb.stopVideo(nativeHandle)
        }
        synchronized(frameLock) {
            newest = null
            pending = null
            decodedSlots.filter { it.users == 0 && it !== decoding }.forEach(DecodedSlot::discard)
            frameLock.notifyAll()
        }
    }

    /** A slot can report release only after the transport has actually closed its native USB handle. */
    internal fun awaitStopped() = terminated.await()

    internal fun release(slot: DecodedSlot) = synchronized(frameLock) {
        check(slot.users > 0)
        slot.users--
        if (closed.get() && slot.users == 0) slot.discard()
        releaseReservationIfDone()
    }

    @Suppress("unused") // Called by the USB worker through JNI. The native buffer is borrowed.
    private fun nativeFrame(buffer: ByteBuffer, length: Int, received: Long, pts: Long, scr: Long, sof: Int, sequence: Long) {
        if (closed.get() || length !in 1..frameCapacity) return
        val target = synchronized(frameLock) {
            val queued = pending
            if (queued != null) {
                dropped++
                pending = null
                queued
            } else {
                encodedSlots.firstOrNull { !it.busy }?.also { it.busy = true }
            }
        } ?: return

        buffer.position(0)
        buffer.get(target.bytes, 0, length)
        target.length = length
        target.sequence = sequence
        target.received = received
        target.estimate = clock.observe(pts, received)
        target.pts = pts
        target.unwrappedPts = clock.lastUnwrappedPts
        target.scr = scr
        target.sof = sof
        synchronized(frameLock) {
            if (closed.get()) {
                target.busy = false
                return
            }
            clockConfidence = clock.confidence
            driftPpm = clock.driftPpm
            clockUncertainty = clock.uncertaintyNanos
            pending = target
            frameLock.notifyAll()
        }
    }

    private fun transport() {
        try {
            val result = NativeUsb.runVideo(nativeHandle, this)
            if (result < 0 && !closed.get()) {
                failureCode = -result
                failure = captureError(-result).message
            }
        } catch (error: RuntimeException) {
            if (!closed.get()) failure = "The USB video stream stopped unexpectedly."
        } catch (error: OutOfMemoryError) {
            if (!closed.get()) failure = captureError(12).message
        } finally {
            close()
            synchronized(nativeLock) {
                try {
                    nativeFinalStats = NativeUsb.videoStats(nativeHandle)
                } catch (_: OutOfMemoryError) {
                    // Releasing the native USB interface is more important than retaining counters.
                } finally {
                    NativeUsb.closeVideo(nativeHandle)
                    nativeHandle = 0L
                }
            }
            workerStopped()
        }
    }

    private fun decode() {
        try {
            val options = BitmapFactory.Options().apply {
                inMutable = true
                inScaled = false
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inTempStorage = ByteArray(16 * 1024)
            }
            while (!closed.get()) {
                val encoded: EncodedSlot
                val output: DecodedSlot?
                synchronized(frameLock) {
                    while (pending == null && !closed.get()) frameLock.wait()
                    if (closed.get()) return
                    encoded = checkNotNull(pending)
                    pending = null
                    output = decodedSlots.firstOrNull { it.users == 0 && it !== newest?.slot }
                    decoding = output
                    if (output == null) {
                        dropped++
                        encoded.busy = false
                    }
                }
                if (output == null) continue

                val result = when (mode.format) {
                    VideoFormat.MJPEG -> decodeJpeg(encoded, output, options)
                    VideoFormat.YUY2 -> decodeRaw(encoded, output)
                }
                synchronized(frameLock) {
                    decoding = null
                    if (closed.get()) {
                        output.discard()
                    } else if (result == DecodeResult.MALFORMED) {
                        rejected++
                    } else if (result == DecodeResult.FAILED) {
                        decodeFailures++
                    } else {
                        val ready = System.nanoTime()
                        if (ready - encoded.received <= staleNanos) {
                            newest = VideoFrame(
                                this, output, mode, encoded.sequence, encoded.received, encoded.estimate, ready,
                                encoded.pts.takeIf { it >= 0 }, encoded.unwrappedPts,
                                encoded.scr.takeIf { it >= 0 }, encoded.sof.takeIf { it >= 0 },
                            )
                            decoded++
                        } else {
                            dropped++
                        }
                    }
                    encoded.busy = false
                }
            }
        } catch (failure: OutOfMemoryError) {
            this.failure = captureError(12).message
            close()
        } catch (failure: InterruptedException) {
            Thread.currentThread().interrupt()
            close()
        } catch (failure: RuntimeException) {
            this.failure = "The video decoder stopped unexpectedly."
            close()
        } finally {
            synchronized(frameLock) {
                decoding?.discard()
                decoding = null
            }
            workerStopped()
        }
    }

    private fun decodeJpeg(frame: EncodedSlot, output: DecodedSlot, options: BitmapFactory.Options): DecodeResult {
        val length = validatedJpegSize(frame.bytes, frame.length, mode.width, mode.height)
        if (length == 0) return DecodeResult.MALFORMED
        options.inBitmap = output.bitmap
        val bitmap = try {
            BitmapFactory.decodeByteArray(frame.bytes, 0, length, options)
        } catch (invalid: IllegalArgumentException) {
            return DecodeResult.FAILED
        } finally {
            options.inBitmap = null
        } ?: return DecodeResult.FAILED
        if (bitmap.width != mode.width || bitmap.height != mode.height) {
            if (bitmap !== output.bitmap) bitmap.recycle()
            return DecodeResult.MALFORMED
        }
        if (output.bitmap !== bitmap) output.bitmap?.recycle()
        output.bitmap = bitmap
        return DecodeResult.READY
    }

    private fun decodeRaw(frame: EncodedSlot, output: DecodedSlot): DecodeResult {
        val row = mode.width * 2
        val stride = frame.length / mode.height
        if (frame.length % mode.height != 0 || stride !in row..row + 256) return DecodeResult.MALFORMED
        val packed = output.raw ?: ByteBuffer.allocateDirect(row * mode.height).also { output.raw = it }
        packed.clear()
        if (stride == row) {
            packed.put(frame.bytes, 0, frame.length)
        } else {
            repeat(mode.height) { packed.put(frame.bytes, it * stride, row) }
        }
        packed.flip()
        return DecodeResult.READY
    }

    private fun workerStopped() {
        if (workers.decrementAndGet() == 0) {
            synchronized(frameLock) {
                encodedSlots = emptyArray()
                releaseReservationIfDone()
            }
            terminated.countDown()
        }
    }

    private fun releaseReservationIfDone() {
        if (!released && workers.get() == 0 && decodedSlots.none { it.users != 0 }) {
            released = true
            FrameMemory.release(reservation)
        }
    }

    private enum class DecodeResult { READY, MALFORMED, FAILED }

    private class EncodedSlot(size: Int) {
        val bytes = ByteArray(size)
        var busy = false
        var length = 0
        var sequence = 0L
        var received = 0L
        var estimate = 0L
        var pts = -1L
        var unwrappedPts: Long? = null
        var scr = -1L
        var sof = -1
    }
}

/** Reject unexpected dimensions and obvious truncation before calling the platform JPEG decoder. */
internal fun validatedJpegSize(bytes: ByteArray, length: Int, width: Int, height: Int): Int {
    if (length !in 10..bytes.size || bytes.u8(0) != 255 || bytes.u8(1) != 216) return 0
    var end = length
    while (end > maxOf(10, length - 512) && bytes.u8(end - 1) == 0) end--
    if (bytes.u8(end - 2) != 255 || bytes.u8(end - 1) != 217) return 0
    var cursor = 2
    var matchedSize = false
    repeat(256) {
        if (cursor >= end - 4 || bytes.u8(cursor++) != 255) return 0
        while (cursor < end - 4 && bytes.u8(cursor) == 255) cursor++
        val marker = bytes.u8(cursor++)
        if (marker == 0 || marker in 208..217 || cursor > end - 4) return 0
        val segmentLength = bytes.u8(cursor) * 256 + bytes.u8(cursor + 1)
        if (segmentLength < 2 || segmentLength > end - 2 - cursor) return 0
        if (marker in 192..194) {
            if (matchedSize || segmentLength < 11 || bytes.u8(cursor + 2) != 8) return 0
            val actualHeight = bytes.u8(cursor + 3) * 256 + bytes.u8(cursor + 4)
            val actualWidth = bytes.u8(cursor + 5) * 256 + bytes.u8(cursor + 6)
            val components = bytes.u8(cursor + 7)
            if (actualWidth != width || actualHeight != height || components !in 1..3 || segmentLength != 8 + 3 * components) return 0
            matchedSize = true
        }
        if (marker == 218) return if (matchedSize && segmentLength >= 8 && cursor + segmentLength < end - 2) end else 0
        cursor += segmentLength
    }
    return 0
}

internal fun activeConfiguration(connection: UsbDeviceConnection): Int {
    val config = ByteArray(1)
    val received = connection.controlTransfer(0x80, 0x08, 0, 0, config, config.size, 700)
    if (received != 1 || config.u8(0) == 0) throw UsbStreamException(71, "The active USB configuration could not be read.")
    return config.u8(0)
}

internal fun captureError(error: Int): UsbStreamException = UsbStreamException(error, when (error) {
    1, 13 -> "Android denied access to this capture interface."
    12 -> "The video buffer budget is full. Choose a smaller video mode."
    16 -> "The capture interface is busy. Another app or Android may own it."
    19, 108 -> "The capture device was disconnected."
    USB_BANDWIDTH_ERROR -> "There is insufficient USB transfer bandwidth for this mode."
    32 -> "The card stalled the selected video endpoint."
    71 -> "The card returned a USB video protocol error."
    34 -> "The capture card returned a different mode. Choose another advertised mode."
    75 -> "The negotiated video frame exceeds the supported buffer size."
    110 -> "The capture card timed out."
    2001 -> "The Android USB video driver owns this card’s video interface."
    else -> "The USB capture interface could not be started or was interrupted (error $error)."
})

// Android arm64 allocation tags may set the high bit of a valid native handle.
internal fun isUsbError(handle: Long): Boolean = handle in -4095L..0L

private object FrameMemory {
    private const val LIMIT = 224L * 1024 * 1024
    private var reserved = 0L

    @Synchronized fun reserve(bytes: Long): Boolean {
        if (bytes !in 1..LIMIT - reserved) return false
        reserved += bytes
        return true
    }

    @Synchronized fun release(bytes: Long) { reserved -= bytes }
}

internal object NativeUsb {
    init { System.loadLibrary("screendock_xr_usb") }

    external fun openVideo(
        fd: Int, interfaceId: Int, controlInterfaceId: Int, version: Int, format: Int, frame: Int, interval: Int,
        capacity: Int, endpoints: IntArray, allowKernelHandoff: Boolean, singleControlStream: Boolean,
    ): Long
    external fun videoFrameCapacity(handle: Long): Int
    external fun allocateVideoFrame(handle: Long): Int
    external fun videoClock(handle: Long): Long
    external fun videoSpeed(handle: Long): Int
    external fun videoKernelHandoff(handle: Long): Boolean
    external fun runVideo(handle: Long, callback: UvcSession): Int
    external fun stopVideo(handle: Long)
    external fun videoStats(handle: Long): LongArray
    external fun closeVideo(handle: Long)
}
