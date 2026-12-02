// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.capture

import android.hardware.usb.UsbDevice
import kotlin.math.abs

enum class VideoFormat { MJPEG, YUY2 }

internal data class VideoEndpoint(
    val alternate: Int,
    val address: Int,
    val transferType: Int,
    val bytesPerService: Int,
)

@ConsistentCopyVisibility
data class VideoMode internal constructor(
    val format: VideoFormat,
    val width: Int,
    val height: Int,
    val interval100ns: Int,
    internal val interfaceNumber: Int,
    internal val controlInterfaceId: Int,
    internal val singleControlStream: Boolean,
    internal val formatIndex: Int,
    internal val frameIndex: Int,
    internal val maximumFrameBytes: Int,
    internal val uvcVersion: Int,
    internal val clockHz: Long,
    internal val endpoints: List<VideoEndpoint>,
    val pixelAspect: Float,
    val bt709: Boolean,
) {
    val frameRate: Double get() = 10_000_000.0 / interval100ns
    internal val frameIntervalNanos: Long get() = interval100ns * 100L
    internal val decodedBytes: Long get() = width.toLong() * height * if (format == VideoFormat.MJPEG) 4 else 2
    internal fun reservedBytes(frameCapacity: Int): Long = frameCapacity * 3L + decodedBytes * 3 + 8L * 1024 * 1024
}

internal object UvcDescriptors {
    private const val VIDEO = 14
    private const val VIDEO_CONTROL = 1
    private const val VIDEO_STREAMING = 2
    private const val SPECIFIC_INTERFACE = 36
    private const val MAX_DESCRIPTOR_BYTES = 65_535
    private const val MAX_FRAME_BYTES = 18 * 1024 * 1024
    private val yuy2Guid = byteArrayOf(
        0x59, 0x55, 0x59, 0x32, 0x00, 0x00, 0x10, 0x00,
        0x80.toByte(), 0x00, 0x00, 0xaa.toByte(), 0x00, 0x38, 0x9b.toByte(), 0x71,
    )

    fun isCameraDevice(device: UsbDevice): Boolean {
        val glasses = when (device.vendorId) {
            0x35ca, 0x3318 -> true
            0x0c45 -> device.productId == 0x636b
            0x1bbb, 0x3941 -> device.productId == 0xaf50
            0x04d2 -> device.productId == 0x162f || device.productId == 0x2002
            else -> false
        }
        if (glasses) return false
        return (0 until device.interfaceCount).any {
            val usbInterface = device.getInterface(it)
            usbInterface.interfaceClass == VIDEO && usbInterface.interfaceSubclass == VIDEO_STREAMING
        } || (0 until device.configurationCount).any { configuration ->
            val config = device.getConfiguration(configuration)
            (0 until config.interfaceCount).any {
                val usbInterface = config.getInterface(it)
                usbInterface.interfaceClass == VIDEO && usbInterface.interfaceSubclass == VIDEO_STREAMING
            }
        }
    }

