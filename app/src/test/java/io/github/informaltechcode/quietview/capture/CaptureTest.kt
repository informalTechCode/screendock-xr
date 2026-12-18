// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.capture

import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureTest {
    @Test fun suggestAdvertisedMjpegOnlyAfterAYuy2Failure() {
        val slot = InputController.Slot(0)
        slot.choices = UvcDescriptors.parse(videoConfiguration(), 1)
        val raw = slot.choices.first { it.format == VideoFormat.YUY2 }
        val jpeg = slot.choices.first { it.format == VideoFormat.MJPEG }
        slot.attemptedMode = raw
        slot.status = InputStatus.ACTIVE
        assertNull(slot.mjpegSuggestion)
        slot.status = InputStatus.ERROR
        assertNotNull(slot.mjpegSuggestion)
        slot.attemptedMode = jpeg
        assertNull(slot.mjpegSuggestion)
        slot.attemptedMode = raw
        slot.choices = listOf(raw)
        assertNull(slot.mjpegSuggestion)
    }

    @Test fun acceptsTaggedArm64NativeHandles() {
        assertTrue(isUsbError(-71L))
        assertTrue(isUsbError(0L))
        assertFalse(isUsbError(0xb4000000deadbeefUL.toLong()))
    }

    @Test fun readsOnlyAdvertisedVideoModesAndTransferEndpoints() {
        val modes = UvcDescriptors.parse(videoConfiguration(), 1)
        assertEquals(3, modes.size)
        assertEquals(setOf(VideoFormat.MJPEG, VideoFormat.YUY2), modes.map { it.format }.toSet())
        val film = modes.single { it.interval100ns == 333667 }
        assertEquals(VideoFormat.MJPEG, film.format)
        assertEquals(0, film.controlInterfaceId)
        assertEquals(1, film.interfaceNumber)
        assertTrue(film.singleControlStream)
        assertEquals(1920, film.width)
        assertEquals(1080, film.height)
        assertTrue(abs(film.frameRate - 30_000.0 / 1001) < 0.0001)
        assertEquals(1f, film.pixelAspect, 0.0001f)
        assertTrue(film.bt709)
        assertEquals(3072, film.endpoints.single().bytesPerService)
        assertEquals(1, film.endpoints.single().alternate)
        assertTrue(UvcDescriptors.parse(videoConfiguration(), 2).isEmpty())
        assertNotNull(UvcDescriptors.automaticMode(modes))
    }

    @Test fun superSpeedCompanionOnlyUpdatesTheImmediatelyPrecedingEndpoint() {
        val companion = bytes(6, 48, 3, 0, 0, 16)
        val adjacent = UvcDescriptors.parse(videoConfiguration(endpointPacket = 1024, endpointSuffix = companion), 1)
        assertEquals(4096, adjacent.first().endpoints.single().bytesPerService)

        val otherDescriptor = bytes(5, 37, 1, 0, 0)
        val separate = UvcDescriptors.parse(videoConfiguration(endpointSuffix = otherDescriptor + companion), 1)
        assertEquals(3072, separate.first().endpoints.single().bytesPerService)

        val audioThroughEndpoint = audioV1(2, 3, 0x0602).dropLast(7).toByteArray()
        val audioCompanion = bytes(6, 48, 1, 0, 128, 1)
        val audioAttributes = bytes(7, 37, 1, 1, 0, 0, 0)
        val audio = UacDescriptors.parse(configuration(audioThroughEndpoint + audioCompanion + audioAttributes), 1)
        assertEquals(384, audio.single().packetBytes)
        assertTrue(audio.single().rateControl)
        val misplaced = UacDescriptors.parse(configuration(audioThroughEndpoint + otherDescriptor + audioCompanion + audioAttributes), 1)
        assertEquals(192, misplaced.single().packetBytes)
        assertFalse(misplaced.single().rateControl)
    }

    @Test fun resolutionPickerGroupsOnlyTheChosenFormatAndPreservesExactTimings() {
        val source = UvcDescriptors.parse(videoConfiguration(), 1).first { it.format == VideoFormat.MJPEG }
        val jpeg = source.copy(width = 1920, height = 1200, interval100ns = 333_333)
        val fractional = jpeg.copy(interval100ns = 333_667)
        val raw = fractional.copy(format = VideoFormat.YUY2, formatIndex = 2)
        val sixty = jpeg.copy(interval100ns = 166_833)
        val small = jpeg.copy(width = 960, height = 540)
        val film = jpeg.copy(width = 3840, height = 2160, interval100ns = 400_000)
        val inventory = listOf(raw, fractional, small, film, sixty, jpeg)
        val sizes = captureResolutions(inventory, VideoFormat.MJPEG, null)
        assertEquals(listOf("3840 × 2160 · 16:9", "1920 × 1200 · 16:10", "960 × 540 · 16:9"), sizes.map { it.label })
        assertEquals(listOf("25 fps"), sizes.first().rateLabels)
        assertEquals(listOf(fractional, jpeg, sixty), sizes[1].modes)
        assertEquals(listOf("29.97 fps", "30 fps", "59.94 fps"), sizes[1].rateLabels)
        assertEquals(sizes, captureResolutions(inventory.reversed(), VideoFormat.MJPEG, null))
        assertEquals(raw, captureResolutions(inventory, VideoFormat.YUY2, jpeg).single().modes.single())
        val duplicate = fractional.copy(frameIndex = fractional.frameIndex + 1)
        assertEquals(duplicate, captureResolutions(inventory + duplicate, VideoFormat.MJPEG, duplicate)[1].modes.first())
        assertEquals(film, UvcDescriptors.automaticMode(listOf(film)))
    }

    @Test fun pickerKeepsSeparatePictureShapesForTheSameAdvertisedGrid() {
        val frame = videoFrame(7, 720, 480, 720 * 480 * 2, 333_333)
        val fourByThree = bytes(11, 36, 6, 3, 1, 0, 1, 4, 3, 0, 0)
        val modes = UvcDescriptors.parse(videoConfiguration(mjpegFrame = frame, extraMjpeg = fourByThree + frame), 1)
        val choices = captureResolutions(modes, VideoFormat.MJPEG, current = null)
        assertEquals(listOf("720 × 480 · 3:2 grid · 4:3 picture", "720 × 480 · 3:2 grid · 16:9 picture"),
            choices.map { it.label })
        assertEquals(listOf(3, 1), choices.map { it.modes.single().formatIndex })
    }

    @Test fun pickerDistinguishesExactIntervalsThatRoundToTheSameFrameRate() {
        val frame = videoFrame(7, 1920, 1080, 2_000_000, 333_333, 333_334, 400_000)
        val modes = UvcDescriptors.parse(videoConfiguration(mjpegFrame = frame), 1)
        val choice = captureResolutions(modes, VideoFormat.MJPEG, current = null).single()
        assertEquals(listOf("25 fps", "30 fps (33333400 ns)", "30 fps (33333300 ns)"), choice.rateLabels)
        assertEquals(listOf(400_000, 333_334, 333_333), choice.modes.map { it.interval100ns })
    }

    @Test fun automaticChoosesMorePixelsAcrossFormatsEvenWhenOnlySmallerModesOfferThirty() {
        val modes = UvcDescriptors.parse(videoConfiguration(), 1)
        val jpeg = modes.first { it.format == VideoFormat.MJPEG }
        val smallerRaw = modes.first { it.format == VideoFormat.YUY2 }.copy(width = 1920, height = 1080)
        val widerJpeg = jpeg.copy(width = 4096, height = 1080, interval100ns = 333_667)
        for (interval in listOf(166_667, 416_667)) { // 60 or 24 fps is all the card offers at 4K.
            val uhd = jpeg.copy(width = 3840, height = 2160, interval100ns = interval)
            val choices = listOf(smallerRaw, uhd, widerJpeg)
            assertEquals(uhd, UvcDescriptors.automaticMode(choices))
            assertEquals(uhd, UvcDescriptors.automaticMode(choices.reversed()))
        }
    }

    @Test fun automaticPrefersYuy2AtTheWinningResolutionBeforeComparingRates() {
        val modes = UvcDescriptors.parse(videoConfiguration(), 1)
        val jpegThirty = modes.single { it.format == VideoFormat.MJPEG && it.interval100ns == 333_333 }
        val raw = modes.single { it.format == VideoFormat.YUY2 }.copy(width = jpegThirty.width, height = jpegThirty.height)
        val smallerRawThirty = raw.copy(width = 1280, height = 720)
        for (interval in listOf(166_667, 400_000)) {
            val rawAtFullHd = raw.copy(interval100ns = interval)
            val choices = listOf(jpegThirty, smallerRawThirty, rawAtFullHd)
            assertEquals(rawAtFullHd, UvcDescriptors.automaticMode(choices))
            assertEquals(rawAtFullHd, UvcDescriptors.automaticMode(choices.reversed()))
        }
    }

    @Test fun automaticFormatFallbackRespondsToModeErrorsAndRespectsDeviceOwnership() {
        for (error in listOf(5, 12, 22, USB_BANDWIDTH_ERROR, 32, 34, 71, 75, 110)) assertTrue(modeStartupError(error))
        for (error in listOf(1, 11, 13, 16, 19, 108, 2001)) assertFalse(modeStartupError(error))
    }

    @Test fun automaticFormatFallbackCannotReturnToTheFailedFormatOrExceedTheBandwidthDownshift() {
        val base = UvcDescriptors.parse(videoConfiguration(), 1).first()
        for (first in VideoFormat.entries) {
            val other = VideoFormat.entries.single { it != first }
            val hd = base.copy(format = first, width = 1920, height = 1080)
            val hdOther = hd.copy(format = other)
            val uhd = hd.copy(width = 3840, height = 2160)
            val all = listOf(hd, hdOther, uhd, uhd.copy(format = other))
            val reduced = startupModesAfterFallback(all, hd, restrictFormat = false)
            assertEquals(listOf(hd, hdOther), reduced)
            assertEquals(hdOther, UvcDescriptors.automaticMode(reduced.filter { it.format != first }))
            // The first-frame watchdog reparses all descriptors when opening the other format.
            assertEquals(listOf(hdOther), startupModesAfterFallback(all, hdOther, restrictFormat = true))
        }
    }

    @Test fun bandwidthRetriesHigherResolutionAlternateBeforeTheOriginalFullHdMode() {
        val source = UvcDescriptors.parse(videoConfiguration(), 1).first()
        val raw4k = source.copy(format = VideoFormat.YUY2, width = 3840, height = 2160)
        val rawHd = raw4k.copy(width = 1920, height = 1080)
        for ((width, height) in listOf(3840 to 2160, 2560 to 1440)) {
            val jpeg = raw4k.copy(format = VideoFormat.MJPEG, width = width, height = height)
            val choices = listOf(raw4k, rawHd, jpeg)
            val hd = UvcDescriptors.automaticBandwidthFallback(raw4k, choices, USB_BANDWIDTH_ERROR, automatic = true)
            assertEquals(rawHd, hd)
            assertEquals(jpeg, preferredStartupFallback(jpeg, hd))
            val afterSwitch = startupModesAfterFallback(choices, jpeg, restrictFormat = true)
            val alternate = UvcDescriptors.automaticMode(afterSwitch.filter { it.format != jpeg.format })
            assertEquals(rawHd, preferredStartupFallback(alternate, hd))
            assertEquals(listOf(rawHd), startupModesAfterFallback(choices, rawHd, restrictFormat = false))
        }
        assertEquals(rawHd, preferredStartupFallback(rawHd.copy(format = VideoFormat.MJPEG), rawHd))
        assertEquals(rawHd, preferredStartupFallback(rawHd.copy(format = VideoFormat.MJPEG, width = 1280, height = 720), rawHd))
    }

    @Test fun noPictureOnTheHighResolutionRetryStillTriesBothFullHdFormats() {
        val base = UvcDescriptors.parse(videoConfiguration(), 1).first()
        val raw4k = base.copy(format = VideoFormat.YUY2, width = 3840, height = 2160)
        val rawHd = raw4k.copy(width = 1920, height = 1080)
        val jpeg4k = raw4k.copy(format = VideoFormat.MJPEG)
        val jpegHd = rawHd.copy(format = VideoFormat.MJPEG)
        val choices = listOf(raw4k, rawHd, jpeg4k, jpegHd)
        val retry = requireNotNull(StartupAttempt(raw4k).next(choices, USB_BANDWIDTH_ERROR))
        assertEquals(jpeg4k, retry.mode)
        val downshift = requireNotNull(retry.next(choices, 110))
        assertEquals(rawHd, downshift.mode)
        assertEquals(listOf(rawHd, jpegHd), downshift.available(choices))
        val last = requireNotNull(downshift.next(choices, USB_BANDWIDTH_ERROR))
        assertEquals(jpegHd, last.mode)
        assertNull(last.next(choices, USB_BANDWIDTH_ERROR))
        assertNull(retry.next(choices, 16))
    }

    @Test fun automaticPrefersNominalThirtyThenUsesAdvertisedRatesInTheWinningFormat() {
        val mode = UvcDescriptors.parse(videoConfiguration(), 1).single { it.format == VideoFormat.YUY2 }
        fun checkIntervals(expected: Int, vararg intervals: Int) {
            val choices = intervals.map { mode.copy(interval100ns = it) }
            assertEquals(expected, UvcDescriptors.automaticMode(choices)?.interval100ns)
            assertEquals(expected, UvcDescriptors.automaticMode(choices.reversed())?.interval100ns)
        }
        checkIntervals(333_333, 166_667, 333_667, 333_333, 400_000)
        checkIntervals(333_667, 400_000, 333_667, 166_667)
        checkIntervals(400_000, 416_667, 312_500, 400_000) // 25 fps before 24 or 32 fps.
        checkIntervals(200_000, 166_667, 200_000) // 50 fps before 60 fps.
        assertNull(UvcDescriptors.automaticMode(emptyList()))
    }

    @Test fun automaticRetriesFullHdOnlyWhenFourKExhaustsUsbBandwidth() {
        val source = UvcDescriptors.parse(videoConfiguration(), 1).first { it.format == VideoFormat.MJPEG }
        val fullHd = source.copy(width = 1920, height = 1080, interval100ns = 333_667)
        val uhd = fullHd.copy(width = 3840, height = 2160)
        val choices = listOf(uhd, fullHd.copy(interval100ns = 166_667), fullHd.copy(format = VideoFormat.YUY2), fullHd)
        assertEquals(fullHd, UvcDescriptors.automaticBandwidthFallback(uhd, choices, USB_BANDWIDTH_ERROR, automatic = true))
        assertEquals(fullHd.copy(format = VideoFormat.YUY2), UvcDescriptors.automaticBandwidthFallback(
            uhd.copy(format = VideoFormat.YUY2), choices, USB_BANDWIDTH_ERROR, automatic = true,
        ))
        assertNull(UvcDescriptors.automaticBandwidthFallback(uhd, choices, 16, automatic = true))
        assertNull(UvcDescriptors.automaticBandwidthFallback(uhd, choices, USB_BANDWIDTH_ERROR, automatic = false))
        assertNull(UvcDescriptors.automaticBandwidthFallback(fullHd, choices, USB_BANDWIDTH_ERROR, automatic = true))
        assertNull(UvcDescriptors.automaticBandwidthFallback(uhd, listOf(uhd), USB_BANDWIDTH_ERROR, automatic = true))

        val portraitUhd = uhd.copy(width = 2160, height = 3840)
        val portraitFullHd = fullHd.copy(width = 1080, height = 1920)
        assertEquals(portraitFullHd, UvcDescriptors.automaticBandwidthFallback(
            portraitUhd, choices + portraitFullHd, USB_BANDWIDTH_ERROR, automatic = true,
        ))
    }

    @Test fun continuousFrameIntervalsOfferOnlySupportedThirtyAndSixtySteps() {
        fun rates(min: Int, max: Int, step: Int): List<VideoMode> {
            val range = videoFrame(7, 1920, 1080, 2_000_000, min, max, step).apply { this[25] = 0 }
            val modes = UvcDescriptors.parse(videoConfiguration(mjpegFrame = range), 1)
                .filter { it.format == VideoFormat.MJPEG }
            assertTrue(modes.isNotEmpty() && modes.all { it.interval100ns in min..max && (it.interval100ns - min) % step == 0 })
            return modes.filter { nominalCaptureRate(it.interval100ns) != null }.sortedByDescending { it.interval100ns }
        }
        val choices = rates(83_333, 833_330, 83_333)
        assertEquals(listOf(30, 60), choices.map { nominalCaptureRate(it.interval100ns) })
        assertEquals(listOf(333_332, 166_666), choices.map { it.interval100ns })
        assertEquals(listOf(333_328, 166_664), rates(41_666, 12_500_000, 41_666).map { it.interval100ns })
        assertTrue(rates(200_000, 400_000, 200_000).isEmpty())
    }

    @Test fun rejectsTruncatedAndOversizedVideoDescriptors() {
        val descriptors = videoConfiguration()
        assertTrue(UvcDescriptors.parse(descriptors.copyOf(descriptors.size - 2), 1).isEmpty())
        assertTrue(UvcDescriptors.parse(descriptors + byteArrayOf(0, 5), 1).isEmpty())
        val invalidRaw = videoConfiguration(rawWidth = 639)
        assertFalse(UvcDescriptors.parse(invalidRaw, 1).any { it.format == VideoFormat.YUY2 })
        val invalidMjpeg = videoConfiguration(maximumJpegBytes = Int.MAX_VALUE)
        assertFalse(UvcDescriptors.parse(invalidMjpeg, 1).any { it.format == VideoFormat.MJPEG })
        assertTrue(UvcDescriptors.parse(videoConfiguration(duplicateControl = true), 1).isEmpty())
    }

    @Test fun onlyOffersUnambiguousLineOrDigitalAudioOnCompositeCard() {
        fun parse(vararg descriptors: ByteArray) = UacDescriptors.parse(configuration(*descriptors), 1)
        val mode = parse(audioV1(2, 3, 0x0602)).single()
        assertEquals(48_000, mode.sampleRate)
        assertEquals(2, mode.channels)
        assertEquals(16, mode.bitsPerSample)
        assertEquals(2, mode.subframeBytes)
        assertEquals(192 * AUDIO_PACKETS_PER_REQUEST, mode.minimumReadBytes)
        assertTrue(parse(audioV1(2, 3, 0x0201)).isEmpty())
        assertTrue(parse(audioV1(2, 3, 0x0602), audioV1(4, 5, 0x0603)).isEmpty())
        assertTrue(parse(audioV1(2, 3, 0x0602, formatCode = 0xff)).isEmpty())
        assertTrue(parse(audioV1(2, 3, 0x0602, rateHz = 96000)).isEmpty())
        assertTrue(parse(audioV1(2, 3, 0x0602).dropLast(3).toByteArray()).isEmpty())
    }

    @Test fun uac2RateIsConfirmedOnlyOnTheSelectedDirectClock() {
        fun parse(clockFlags: Int) = UacDescriptors.parse(configuration(audioV2(clockFlags)), 1)
        val candidate = parse(1).single()
        assertEquals(0, candidate.sampleRate)
        assertEquals(24, candidate.bitsPerSample)
        assertEquals(4, candidate.subframeBytes)
        assertEquals(10, candidate.clockId)
        assertTrue(parse(0).isEmpty())
    }

    @Test fun validatesJpegHeadersAndEndMarkersBeforeDecoding() {
        val complete = bytes(255, 216, 255, 192, 0, 11, 8, 0, 2, 0, 4, 1, 1, 0x11, 0,
            255, 218, 0, 8, 1, 1, 0, 0, 63, 0, 12, 255, 217)
        assertEquals(complete.size, validatedJpegSize(complete, complete.size, 4, 2))
        assertEquals(0, validatedJpegSize(complete, complete.size - 1, 4, 2))
        assertEquals(0, validatedJpegSize(complete, complete.size, 16_384, 2))
        val padded = complete + ByteArray(100)
        assertEquals(complete.size, validatedJpegSize(padded, padded.size, 4, 2))
        val malicious = complete.copyOf().also { it[4] = 127 }
        assertEquals(0, validatedJpegSize(malicious, malicious.size, 4, 2))
    }

    @Test fun estimatesIndependentClocksThroughWrapAndTransportJitter() {
        val cadences = listOf(41_666_667L, 40_000_000L, 33_366_667L, 20_000_000L, 16_683_333L)
        val ppm = listOf(-500.0, -100.0, 100.0, 300.0, 500.0)
        cadences.zip(ppm).forEachIndexed { input, (cadence, expectedDrift) ->
            val frequency = 90_000L + input * 10_000
            val clock = FrameClock(frequency, cadence)
            val start = 0xffff_0000L - input * 800
            val epoch = 1_000_000_000L * (input + 1)
            var previous = 0L
            repeat((90_000_000_000L / cadence).toInt()) { frame ->
                val time = frame * cadence
                val raw = start + (time * (frequency / 1e9) / (1 + expectedDrift / 1e6)).roundToLong()
                val jitter = ((frame * 17 + input) % 19) * 20_000L
                val received = epoch + time + jitter + if (frame % 197 == 21) cadence / 2 else 0
                val estimate = clock.observe(raw and 0xffff_ffffL, received)
                assertTrue(estimate >= previous)
                assertTrue(estimate <= received)
                assertTrue(received - estimate <= cadence * 3)
                previous = estimate
            }
            assertEquals(ClockConfidence.DEVICE, clock.confidence)
            assertTrue(requireNotNull(clock.lastUnwrappedPts) > 0xffff_ffffL)
            assertEquals(expectedDrift, clock.driftPpm, 180.0)
        }
    }

    @Test fun missingRepeatedAndResetTimestampsLoseLockWithoutBackwardTime() {
        val interval = 33_333_333L
        val clock = FrameClock(90_000, interval)
        val epoch = 2_000_000_000L
        repeat(40) { clock.observe(1_000L + it * 3000L, epoch + interval * it) }
        assertEquals(ClockConfidence.DEVICE, clock.confidence)
        repeat(10) { clock.observe(-1, epoch + interval * (40 + it)) }
        assertEquals(ClockConfidence.ARRIVAL, clock.confidence)
        assertNull(clock.lastUnwrappedPts)
        val resume = epoch + 10_000_000_000L
        assertEquals(resume, clock.observe(12L, resume))
        assertEquals(ClockConfidence.ACQUIRING, clock.confidence)
        assertEquals(12L, clock.lastUnwrappedPts)
        repeat(2) { clock.observe(12L, resume + interval * (it + 1)) }
        assertEquals(ClockConfidence.ARRIVAL, clock.confidence)
    }

    @Test fun fuzzesBoundedDescriptorAndJpegParsers() {
        val random = Random(1941)
        val video = videoConfiguration()
        val audio = configuration(audioV1(2, 3, 0x0603))
        repeat(6000) { round ->
            val fixture = if (round % 2 == 0) video else audio
            val input = if (round % 3 == 0) random.nextBytes(random.nextInt(300)) else fixture.copyOf().also {
                repeat(random.nextInt(1, 5)) { _ -> it[random.nextInt(it.size)] = random.nextInt(256).toByte() }
            }
            UvcDescriptors.parse(input, 1)
            UacDescriptors.parse(input, 1)
            validatedJpegSize(input, input.size, 1920, 1080)
        }
    }

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun configuration(vararg descriptors: ByteArray): ByteArray {
        val total = 9 + descriptors.sumOf { it.size }
        return bytes(9, 2, total, total shr 8, 4, 1, 0, 0x80, 50) + descriptors.reduce(ByteArray::plus)
    }

    private fun videoConfiguration(
        rawWidth: Int = 640,
        maximumJpegBytes: Int = 1920 * 1080 * 2,
        duplicateControl: Boolean = false,
        mjpegFrame: ByteArray? = null,
        extraMjpeg: ByteArray = byteArrayOf(),
        endpointPacket: Int = 0x1400,
        endpointSuffix: ByteArray = byteArrayOf(),
    ): ByteArray {
        val videoControl = bytes(9, 4, 0, 0, 0, 14, 1, 0, 0)
        val controlHeader = bytes(13, 36, 1, 0x10, 1, 13, 0, 0x80, 0xf0, 0xfa, 2, 1, 1)
        val streaming = bytes(9, 4, 1, 0, 0, 14, 2, 0, 0)
        val formatCount = if (extraMjpeg.isEmpty()) 2 else 3
        val streamingHeader = bytes(13, 36, 1, formatCount, 13, 0, 0x81, 0, 1, 0, 0, 0, 0)
        val mjpeg = bytes(11, 36, 6, 1, 1, 0, 1, 16, 9, 0, 0)
        val color = bytes(6, 36, 13, 1, 1, 1)
        val raw = bytes(27, 36, 4, 2, 1, 0x59, 0x55, 0x59, 0x32, 0, 0, 0x10, 0, 0x80, 0, 0, 0xaa,
            0, 0x38, 0x9b, 0x71, 16, 1, 0, 0, 0, 0)
        val alternate = bytes(9, 4, 1, 1, 1, 14, 2, 0, 0)
        val endpoint = bytes(7, 5, 0x81, 1, endpointPacket, endpointPacket shr 8, 1)
        val extra = if (duplicateControl) videoControl.copyOf().apply { this[2] = 2 } + controlHeader else byteArrayOf()
        return configuration(videoControl, controlHeader, streaming, streamingHeader, mjpeg,
            mjpegFrame ?: videoFrame(7, 1920, 1080, maximumJpegBytes, 333333, 333667), color, extraMjpeg, raw,
            videoFrame(5, rawWidth, 480, rawWidth * 480 * 2, 333333), alternate, endpoint, endpointSuffix, extra)
    }

    private fun videoFrame(subtype: Int, width: Int, height: Int, maximum: Int, vararg intervals: Int): ByteArray {
        val result = ByteArray(26 + intervals.size * 4)
        bytes(result.size, 36, subtype, 1, 0, width, width shr 8, height, height shr 8).copyInto(result)
        fun putInt(offset: Int, value: Int) = repeat(4) { result[offset + it] = (value shr (it * 8)).toByte() }
        putInt(17, maximum)
        putInt(21, intervals.first())
        result[25] = intervals.size.toByte()
        intervals.forEachIndexed { i, interval -> putInt(26 + i * 4, interval) }
        return result
    }

    private fun audioV1(control: Int, stream: Int, terminal: Int, formatCode: Int = 1, rateHz: Int = 48_000): ByteArray =
        bytes(9, 4, control, 0, 0, 1, 1, 0, 0) + bytes(9, 36, 1, 0, 1, 0, 0, 1, stream) +
            bytes(12, 36, 2, 1, terminal, terminal shr 8, 0, 2, 3, 0, 0, 0) +
            bytes(10, 36, 6, 2, 1, 1, 0, 0, 0, 0) + bytes(9, 36, 3, 3, 1, 1, 0, 2, 0) +
            bytes(9, 4, stream, 1, 1, 1, 2, 0, 0) + bytes(7, 36, 1, 3, 1, formatCode, 0) +
            bytes(11, 36, 2, 1, 2, 2, 16, 1, rateHz, rateHz shr 8, rateHz shr 16) +
            bytes(9, 5, 0x82, 5, 192, 0, 1, 0, 0) + bytes(7, 37, 1, 0, 0, 0, 0)

    private fun audioV2(clockFlags: Int): ByteArray =
        bytes(8, 11, 2, 2, 1, 0, 0x20, 0) + bytes(9, 4, 2, 0, 0, 1, 1, 0x20, 0) +
            bytes(9, 36, 1, 0, 2, 0x0b, 0, 0, 0) + bytes(8, 36, 10, 10, 1, clockFlags, 0, 0) +
            bytes(17, 36, 2, 1, 2, 6, 0, 10, 2, 3, 0, 0, 0, 0, 0, 0, 0) +
            bytes(12, 36, 3, 3, 1, 1, 0, 1, 10, 0, 0, 0) + bytes(9, 4, 3, 1, 1, 1, 2, 0x20, 0) +
            bytes(16, 36, 1, 3, 0, 1, 1, 0, 0, 0, 2, 3, 0, 0, 0, 0) +
            bytes(6, 36, 2, 1, 4, 24) + bytes(7, 5, 0x82, 5, 200, 0, 1)
}
