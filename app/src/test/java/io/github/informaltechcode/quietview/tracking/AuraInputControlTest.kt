// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.tracking

import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class AuraInputControlTest {
    private fun reply(input: AuraInputControl, command: Int, sequence: Int, now: Long, vararg payload: Int) {
        val bytes = ByteBuffer.allocate(10 + payload.size)
            .putShort(command.toShort()).putInt(4 + payload.size).putInt(sequence)
        for (value in payload) bytes.put(value.toByte())
        val frames = AuraFrames(ByteArrayInputStream(bytes.array()))
        input.reply(requireNotNull(frames.next()), frames, now)
    }

    private fun checkCommand(input: AuraInputControl, now: Long, command: Int, sequence: Int, vararg payload: Int) {
        val request = requireNotNull(input.nextCommand(now))
        val wire = ByteBuffer.wrap(request.bytes)
        assertEquals(command, wire.short.toInt())
        assertEquals(payload.size + 4, wire.int)
        assertEquals(Int.MIN_VALUE or sequence, wire.int)
        assertArrayEquals(payload.map(Int::toByte).toByteArray(), ByteArray(wire.remaining()).also(wire::get))
        assertEquals(command == 0x2822, request.writesInput)
    }

    @Test fun onlyExplicitInputChangeWritesAndSuccessRequiresAckReadbackAndRaster() {
        val input = AuraInputControl({ true }) {}
        checkCommand(input, 1, 0x2821, 1, 0x18, 0)
        reply(input, 0x2821, 1, 2, 0x22, 0)
        assertEquals("2D active", input.describe(1920, 1080, 3))
        assertNull(input.forSurface(3840, 1080, 3))

        assertFalse(input.request(GlassesDisplayMode.UNKNOWN))
        assertTrue(input.request(GlassesDisplayMode.SIDE_BY_SIDE))
        assertFalse(input.request(GlassesDisplayMode.MONO))
        assertNull(input.forSurface(1920, 1080, 4))
        checkCommand(input, 5, 0x2822, 2, 0x1a, 2, 8, 1)
        reply(input, 0x2822, 2, 6, 0x22, 2, 8, 0x80)
        reply(input, 0x2822, 2, 6, 0x22, 2, 0x10, 0)
        reply(input, 0x2822, 1, 6, 0x22, 0)
        reply(input, 0x2821, 2, 7, 0x22, 2, 0x10, 1)
        assertNull(input.nextCommand(8))
        reply(input, 0x2822, 2, 9, 0x22, 0)
        checkCommand(input, 10, 0x2821, 3, 0x18, 0)
        reply(input, 0x2821, 3, 11, 0x22, 2, 0x10, 0)
        assertNull(input.forSurface(3840, 1080, 12))
        checkCommand(input, 350_000_011L, 0x2821, 4, 0x18, 0)
        reply(input, 0x2821, 4, 350_000_012L, 0x22, 2, 0x10, 1)
        assertNull(input.forSurface(1920, 1080, 350_000_013L))
        assertEquals(GlassesDisplayMode.SIDE_BY_SIDE, input.forSurface(3840, 1080, 350_000_013L))
        assertNull(input.forSurface(3840, 1080, 4_350_000_013L))
    }

    @Test fun rejectionOrTimeoutAllowsRetryAndClosingDiscardsQueuedChanges() {
        val input = AuraInputControl({ true }) {}
        assertFalse(input.request(GlassesDisplayMode.MONO))
        checkCommand(input, 0, 0x2821, 1, 0x18, 0)
        reply(input, 0x2821, 1, 1, 0x22, 2, 0x10, 1)
        assertTrue(input.request(GlassesDisplayMode.MONO))
        checkCommand(input, 1, 0x2822, 2, 0x1a, 2, 8, 0)
        reply(input, 0x2822, 2, 2, 0x22, 3, 8, 0x91, 0x4e)
        assertTrue(input.describe(1920, 1080, 2).contains("rejected"))
        assertTrue(input.request(GlassesDisplayMode.SIDE_BY_SIDE))
        checkCommand(input, 3, 0x2822, 3, 0x1a, 2, 8, 1)
        checkCommand(input, 600_000_004L, 0x2821, 4, 0x18, 0)
        assertTrue(input.describe(1920, 1080, 600_000_005L).contains("did not confirm"))
        assertTrue(input.request(GlassesDisplayMode.MONO))
        input.close()
        assertNull(input.nextCommand(600_000_006L))
        assertFalse(input.request(GlassesDisplayMode.SIDE_BY_SIDE))
    }
}
