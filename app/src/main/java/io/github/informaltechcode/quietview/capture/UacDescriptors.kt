// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.capture

@ConsistentCopyVisibility
data class AudioMode internal constructor(
    val sampleRate: Int,
    val channels: Int,
    val bitsPerSample: Int,
    val subframeBytes: Int,
    internal val interfaceId: Int,
    internal val alternate: Int,
    internal val endpoint: Int,
    internal val packetBytes: Int,
    internal val serviceInterval: Int,
    internal val rateControl: Boolean,
    internal val clockId: Int,
    internal val controlInterfaceId: Int,
) {
    val minimumReadBytes: Int get() = packetBytes * AUDIO_PACKETS_PER_REQUEST
    val bytesPerSampleFrame: Int get() = channels * subframeBytes
}

internal const val AUDIO_PACKETS_PER_REQUEST = 8

internal object UacDescriptors {
    private const val USB_AUDIO = 1
    private const val CONTROL = 1
    private const val STREAMING = 2
    private const val UAC1 = 0
    private const val UAC2 = 0x20
    private val captureTerminals = setOf(0x0602, 0x0603, 0x0605, 0x0607)
    private val preferredRates = listOf(48_000, 44_100)

    fun parse(bytes: ByteArray, activeConfiguration: Int): List<AudioMode> {
        if (bytes.size > 65_535) return emptyList()
        val controls = mutableListOf<Control>()
        val associations = mutableListOf<IntRange>()
        val streams = mutableListOf<Stream>()
        var inConfiguration = false
        var currentControl: Control? = null
        var currentStream: Stream? = null
        var endpoint: Endpoint? = null
        var previousKind = -1
        var offset = 0
        while (offset + 2 <= bytes.size) {
            val length = bytes.u8(offset)
            if (length < 2 || length > bytes.size - offset) return emptyList()
            val kind = bytes.u8(offset + 1)
            val precedingEndpoint = endpoint
            endpoint = null
            when (kind) {
                2 -> {
                    if (length < 9) return emptyList()
                    inConfiguration = bytes.u8(offset + 5) == activeConfiguration
                    currentControl = null
                    currentStream = null
                }
                11 -> if (inConfiguration && length >= 8 && bytes.u8(offset + 4) == USB_AUDIO && bytes.u8(offset + 6) == UAC2) {
                    val first = bytes.u8(offset + 2)
                    val count = bytes.u8(offset + 3)
                    if (count > 1 && first + count <= 256) associations.add(first until first + count)
                }
                4 -> {
                    if (length < 9) return emptyList()
                    currentControl = null
                    currentStream = null
                    if (inConfiguration && bytes.u8(offset + 5) == USB_AUDIO) {
                        val id = bytes.u8(offset + 2)
                        val alternate = bytes.u8(offset + 3)
                        val protocol = bytes.u8(offset + 7)
                        if (protocol == UAC1 || protocol == UAC2) {
                            when (bytes.u8(offset + 6)) {
                                CONTROL -> if (alternate == 0) currentControl = Control(id, protocol).also(controls::add)
                                STREAMING -> if (alternate != 0) currentStream = Stream(id, alternate, protocol).also(streams::add)
                            }
                        }
                    }
                }
                5 -> {
                    val stream = currentStream
                    if (stream != null && length >= 7) {
                        val address = bytes.u8(offset + 2)
                        val attributes = bytes.u8(offset + 3)
                        val packet = bytes.u16(offset + 4)
                        val batches = 1 + (packet ushr 11 and 3)
                        val packetBytes = (packet and 0x7ff) * batches
                        val interval = bytes.u8(offset + 6)
                        val usage = attributes ushr 4 and 3
                        if (address in 0x81..0x8f && (attributes and 3) == 1 && (usage == 0 || usage == 2) &&
                            packetBytes in 1..4096 && interval in 1..8 && batches <= 3 && packet and 0xe000 == 0
                        ) endpoint = Endpoint(address, packetBytes, interval).also(stream.endpoints::add)
                    }
                }
                48 -> if (previousKind == 5 && length >= 6) precedingEndpoint?.let {
                    val serviceBytes = bytes.u16(offset + 4)
                    it.packetBytes = if (serviceBytes in 1..4096) serviceBytes else 0
                    endpoint = it // Class-specific endpoint attributes may follow the companion.
                }
                36 -> if (length >= 3) {
                    val control = currentControl
                    val stream = currentStream
                    when {
                        control != null -> parseControl(bytes, offset, length, control)
                        stream != null -> parseStream(bytes, offset, length, stream)
                    }
                }
                37 -> if (length >= 4 && bytes.u8(offset + 2) == 1) {
                    precedingEndpoint?.rateControl = bytes.u8(offset + 3) and 1 != 0
                }
            }
            previousKind = kind
            offset += length
        }
        if (offset != bytes.size) return emptyList()
        val modes = streams.mapNotNull { stream ->
            val control = controls.singleOrNull {
                it.protocol == stream.protocol && if (stream.protocol == UAC1) stream.id in it.streamingIds
                else associations.count { range -> stream.id in range && it.id in range } == 1
            } ?: return@mapNotNull null
            if (!control.valid || !stream.pcm || stream.channels !in 1..2 ||
                !((stream.bits == 16 && stream.subframe == 2) || (stream.bits == 24 && stream.subframe in 3..4))
            ) return@mapNotNull null
            val output = control.units[stream.terminal] as? Output ?: return@mapNotNull null
            if (output.type != 0x0101 || physicalInput(control, output.source) !in captureTerminals) return@mapNotNull null
            val endpointData = stream.endpoints.singleOrNull()?.takeIf { it.packetBytes > 0 } ?: return@mapNotNull null
            val rates = when (stream.protocol) {
                UAC2 -> if (output.clock in control.readableClocks) listOf(0) else return@mapNotNull null
                UAC1 -> if (endpointData.rateControl) stream.rates else listOfNotNull(stream.fixedRate)
                else -> return@mapNotNull null
            }
            if (rates.isEmpty()) return@mapNotNull null
            val identity = Pair(stream.id, stream.terminal)
            identity to rates.map {
                AudioMode(
                    it, stream.channels, stream.bits, stream.subframe, stream.id, stream.alternate, endpointData.address,
                    endpointData.packetBytes, endpointData.interval, endpointData.rateControl && stream.protocol == UAC1,
                    output.clock, control.id,
                )
            }
        }
        if (modes.map { it.first }.distinct().size != 1) return emptyList()
        return modes.flatMap { it.second }.distinct().sortedWith(compareByDescending<AudioMode> { it.channels }
            .thenByDescending { it.sampleRate }.thenBy { it.bitsPerSample }.thenBy { it.packetBytes })
    }

