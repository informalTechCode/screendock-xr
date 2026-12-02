// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.capture

import io.github.informaltechcode.quietview.audio.PcmResampler
import io.github.informaltechcode.quietview.audio.testToneSamples
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class InputDiagnosticsTest {
    private fun mode(width: Int, height: Int, fps: Int, bytes: Int) = VideoMode(
        VideoFormat.MJPEG, width, height, 10_000_000 / fps, 1, 0, true, 1, 1, bytes,
        0x100, 48_000_000, emptyList(), 1f, true,
    )

    @Test fun ranksOnlyLowerAdvertisedPayloadsAndPreservesMotionFirst() {
        val current = mode(1920, 1080, 30, 4_000_000)
        val slower = mode(1920, 1080, 15, 4_000_000)
        val smaller = mode(1280, 720, 30, 1_800_000)
        val smallest = mode(640, 480, 30, 600_000)
        val costly = mode(1440, 900, 30, 4_100_000)
        assertEquals(smaller, lowerBandwidthMode(current, listOf(current, slower, smallest, costly, smaller)))
        assertNull(lowerBandwidthMode(current, listOf(current, costly)))
        val fixedCeiling = smaller.copy(maximumFrameBytes = current.maximumFrameBytes)
        assertEquals(fixedCeiling, lowerBandwidthMode(current, listOf(slower, fixedCeiling)))
        assertEquals(ModePreference.from(smaller), ModePreference.from(smaller.copy(frameIndex = 6)))
    }

    @Test fun savedModeResolvesTheSelectedAspectAndLegacyModeUsesTheFirstMatch() {
        val square = mode(720, 480, 30, 800_000)
        val wide = square.copy(pixelAspect = 32f / 27f, formatIndex = 2)
        val choices = listOf(square, wide)
        assertEquals(wide, choices.firstOrNull(ModePreference.from(wide)::matches))
        assertTrue(ModePreference.from(wide).matches(wide.copy(formatIndex = 3, frameIndex = 2)))
        val legacy = ModePreference(square.format, square.width, square.height, square.interval100ns)
        assertEquals(square, choices.firstOrNull(legacy::matches))
        assertEquals(wide, choices.reversed().firstOrNull(legacy::matches))
    }

    @Test fun ratesUseElapsedTimeAndResetForNewSourcesAndCounters() {
        val meter = FrameRateMeter()
        assertNull(meter.update(3, 100, 20, 16))
        assertNull(meter.update(3, 550, 28, 25))
        assertEquals(30.0 to 29.0, meter.update(3, 2100, 80, 74))
        assertEquals(0.0 to 0.0, meter.update(3, 3100, 80, 74))
        assertNull(meter.update(4, 3101, 100, 100))
        assertNull(meter.update(4, 5000, 3, 1))
    }

    @Test fun trialRollsBackOnlyBeforeFirstPicture() {
        val original = mode(1920, 1080, 30, 4096)
        val stalled = ModeTrial(original, null)
        assertFalse(stalled.needsRollback(1000L, false, false))
        assertFalse(stalled.needsRollback(5999L, false, false))
        assertTrue(stalled.needsRollback(6000L, false, false))
        val successful = ModeTrial(original, ModePreference.from(original))
        assertFalse(successful.needsRollback(100L, true, false))
        assertFalse(successful.needsRollback(100_000L, false, true))
        assertTrue(ModeTrial(original, null).needsRollback(0L, false, true))
    }

    @Test fun meterMeasuresSignedPeaksAndClearsBetweenBlocks() {
        val resampler = PcmResampler(48000, 48000, 2, 2)
        val samples = ShortArray(32)
        resampler.convert(byteArrayOf(0, 0x40, 0, 0x80.toByte()), 4, samples, 0.0)
        assertEquals(32768, resampler.blockPeak)
        assertTrue(resampler.signalInLastBlock)
        resampler.convert(ByteArray(4), 4, samples, 0.0)
        assertEquals(0, resampler.blockPeak)
        assertFalse(resampler.signalInLastBlock)
    }

    @Test fun toneIsBriefLowLevelAndFadesAtBothEnds() {
        val tone = testToneSamples()
        assertEquals(19200, tone.size)
        assertEquals(0, tone.first().toInt())
        assertEquals(0, tone.last().toInt())
        assertTrue(tone.maxOf { abs(it.toInt()) } in 1200..1300)
    }
}
