// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioWriteTest {
    @Test fun shortAndZeroWritesPreserveSampleOrder() {
        val received = mutableListOf<Int>()
        val accepts = listOf(4, 0, 2, 4).iterator()
        val count = writeStereoBlock(10, 48_000, { true }) { offset, remaining ->
            val take = accepts.next()
            assertTrue(take <= remaining)
            received.addAll(offset until offset + take)
            take
        }
        assertEquals(10, count)
        assertEquals((0 until 10).toList(), received)
    }

    @Test fun muteAndAnUnresponsiveOutputBothEndTheWrite() {
        var active = true
        assertEquals(2, writeStereoBlock(12, 48_000, { active }) { _, _ ->
            active = false
            2
        })
        assertEquals(0, writeStereoBlock(12, 48_000, { true }) { _, _ -> 0 })
    }

    @Test fun theQueueRemainsSmallAcrossPlaybackHeadRollover() {
        val wrap = 1L shl 32
        assertEquals(20, queuedTrackFrames(wrap + 12, -8))
        assertEquals(4, queuedTrackFrames(wrap + 12, 8))
        assertEquals(0, queuedTrackFrames(wrap + 12, 13))
    }
}