    private fun parseControl(bytes: ByteArray, offset: Int, length: Int, control: Control) {
        when (bytes.u8(offset + 2)) {
            1 -> if (control.protocol == UAC1 && length >= 8) {
                val count = bytes.u8(offset + 7)
                if (count <= length - 8) repeat(count) { control.streamingIds.add(bytes.u8(offset + 8 + it)) }
            }
            2 -> if (length >= 8) control.add(bytes.u8(offset + 3), Input(bytes.u16(offset + 4)))
            3 -> if (length >= 9 && (control.protocol == UAC1 || length >= 12)) {
                control.add(bytes.u8(offset + 3), Output(
                    bytes.u16(offset + 4), bytes.u8(offset + 7),
                    if (control.protocol == UAC2) bytes.u8(offset + 8) else 0,
                ))
            }
            6 -> if (length >= 5) control.add(bytes.u8(offset + 3), Feature(bytes.u8(offset + 4)))
            10 -> if (length >= 8 && control.protocol == UAC2 && (bytes.u8(offset + 5) and 3) in listOf(1, 3)) {
                val id = bytes.u8(offset + 3)
                control.add(id, Clock)
                control.readableClocks.add(id)
            }
        }
    }

    private fun parseStream(bytes: ByteArray, offset: Int, length: Int, stream: Stream) {
        when (bytes.u8(offset + 2)) {
            1 -> if (stream.protocol == UAC1 && length >= 7) {
                stream.terminal = bytes.u8(offset + 3)
                stream.pcm = bytes.u16(offset + 5) == 1
            } else if (stream.protocol == UAC2 && length >= 16) {
                stream.terminal = bytes.u8(offset + 3)
                stream.pcm = bytes.u8(offset + 5) == 1 && bytes.u32(offset + 6) == 1L
                stream.channels = bytes.u8(offset + 10)
            }
            2 -> if (length >= 6 && bytes.u8(offset + 3) == 1) {
                if (stream.protocol == UAC1 && length >= 8) {
                    stream.channels = bytes.u8(offset + 4)
                    stream.subframe = bytes.u8(offset + 5)
                    stream.bits = bytes.u8(offset + 6)
                    val count = bytes.u8(offset + 7)
                    if (count == 0 && length >= 14) {
                        val min = bytes.u24(offset + 8)
                        val max = bytes.u24(offset + 11)
                        stream.rates = preferredRates.filter { it in min..max }
                        if (min == max) stream.fixedRate = stream.rates.singleOrNull()
                    } else if (count in 1..(length - 8) / 3) {
                        val rates = List(count) { bytes.u24(offset + 8 + it * 3) }.distinct()
                        stream.rates = preferredRates.filter { it in rates }
                        if (rates.size == 1) stream.fixedRate = stream.rates.singleOrNull()
                    }
                } else if (stream.protocol == UAC2) {
                    stream.subframe = bytes.u8(offset + 4)
                    stream.bits = bytes.u8(offset + 5)
                }
            }
        }
    }

    private fun physicalInput(control: Control, source: Int): Int? {
        val seen = mutableSetOf<Int>()
        var id = source
        while (seen.add(id)) {
            when (val unit = control.units[id]) {
                is Input -> return unit.type
                is Feature -> id = unit.source
                else -> return null
            }
        }
        return null
    }

    private class Stream(val id: Int, val alternate: Int, val protocol: Int) {
        var terminal = 0
        var pcm = false
        var channels = 0
        var bits = 0
        var subframe = 0
        var rates = emptyList<Int>()
        var fixedRate: Int? = null
        val endpoints = mutableListOf<Endpoint>()
    }

    private class Endpoint(val address: Int, var packetBytes: Int, val interval: Int) { var rateControl = false }

    private class Control(val id: Int, val protocol: Int) {
        val streamingIds = mutableSetOf<Int>()
        val units = mutableMapOf<Int, Unit>()
        val readableClocks = mutableSetOf<Int>()
        var valid = true

        fun add(id: Int, unit: Unit) {
            if (id == 0 || units.put(id, unit) != null) valid = false
        }
    }

    private sealed interface Unit
    private data class Input(val type: Int) : Unit
    private data class Output(val type: Int, val source: Int, val clock: Int) : Unit
    private data class Feature(val source: Int) : Unit
    private data object Clock : Unit
    private fun ByteArray.u24(offset: Int): Int = u16(offset) or (u8(offset + 2) shl 16)
}