    internal fun parse(raw: ByteArray, activeConfiguration: Int): List<VideoMode> {
        if (raw.size > MAX_DESCRIPTOR_BYTES) return emptyList()
        val parsed = linkedMapOf<Int, Stream>()
        val controls = mutableMapOf<Int, Control>()
        val ambiguousControls = mutableSetOf<Int>()
        var configured = false
        var interfaceNumber = -1
        var alternate = -1
        var interfaceClass = -1
        var interfaceSubclass = -1
        var lastEndpoint: VideoEndpoint? = null
        var format: VideoFormat? = null
        var formatIndex = 0
        var offset = 0
        while (offset + 2 <= raw.size) {
            val size = raw.u8(offset)
            if (size < 2 || size > raw.size - offset) return emptyList()
            val type = raw.u8(offset + 1)
            val precedingEndpoint = lastEndpoint
            lastEndpoint = null
            if (type == 2) {
                if (size < 9) return emptyList()
                configured = raw.u8(offset + 5) == activeConfiguration
                interfaceNumber = -1
                interfaceClass = -1
            }
            if (configured) {
                when (type) {
                    4 -> {
                        if (size < 9) return emptyList()
                        interfaceNumber = raw.u8(offset + 2)
                        alternate = raw.u8(offset + 3)
                        interfaceClass = raw.u8(offset + 5)
                        interfaceSubclass = raw.u8(offset + 6)
                        format = null
                        formatIndex = 0
                    }
                    5 -> if (interfaceClass == VIDEO && interfaceSubclass == VIDEO_STREAMING && size >= 7) {
                        val address = raw.u8(offset + 2)
                        val kind = raw.u8(offset + 3) and 3
                        val packet = raw.u16(offset + 4)
                        val batches = 1 + (packet ushr 11 and 3)
                        val length = (packet and 0x7ff) * batches
                        if (address and 0x80 != 0 && address and 0x0f != 0 && (kind == 1 || kind == 2) &&
                            length in 1..3072 && batches <= 3 && packet and 0xe000 == 0
                        ) {
                            val endpoint = VideoEndpoint(alternate, address, kind, length)
                            parsed.getOrPut(interfaceNumber, ::Stream).endpoints.add(endpoint)
                            lastEndpoint = endpoint
                        }
                    }
                    48 -> if (precedingEndpoint?.transferType == 1 && size >= 6) {
                        val bytes = raw.u16(offset + 4)
                        if (bytes in 1..49_152) {
                            val endpoints = parsed.getValue(interfaceNumber).endpoints
                            endpoints[endpoints.lastIndex] = precedingEndpoint.copy(bytesPerService = bytes)
                        }
                    }
                    SPECIFIC_INTERFACE -> if (size >= 3 && interfaceClass == VIDEO && alternate == 0) {
                        val subtype = raw.u8(offset + 2)
                        when (interfaceSubclass) {
                            VIDEO_CONTROL -> if (subtype == 1 && size >= 12) {
                                val count = raw.u8(offset + 11)
                                if (count <= size - 12) {
                                    val control = Control(interfaceNumber, raw.u16(offset + 3), raw.u32(offset + 7), count)
                                    repeat(count) {
                                        val streamId = raw.u8(offset + 12 + it)
                                        val previous = controls.putIfAbsent(streamId, control)
                                        if (previous != null && previous != control) ambiguousControls += streamId
                                    }
                                }
                            }
                            VIDEO_STREAMING -> {
                                val stream = parsed.getOrPut(interfaceNumber, ::Stream)
                                when (subtype) {
                                    1 -> if (size >= 13) stream.endpointAddress = raw.u8(offset + 6)
                                    4, 6, 0x10, 0x12 -> {
                                        format = when {
                                            subtype == 6 && size >= 11 -> VideoFormat.MJPEG
                                            subtype == 4 && size >= 27 && raw.u8(offset + 21) == 16 &&
                                                yuy2Guid.indices.all { raw[offset + 5 + it] == yuy2Guid[it] } -> VideoFormat.YUY2
                                            else -> null
                                        }
                                        formatIndex = if (size >= 4) raw.u8(offset + 3) else 0
                                        val aspect = when (format) {
                                            VideoFormat.MJPEG -> 7
                                            VideoFormat.YUY2 -> 23
                                            null -> -1
                                        }
                                        if (aspect >= 0 && formatIndex > 0) {
                                            val x = raw.u8(offset + aspect)
                                            val y = raw.u8(offset + aspect + 1)
                                            if (x > 0 && y > 0) stream.aspectRatios[formatIndex] = x.toFloat() / y
                                        }
                                    }
                                    5, 7 -> {
                                        val currentFormat = format
                                        if (currentFormat != null && formatIndex > 0 &&
                                            (subtype == 5) == (currentFormat == VideoFormat.YUY2) && stream.frames.size < 1024
                                        ) {
                                            stream.frames.addAll(parseFrame(raw, offset, size, currentFormat, formatIndex))
                                        }
                                    }
                                    0x0d -> if (format != null && formatIndex > 0 && size >= 6) {
                                        stream.matrices[formatIndex] = raw.u8(offset + 5)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            offset += size
        }
        if (offset != raw.size) return emptyList()
        return parsed.flatMap { (interfaceId, stream) ->
            if (interfaceId in ambiguousControls) return@flatMap emptyList()
            val control = controls[interfaceId] ?: return@flatMap emptyList()
            val endpoints = stream.endpoints.filter { it.address == stream.endpointAddress }.distinct()
            if (control.version !in 0x0100..0x01ff || endpoints.isEmpty()) return@flatMap emptyList()
            stream.frames.map { frame ->
                VideoMode(
                    frame.format, frame.width, frame.height, frame.interval100ns, interfaceId, control.interfaceId,
                    control.streamCount == 1, frame.formatIndex,
                    frame.frameIndex, frame.maximumBytes, control.version, control.clockHz, endpoints,
                    stream.aspectRatios[frame.formatIndex]?.let { it * frame.height / frame.width }
                        ?.takeIf { it in 0.25f..4f } ?: 1f,
                    when (stream.matrices[frame.formatIndex]) {
                        1 -> true
                        2, 3, 4, 5 -> false
                        else -> frame.height >= 720
                    },
                )
            }
        }.distinct().sortedWith(compareBy({ it.width }, { it.height }, { it.interval100ns }, { it.format }))
    }

    private fun parseFrame(
        raw: ByteArray, offset: Int, size: Int, format: VideoFormat, formatIndex: Int,
    ): List<Frame> {
        if (size < 26) return emptyList()
        val frameIndex = raw.u8(offset + 3)
        val width = raw.u16(offset + 5)
        val height = raw.u16(offset + 7)
        val pixels = width * height.toLong()
        if (frameIndex == 0 || width !in 1..4096 || height !in 1..4096 || pixels > 8_847_360 ||
            format == VideoFormat.YUY2 && width % 2 != 0
        ) return emptyList()
        val advertised = raw.u32(offset + 17)
        val frameBytes = when (format) {
            VideoFormat.MJPEG -> advertised.takeIf { it in 10..MAX_FRAME_BYTES.toLong() } ?: return emptyList()
            VideoFormat.YUY2 -> {
                val minimum = pixels * 2
                if (advertised == 0L) minimum else advertised.takeIf {
                    it in minimum..minimum + 256L * height && it % height == 0L && it <= MAX_FRAME_BYTES
                } ?: return emptyList()
            }
        }
        val count = raw.u8(offset + 25)
        val intervals = if (count == 0 && size >= 38) {
            val min = raw.u32(offset + 26)
            val max = raw.u32(offset + 30)
            val step = raw.u32(offset + 34)
            if (min == 0L || max < min || step == 0L || min > 10_000_000 || max < 50_000) return emptyList()
            val firstStep = ((50_000L - min).coerceAtLeast(0L) + step - 1) / step
            val lastStep = (minOf(max, 10_000_000L) - min) / step
            if (lastStep < firstStep) return emptyList()
            val standard = listOf(min + firstStep * step, min + lastStep * step, raw.u32(offset + 21), 200_000L, 400_000L, 416_667L)
                .filter { it in min..max && (it - min) % step == 0L }
            // Some cards step in truncated 100 ns units, e.g. 166666, 333332, 499998.
            val nearbyIntervals = listOf(166_667L, 166_833L, 333_333L, 333_667L).map { target ->
                min + ((target - min + step / 2) / step).coerceIn(firstStep, lastStep) * step
            }.filter { nominalCaptureRate(it.toInt()) != null }
            standard + nearbyIntervals
        } else if (count in 1..(size - 26) / 4) {
            List(count) { raw.u32(offset + 26 + it * 4) }
        } else {
            return emptyList()
        }
        return intervals.filter { it in 50_000L..10_000_000L }.distinct().map {
            Frame(format, width, height, it.toInt(), formatIndex, frameIndex, frameBytes.toInt())
        }
    }

    fun balanced(
        modes: List<VideoMode>,
        simultaneousInputs: Int,
        severeThermalPressure: Boolean = false,
        preferText: Boolean = false,
    ): VideoMode? {
        val candidates = modes.filter { it.format == VideoFormat.YUY2 }.ifEmpty { modes }
        val highestAtThirty = candidates.filter { nominalCaptureRate(it.interval100ns) == 30 }
            .minWithOrNull(compareByDescending<VideoMode> { it.width.toLong() * it.height }
                .thenByDescending { it.width }.thenBy { abs(it.frameRate - 30) }
                .thenBy { it.interfaceNumber }.thenBy { it.formatIndex }.thenBy { it.frameIndex })
        if (highestAtThirty != null) return highestAtThirty

        if (preferText && !severeThermalPressure) {
            val textMode = candidates.asSequence()
                .filter { it.width <= 1920 && it.height <= 1080 && it.frameRate <= 31 }
                .maxWithOrNull(compareBy<VideoMode> { it.width * it.height }.thenBy { it.frameRate })
            if (textMode != null) return textMode
        }
        val reduced = severeThermalPressure || simultaneousInputs >= 3
        val maxWidth = if (reduced) 1280 else 1920
        val maxHeight = if (reduced) 720 else 1080
        return candidates.minWithOrNull(compareBy<VideoMode>(
            { it.width > maxWidth || it.height > maxHeight },
            { it.frameRate > 30.1 },
            { abs(maxWidth.toLong() * maxHeight - it.width.toLong() * it.height) },
            { abs(30.0 - it.frameRate) },
        ))
    }

    internal fun automaticBandwidthFallback(
        attempted: VideoMode,
        modes: List<VideoMode>,
        error: Int,
        automatic: Boolean,
    ): VideoMode? {
        if (!automatic || error != USB_BANDWIDTH_ERROR ||
            maxOf(attempted.width, attempted.height) < 3840 || minOf(attempted.width, attempted.height) < 2160
        ) return null
        val portrait = attempted.height > attempted.width
        val width = if (portrait) 1080 else 1920
        val height = if (portrait) 1920 else 1080
        val hd = modes.filter { it.width == width && it.height == height }
        return balanced(hd.filter { it.format == attempted.format }.ifEmpty { hd }, simultaneousInputs = 1)
    }

    private data class Control(val interfaceId: Int, val version: Int, val clockHz: Long, val streamCount: Int)
    private class Stream {
        var endpointAddress = 0
        val endpoints = mutableListOf<VideoEndpoint>()
        val frames = mutableListOf<Frame>()
        val aspectRatios = mutableMapOf<Int, Float>()
        val matrices = mutableMapOf<Int, Int>()
    }

    private data class Frame(
        val format: VideoFormat, val width: Int, val height: Int, val interval100ns: Int,
        val formatIndex: Int, val frameIndex: Int, val maximumBytes: Int,
    )
}

internal fun ByteArray.u8(offset: Int): Int = this[offset].toInt() and 255
internal fun ByteArray.u16(offset: Int): Int = u8(offset) or (u8(offset + 1) shl 8)
internal fun ByteArray.u32(offset: Int): Long = u16(offset).toLong() or (u16(offset + 2).toLong() shl 16)
