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
        assertNotNull(UvcDescriptors.balanced(modes, 5))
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

    @Test fun resolutionPickerGroupsCardSizesAndPreservesTheExactTransportMode() {
        val source = UvcDescriptors.parse(videoConfiguration(), 1).first { it.format == VideoFormat.MJPEG }
        val jpeg = source.copy(width = 1920, height = 1200, interval100ns = 333_333)
        val fractional = jpeg.copy(interval100ns = 333_667)
        val raw = fractional.copy(format = VideoFormat.YUY2, formatIndex = 2)
        val sixty = jpeg.copy(interval100ns = 166_833)
        val small = jpeg.copy(width = 960, height = 540)
        val film = jpeg.copy(width = 3840, height = 2160, interval100ns = 400_000)
        val inventory = listOf(raw, fractional, small, film, sixty, jpeg)
        val sizes = captureResolutions(inventory, null)
        assertEquals(listOf("1920 × 1200 · 30 / 60 fps", "960 × 540 · 30 fps"), sizes.map { it.label })
        assertEquals(listOf(jpeg, sixty), sizes.first().rates.map { it.mode })
        assertEquals(sizes, captureResolutions(inventory.reversed(), null))
        assertEquals(raw, captureResolutions(inventory, raw).first().rates.first().mode)
        assertEquals(fractional, captureResolutions(inventory, fractional).first().rates.first().mode)
        assertTrue(captureResolutions(listOf(film), film).isEmpty())
        assertEquals(film, UvcDescriptors.balanced(listOf(film), 1))
    }

    @Test fun automaticChoosesHighestAdvertisedResolutionAtNominalThirty() {
        val source = UvcDescriptors.parse(videoConfiguration(), 1).first { it.format == VideoFormat.MJPEG }
        val fullHd = source.copy(width = 1920, height = 1080, interval100ns = 333_333)
        val uhd = fullHd.copy(width = 3840, height = 2160, format = VideoFormat.YUY2,
            maximumFrameBytes = 3840 * 2160 * 2, interval100ns = 333_667)
        val wider = fullHd.copy(width = 4096, height = 1080)
        val cinemaSixty = fullHd.copy(width = 4096, height = 2160, interval100ns = 166_667)
        val choices = listOf(fullHd, cinemaSixty, wider, uhd)
        assertEquals(uhd, UvcDescriptors.balanced(choices, 1))
        assertEquals(uhd, UvcDescriptors.balanced(choices.reversed(), 4))
        assertEquals(uhd, UvcDescriptors.balanced(choices, 4, preferText = true))
        assertEquals(uhd, UvcDescriptors.balanced(choices, 4, severeThermalPressure = true))
        assertEquals(cinemaSixty, captureResolutions(choices, cinemaSixty).first().rates.single().mode)
    }

    @Test fun automaticFallsBackToAnAdvertisedRateWhenThirtyIsMissing() {
        val source = UvcDescriptors.parse(videoConfiguration(), 1).first { it.format == VideoFormat.MJPEG }
        val fullHdTwentyFive = source.copy(interval100ns = 400_000)
        val hdTwentyFive = fullHdTwentyFive.copy(width = 1280, height = 720)
        val fullHdSixty = source.copy(interval100ns = 166_667)
        val modes = listOf(fullHdSixty, hdTwentyFive, fullHdTwentyFive)
        assertEquals(fullHdTwentyFive, UvcDescriptors.balanced(modes, 1))
        assertEquals(hdTwentyFive, UvcDescriptors.balanced(modes, 1, severeThermalPressure = true))
        assertEquals(fullHdSixty, UvcDescriptors.balanced(listOf(fullHdSixty), 1))
        assertNull(UvcDescriptors.balanced(emptyList(), 1))
    }

    @Test fun continuousFrameIntervalsOfferOnlySupportedThirtyAndSixtySteps() {
        fun rates(min: Int, max: Int, step: Int): List<ResolutionRate> {
            val range = videoFrame(7, 1920, 1080, 2_000_000, min, max, step).apply { this[25] = 0 }
            val modes = UvcDescriptors.parse(videoConfiguration(mjpegFrame = range), 1)
                .filter { it.format == VideoFormat.MJPEG }
            assertTrue(modes.isNotEmpty() && modes.all { it.interval100ns in min..max && (it.interval100ns - min) % step == 0 })
            return captureResolutions(modes, null).flatMap { it.rates }
        }
        val choices = rates(83_333, 833_330, 83_333)
        assertEquals(listOf(30, 60), choices.map { it.fps })
        assertEquals(listOf(333_332, 166_666), choices.map { it.mode.interval100ns })
        assertEquals(listOf(333_328, 166_664), rates(41_666, 12_500_000, 41_666).map { it.mode.interval100ns })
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
        endpointPacket: Int = 0x1400,
        endpointSuffix: ByteArray = byteArrayOf(),
    ): ByteArray {
        val videoControl = bytes(9, 4, 0, 0, 0, 14, 1, 0, 0)
        val controlHeader = bytes(13, 36, 1, 0x10, 1, 13, 0, 0x80, 0xf0, 0xfa, 2, 1, 1)
        val streaming = bytes(9, 4, 1, 0, 0, 14, 2, 0, 0)
        val streamingHeader = bytes(13, 36, 1, 2, 13, 0, 0x81, 0, 1, 0, 0, 0, 0)
        val mjpeg = bytes(11, 36, 6, 1, 1, 0, 1, 16, 9, 0, 0)
        val color = bytes(6, 36, 13, 1, 1, 1)
        val raw = bytes(27, 36, 4, 2, 1, 0x59, 0x55, 0x59, 0x32, 0, 0, 0x10, 0, 0x80, 0, 0, 0xaa,
            0, 0x38, 0x9b, 0x71, 16, 1, 0, 0, 0, 0)
        val alternate = bytes(9, 4, 1, 1, 1, 14, 2, 0, 0)
        val endpoint = bytes(7, 5, 0x81, 1, endpointPacket, endpointPacket shr 8, 1)
        val extra = if (duplicateControl) videoControl.copyOf().apply { this[2] = 2 } + controlHeader else byteArrayOf()
        return configuration(videoControl, controlHeader, streaming, streamingHeader, mjpeg,
            mjpegFrame ?: videoFrame(7, 1920, 1080, maximumJpegBytes, 333333, 333667), color, raw,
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
