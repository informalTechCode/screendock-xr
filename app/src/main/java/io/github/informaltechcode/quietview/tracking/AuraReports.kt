// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.tracking

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Bounded TCP framing. A timeout between frames is idle; an incomplete frame stays in the reader. */
internal class AuraFrames(private val input: InputStream) {
    private val header = ByteBuffer.allocate(6)
    private val body = ByteBuffer.allocate(1024)
    private var readingBody = false
    private var startedAt = 0L

    fun next(): Int? {
        try {
            if (!readingBody) {
                fill(header)
                val length = header.getInt(2)
                if (length !in 0..body.capacity()) throw IOException("Invalid Aura report length")
                body.clear()
                body.limit(length)
                readingBody = true
            }
            fill(body)
        } catch (_: SocketTimeoutException) {
            return null
        }
        val command = header.getShort(0).toInt() and 0xffff
        body.flip()
        header.clear()
        readingBody = false
        startedAt = 0L
        return command
    }

    fun sample(command: Int): ImuSample? {
        if (command != 0x2836 || body.limit() != 128) return null
        body.order(ByteOrder.LITTLE_ENDIAN)
        val tick = body.getLong(8)
        if (tick <= 0 || body.getInt(24) != 11) return null
        val gyro = vector(28, 50f) ?: return null
        val acceleration = vector(40, 80f) ?: return null
        return ImuSample(tick, acceleration, gyro)
    }

    fun mode(command: Int, sequence: Int): GlassesDisplayMode? {
        if (command != INPUT_QUERY || body.limit() < 4 || body.order(ByteOrder.BIG_ENDIAN).getInt(0) != sequence) return null
        return when {
            body.limit() == 6 && body.getShort(4).toInt() == 0x2200 -> GlassesDisplayMode.MONO
            body.limit() == 8 && body.getInt(4) == 0x22021000 -> GlassesDisplayMode.MONO
            body.limit() == 8 && body.getInt(4) == 0x22021001 -> GlassesDisplayMode.SIDE_BY_SIDE
            else -> GlassesDisplayMode.UNKNOWN
        }
    }

    fun inputAck(command: Int, sequence: Int): Boolean? {
        if (command != INPUT_SET || body.limit() < 4 || body.order(ByteOrder.BIG_ENDIAN).getInt(0) != sequence) return null
        if (body.limit() == 6 && body.getShort(4).toInt() == 0x2200) return true
        // The optional status is a protobuf uint32. An unrelated or malformed payload is inconclusive.
        val end = body.limit()
        if (end !in 8..12 || body.get(4).toInt() != 0x22 || body.get(5).toInt() != end - 6 ||
            body.get(6).toInt() != 0x08) return null
        var code = 0L
        for (index in 7 until end) {
            val byte = body.get(index).toInt() and 0xff
            if ((byte < 128) != (index == end - 1) || index == 11 && byte > 15) return null
            code = code or ((byte and 0x7f).toLong() shl (7 * (index - 7)))
        }
        // Only the empty successful reply above is verified on Aura.
        return if (code != 0L) false else null
    }

    private fun vector(at: Int, limit: Float): Vector3? {
        val value = Vector3(body.getFloat(at), body.getFloat(at + 4), body.getFloat(at + 8))
        return value.takeIf { it.length() <= limit }
    }

    private fun fill(buffer: ByteBuffer) {
        while (buffer.hasRemaining()) {
            if (startedAt != 0L && System.nanoTime() - startedAt > 450_000_000L) {
                throw IOException("Incomplete Aura frame")
            }
            val count = input.read(buffer.array(), buffer.position(), buffer.remaining())
            if (count < 0) throw EOFException()
            if (count == 0) throw InterruptedIOException("Aura stream made no progress")
            if (startedAt == 0L) startedAt = System.nanoTime()
            buffer.position(buffer.position() + count)
        }
    }

    companion object {
        private const val INPUT_QUERY = 0x2821
        private const val INPUT_SET = 0x2822

        fun modeQuery(sequence: Int): ByteArray = ByteBuffer.allocate(12)
            .putShort(INPUT_QUERY.toShort()).putInt(6).putInt(Int.MIN_VALUE or sequence).putShort(0x1800).array()

        // The two input layouts use one property. Firmware display-timing indices are separate.
        fun setInput(sequence: Int, mode: GlassesDisplayMode): ByteArray {
            require(mode == GlassesDisplayMode.MONO || mode == GlassesDisplayMode.SIDE_BY_SIDE)
            val value = if (mode == GlassesDisplayMode.SIDE_BY_SIDE) 1 else 0
            return ByteBuffer.allocate(14).putShort(INPUT_SET.toShort()).putInt(8)
                .putInt(Int.MIN_VALUE or sequence).putInt(0x1a020800 or value).array()
        }
    }
}
