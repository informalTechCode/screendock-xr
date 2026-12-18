// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import io.github.informaltechcode.quietview.audio.PcmResampler
import io.github.informaltechcode.quietview.geometry.Arrangement
import io.github.informaltechcode.quietview.geometry.Aspect
import io.github.informaltechcode.quietview.geometry.PictureFraming
import io.github.informaltechcode.quietview.geometry.Size
import io.github.informaltechcode.quietview.geometry.arrange
import io.github.informaltechcode.quietview.geometry.centeredRow
import io.github.informaltechcode.quietview.geometry.initialPlane
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeometryAudioTest {
    @Test fun aspectFitKeepsCompletePictureAndCenter() {
        assertEquals(Size(12f, 9f), Aspect.contain(Size(16f, 9f), 4f / 3f))
        assertEquals(Size(8f, 4.5f), Aspect.contain(Size(8f, 16f), 16f / 9f))
        assertEquals(Size(15f, 5f), Aspect.contain(Size(20f, 5f), 3f))
        assertEquals(1f, Aspect.ratio(720, 480, 2f / 3f)!!, .00001f)
        assertEquals(9f / 16f, Aspect.ratio(1920, 1080, rotation = 90)!!, .00001f)
        assertNull(Aspect.ratio(1920, 0))
        assertNull(Aspect.ratio(1920, 1080, Float.NaN))
        assertNull(Aspect.ratio(1920, 1080, rotation = 45))
    }

    @Test fun portraitFramingUsesTheOrientationAndPixelAspectOfTheSource() {
        val landscape = Aspect.ratio(720, 576, 64f / 45f)!!
        val portrait = Aspect.ratio(720, 576, 64f / 45f, rotation = -90)!!
        assertEquals(16f / 9f, Aspect.displayRatio(landscape, PictureFraming.FULL), .00001f)
        assertEquals(9f / 16f, Aspect.displayRatio(landscape, PictureFraming.PORTRAIT), .00001f)
        assertEquals(9f / 20f, Aspect.displayRatio(landscape, PictureFraming.TALL_PHONE), .00001f)
        for (framing in PictureFraming.entries) {
            assertEquals(9f / 16f, Aspect.displayRatio(portrait, framing), .00001f)
            assertEquals(1f, Aspect.displayRatio(1f, framing), 0f)
        }
    }

    @Test fun panelFitFlowsOnlyOnceAndPreservesPose() {
        val original = initialPlane(2)
        val fit = Aspect.fitWindow(original.size, 16f / 9f)!!
        assertTrue(fit.width <= original.size.width && fit.height <= original.size.height)
        assertEquals(fit, Aspect.fitWindow(fit, 16f / 9f))
        assertEquals(original.copy(size = fit), original.copy(size = fit).bounded())
        assertNull(Aspect.fitWindow(Size(.35f, .2f), 10f))
    }

    @Test fun capturePanelFitsLandscapePortraitAndNativeSizeLimits() {
        val saved = Size(1.25f, .78f)
        val wide = Aspect.capturePanel(saved, 16f / 9f)
        assertEquals(1.25f, wide.width, .00001f)
        assertEquals(.703125f, wide.height, .00001f)
        val tall = Aspect.capturePanel(saved, 9f / 16f)
        assertEquals(.78f * 9f / 16f, tall.width, .00001f)
        assertEquals(.78f, tall.height, .00001f)
        val small = Aspect.capturePanel(Size(.2f, .2f), 4f)
        assertEquals(.72f, small.width, .00001f)
        assertEquals(.18f, small.height, .00001f)
        assertEquals(Size(3f, .18f), Aspect.capturePanel(saved, 40f))
    }

    @Test fun fivePlanesAreArrangedIndependently() {
        val initial = List(5, ::initialPlane)
        val row = arrange(initial, Arrangement.ROW)
        val stack = arrange(initial, Arrangement.STACK)
        assertEquals(initial.map { it.slot }, row.map { it.slot })
        assertEquals(5, row.map { it.x }.toSet().size)
        assertEquals(5, stack.map { it.y }.toSet().size)
        assertNotEquals(row, stack)
        assertEquals(row[1], row.toMutableList().apply { set(0, row[0].copy(x = 1f)) }[1])
    }

    @Test fun recenterAlignsSparseSlotsWithTheMiddleDisplayStraightAhead() {
        val left = initialPlane(0).copy(size = Size(.35f, 1f), locked = true, label = "Phone", framing = PictureFraming.TALL_PHONE)
        val middle = initialPlane(2).copy(size = Size(2f, 1f), brightness = 40)
        val right = initialPlane(4).copy(size = Size(3f, 1f))
        val row = centeredRow(listOf(right, left, middle))
        assertEquals(listOf(0, 2, 4), row.map { it.slot })
        assertEquals(0f, row[1].x, 0f)
        assertEquals(-1f - .12f - .175f, row[0].x, .00001f)
        assertEquals(1f + .12f + 1.5f, row[2].x, .00001f)
        listOf(left, middle, right).zip(row).forEach { (original, result) ->
            assertEquals(original.copy(x = result.x, y = 0f, depth = 2.2f, yaw = 0f), result)
        }
        assertEquals(listOf(left.copy(x = 0f, y = 0f, depth = 2.2f, yaw = 0f)), centeredRow(listOf(left)))
        assertTrue(centeredRow(emptyList()).isEmpty())
    }

    @Test fun recenterBisectsTheMiddleGapUsingDisplayedWidths() {
        val left = initialPlane(1).copy(size = Size(1.4f, 1f)).enlargedInPlace()
        val right = initialPlane(3).copy(size = Size(.4f, 1f))
        val row = centeredRow(listOf(initialPlane(4), right, initialPlane(0), left))
        assertEquals(listOf(0, 1, 3, 4), row.map { it.slot })
        assertEquals(-.06f, row[1].x + left.size.width / 2f, .00001f)
        assertEquals(.06f, row[2].x - right.size.width / 2f, .00001f)
        row.zipWithNext().forEach { (a, b) ->
            assertEquals(.12f, (b.x - b.size.width / 2f) - (a.x + a.size.width / 2f), .00001f)
        }
    }

    @Test fun recenteredFiveMaximumWidthDisplaysSurviveSavedPlacementBounds() {
        val panels = List(5) { initialPlane(it).copy(size = Size(3f, 3f)) }
        val row = centeredRow(panels.reversed())
        assertEquals(-6.24f, row.first().x, .00001f)
        assertEquals(6.24f, row.last().x, .00001f)
        assertEquals(row, row.map { it.bounded() })
        val unequal = centeredRow(panels.take(4) + panels.last().copy(size = Size(.18f, 3f)))
        assertEquals(row.first().x, unequal.first().x, 0f)
        assertEquals(.12f, (unequal[4].x - .09f) - (unequal[3].x + 1.5f), .00001f)
        assertEquals(unequal, unequal.map { it.bounded() })
    }

    @Test fun temporaryEnlargementKeepsPoseAspectAndOriginalSize() {
        val original = initialPlane(3).copy(size = Size(1f, .5f), locked = true, brightness = 55, label = "Console")
        assertEquals(original.copy(size = Size(1.5f, .75f)), original.enlargedInPlace())
        assertEquals(Size(1f, .5f), original.size)
        val tall = original.copy(size = Size(1.25f, 2.5f))
        assertEquals(tall.copy(size = Size(1.5f, 3f)), tall.enlargedInPlace())
        val capped = original.copy(size = Size(3f, 2f))
        assertEquals(capped, capped.enlargedInPlace())
    }

    @Test fun pictureBrightnessIsBoundedPerDisplay() {
        val first = initialPlane(0)
        assertEquals(100, first.brightness)
        assertEquals(10, first.copy(brightness = 0).bounded().brightness)
        assertEquals(100, first.copy(brightness = 180).bounded().brightness)
        val two = listOf(first.copy(brightness = 24, label = "Desk"), initialPlane(1))
        assertEquals(listOf(24, 100), arrange(two, Arrangement.STACK).map { it.brightness })
        assertEquals("Desk", arrange(two, Arrangement.ROW).first().label)
    }

    @Test fun selectedAudioConvertsSigned24BitAndKeepsStereoDistinct() {
        val input = byteArrayOf(0, 0, 0x40, 0, 0, 0x80.toByte(), 0, 0, 0x10, 0, 0, 0)
        val samples = ShortArray(8)
        val pcm = PcmResampler(48_000, 48_000, 2, 3)
        assertEquals(2, pcm.convert(input, input.size, samples, 0.0))
        assertEquals(16384, samples[0].toInt())
        assertEquals(-32768, samples[1].toInt())
        assertTrue(pcm.signalInLastBlock)
        assertEquals(0, pcm.convert(input, input.size - 1, samples, 0.0))
    }

    @Test fun rateConversionKeepsBoundedCountAcrossChunks() {
        val block = ByteArray(441 * 4)
        val out = ShortArray(1024)
        val converter = PcmResampler(44_100, 48_000, 2, 2)
        var samples = 0
        repeat(100) {
            val count = converter.convert(block, block.size, out, .0005)
            assertTrue(count in 950..972)
            assertTrue(!converter.signalInLastBlock)
            samples += count / 2
        }
        assertTrue(samples in 47_970..48_000)
    }
}
