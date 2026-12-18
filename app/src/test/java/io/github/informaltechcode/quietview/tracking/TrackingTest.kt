// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.tracking

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class TrackingTest {
    @Test fun auraReadsFragmentedMotionAndRejectsInvalidReports() {
        val report = ByteBuffer.allocate(128).order(ByteOrder.LITTLE_ENDIAN)
        report.putLong(8, 150_000L).putInt(24, 11).putFloat(28, .2f).putFloat(44, 9.81f)
        val valid = auraFrame(0x2836, report.array())
        report.putFloat(28, Float.POSITIVE_INFINITY)
        val malformed = auraFrame(0x2836, report.array())
        val stream = object : InputStream() {
            val packets = ByteArrayInputStream(valid + malformed)
            var reads = 0
            override fun read(): Int = packets.read()
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                if (++reads == 2) throw SocketTimeoutException()
                return packets.read(bytes, offset, minOf(length, 3))
            }
        }
        val frames = AuraFrames(stream)
        assertNull(frames.next())
        val sample = frames.next()?.let(frames::sample)
        assertEquals(ImuSample(150_000L, Vector3(0f, 9.81f, 0f), Vector3(.2f, 0f, 0f)), sample)
        assertNull(frames.next()?.let(frames::sample))
        val oversized = ByteBuffer.allocate(6).putShort(0x2836).putInt(Int.MAX_VALUE).array()
        assertThrows(IOException::class.java) { AuraFrames(ByteArrayInputStream(oversized)).next() }
    }

    @Test fun auraDisplayQueryIsReadOnlyAndRequiresTheMatchingReply() {
        val query = ByteBuffer.wrap(AuraFrames.modeQuery(9))
        assertEquals(0x2821, query.short.toInt())
        assertEquals(6, query.int)
        assertEquals(Int.MIN_VALUE or 9, query.int)
        assertEquals(0x1800, query.short.toInt())
        val reply = ByteBuffer.allocate(8)
        reply.putInt(9).putInt(0x22021001)
        val frames = AuraFrames(ByteArrayInputStream(auraFrame(0x2821, reply.array())))
        val command = requireNotNull(frames.next())
        assertNull(frames.mode(command, 8))
        assertEquals(GlassesDisplayMode.SIDE_BY_SIDE, frames.mode(command, 9))
    }

    private fun auraFrame(command: Int, payload: ByteArray) = ByteBuffer.allocate(6 + payload.size)
        .putShort(command.toShort()).putInt(payload.size).put(payload).array()

    @Test fun externalStereoRequiresCurrentConfirmationAndMatchingEyeWidths() {
        assertEquals(GlassesDisplayMode.SIDE_BY_SIDE, GlassesDisplayMode.SIDE_BY_SIDE.forSurface(3840, 1080))
        assertNull(GlassesDisplayMode.UNKNOWN.forSurface(3840, 1080))
        assertNull(GlassesDisplayMode.SIDE_BY_SIDE.forSurface(3839, 1080))
        assertNull(GlassesDisplayMode.SIDE_BY_SIDE.forSurface(1920, 1080))
        assertEquals(GlassesDisplayMode.MONO, GlassesDisplayMode.UNKNOWN.forSurface(1920, 1080))
        assertEquals(GlassesDisplayMode.MONO, GlassesDisplayMode.MONO.forSurface(3840, 1080))
    }

    @Test fun rokidStereoRequiresTheRasterReportedByTheSelectedModel() {
        for (code in listOf(4, 5)) {
            val max = RokidDisplayMode.fromReport(code, max = true)
            assertEquals(GlassesDisplayMode.SIDE_BY_SIDE, max.layout.forSurface(3840, 1200, max.stereoHeight))
            assertNull(max.layout.forSurface(3840, 1080, max.stereoHeight))
            val air = RokidDisplayMode.fromReport(code, max = false)
            assertNull(air.layout.forSurface(3840, 1200, air.stereoHeight))
        }
        val fullHd = RokidDisplayMode.fromReport(1, max = false)
        assertEquals(GlassesDisplayMode.SIDE_BY_SIDE, fullHd.layout.forSurface(3840, 1080, fullHd.stereoHeight))
        assertNull(fullHd.layout.forSurface(3840, 1200, fullHd.stereoHeight))
        assertEquals(RokidDisplayMode.UNKNOWN, RokidDisplayMode.fromReport(2, max = true))
        assertNull(GlassesDisplayMode.UNKNOWN.forSurface(3840, 1200))
    }

    @Test fun vitureReportMappingAndInvalidPackets() {
        val payload = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        payload.putInt(12).putInt(-2)
        payload.putFloat(0.8f).putFloat(0f).putFloat(0.6f).putFloat(0f)
        val packet = viturePacket(0x7308, payload.array())
        val pose = VitureV2.parse(packet, packet.size) as VitureV2.Event.Pose
        assertEquals(0xFFFF_FFFEL, pose.tick)
        assertEquals(0.6f, pose.orientation.y, 0.0001f)
        assertEquals(0.8f, pose.orientation.w, 0.0001f)
        assertEquals(0f, pose.orientation.x, 0f)
        for (size in 0..31) assertNull(VitureV2.parse(packet, size))
        packet[7] = 0x77
        assertNull(VitureV2.parse(packet, packet.size))
        payload.putFloat(8, Float.NaN)
        assertNull(VitureV2.parse(viturePacket(0x7308, payload.array()), 64))
        assertEquals(VitureV2.Event.Ack(true), VitureV2.parse(viturePacket(0x2301, byteArrayOf(0)), 64))
        assertEquals(VitureV2.Event.Ack(false), VitureV2.parse(viturePacket(0x2301, byteArrayOf(1)), 64))
        assertEquals(VitureV2.Event.DisplayMode(GlassesDisplayMode.SIDE_BY_SIDE),
            VitureV2.parse(viturePacket(0x5141, byteArrayOf(0, 0x32)), 64))
        assertEquals(VitureV2.Event.DisplayMode(GlassesDisplayMode.UNKNOWN),
            VitureV2.parse(viturePacket(0x5141, byteArrayOf(0, 0x44)), 64))
    }

    @Test fun independentPoseClocksRejectReplayAndRecoverAcrossGaps() {
        val wrapped = DeviceTicks(wrapsAt32Bits = true)
        assertEquals(0L, wrapped.advance(0xFFFF_FFFFL, 5))
        assertEquals(1L, wrapped.advance(0, 10))
        assertNull(wrapped.advance(0xFFFF_FFFFL, 15))
        assertEquals(0L, wrapped.advance(42, 10 + PoseTimeline.STALE_NANOS + 1))
        val unwrapped = DeviceTicks(wrapsAt32Bits = false)
        assertEquals(0L, unwrapped.advance(1_000L, 5))
        assertNull(unwrapped.advance(1_000L, 6))
        assertNull(unwrapped.advance(999L, 7))
        assertEquals(10L, unwrapped.advance(1_010L, 10))
        for (clock in listOf(wrapped, unwrapped)) {
            val frozen = if (clock === wrapped) 42L else 1_010L
            for (second in 1L..5L) assertNull(clock.advance(frozen, second * 1_000_000_000L))
            assertEquals(0L, clock.advance(frozen + 1, 5_100_000_000L))
            assertEquals(1L, clock.advance(frozen + 2, 5_101_000_000L))
        }
    }

    @Test fun recenterKeepsAnIndependentOriginAndHoldsDirectionAcrossTrackingLoss() {
        val timeline = PoseTimeline()
        val left = Quaternion.axisAngle(Vector3.UP, 0.2f)
        assertFalse(timeline.recenter(1))
        assertTrue(timeline.accept(Quaternion.IDENTITY, 1))
        assertTrue(timeline.accept(left, 10_000_001))
        assertFalse(timeline.accept(left, 10_000_001))
        assertFalse(timeline.accept(Quaternion(Float.NaN, 0f, 0f, 1f), 10_000_002))
        assertFalse(timeline.accept(Quaternion.axisAngle(Vector3.UP, 2f), 11_000_001))
        assertEquals(0f, timeline.latest(11_000_001)!!.orientation.rotationDistance(left), 0.001f)
        val recovery = 10_000_001 + PoseTimeline.STALE_NANOS + 10
        assertNull(timeline.latest(recovery))
        assertNotNull(timeline.lastStable())
        assertFalse(timeline.recenter(recovery))
        assertTrue(timeline.accept(Quaternion.axisAngle(Vector3.UP, 2f), recovery))
        assertEquals(0f, timeline.latest(recovery)!!.orientation.rotationDistance(left), 0.001f)
        assertTrue(timeline.recenter(recovery))
        assertEquals(Quaternion.IDENTITY, timeline.latest(recovery)!!.orientation)
    }

    @Test fun rayNeoAndRokidReadOnlyDocumentedFields() {
        val ray = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN)
        ray.put(0, 0x99.toByte()).put(1, 0x65).put(2, 64)
        ray.putFloat(8, 9.81f).putFloat(20, 90f).putInt(40, -1)
        val sample = RayNeoAir.sample(ray.array(), 64)!!
        assertEquals(0xFFFF_FFFFL, sample.tick)
        assertEquals(9.81f, sample.acceleration.y, 0.0001f)
        assertEquals((Math.PI / 2).toFloat(), sample.rotationRate.y, 0.0001f)
        assertNull(RayNeoAir.sample(ray.array(), 55))
        ray.put(1, 0xC8.toByte()).put(8, 0).put(21, 0x3A).put(43, 1)
        assertEquals(RayNeoAir.DeviceInfo(0x3A, GlassesDisplayMode.SIDE_BY_SIDE), RayNeoAir.deviceInfo(ray.array(), 64))

        val rokid = RokidReports()
        val split = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN)
        split.put(0, 4).put(1, 1).putLong(9, 1825).putFloat(25, 9.81f)
        assertNull(rokid.sample(split.array(), 64))
        split.put(1, 2).putLong(9, 1826).putFloat(25, 0.5f)
        assertNull(rokid.sample(split.array(), 64))
        split.put(1, 1).putLong(9, 1826).putFloat(25, 9.81f)
        val pair = rokid.sample(split.array(), 64)!!
        assertEquals(1_826_000L, pair.tick)
        assertEquals(0.5f, pair.rotationRate.y, 0f)
        assertEquals(9.81f, pair.acceleration.y, 0f)
        assertNull(rokid.sample(split.array(), 63))
        val combined = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN)
        combined.put(0, 17).putLong(1, 2_100_000L).putFloat(13, 9.81f).putFloat(25, 0.25f)
        assertEquals(2_100_000L, rokid.sample(combined.array(), 64)!!.tick)
    }

    @Test fun gravityAndYawUseHeadCoordinates() {
        val filter = InertialOrientation(Quaternion.IDENTITY)
        val stationary = ImuSample(0, Vector3(0f, 9.81f, 0f), Vector3.ZERO)
        assertEquals(Quaternion.IDENTITY, filter.update(stationary, 0f))
        assertNull(filter.update(stationary.copy(acceleration = Vector3(0f, Float.NaN, 0f)), 0.01f))
        val turning = stationary.copy(rotationRate = Vector3(0f, (Math.PI / 2).toFloat(), 0f))
        repeat(99) { filter.update(turning, 0.01f) }
        val pose = filter.update(turning, 0.01f)!!
        val forward = pose.rotate(Vector3(0f, 0f, -1f))
        assertEquals(-1f, forward.x, 0.0002f)
        assertEquals(0f, forward.y, 0.0002f)
        assertEquals(0f, forward.z, 0.0002f)
        assertEquals(25.76f, verticalFov(50f), 0.03f)
    }

    @Test fun pitchAndRollUseTheSameRightHandedBasis() {
        val noseUp = Quaternion.axisAngle(Vector3(1f, 0f, 0f), (Math.PI / 2).toFloat())
        val rolled = Quaternion.axisAngle(Vector3(0f, 0f, 1f), (Math.PI / 2).toFloat())
        assertEquals(1f, noseUp.rotate(Vector3(0f, 0f, -1f)).y, 0.0001f)
        assertEquals(-1f, rolled.rotate(Vector3.UP).x, 0.0001f)
        assertEquals(0f, (noseUp * noseUp.inverse()).rotationDistance(Quaternion.IDENTITY), 0.001f)
    }

    @Test fun malformedInputSmokeTestIsBoundedAndDoesNotThrow() {
        val random = Random(1834)
        val rokid = RokidReports()
        repeat(2000) {
            val bytes = random.nextBytes(random.nextInt(100))
            val claimedLength = random.nextInt(-1, 110)
            VitureV2.parse(bytes, claimedLength)
            RayNeoAir.sample(bytes, claimedLength)
            RayNeoAir.deviceInfo(bytes, claimedLength)
            rokid.sample(bytes, claimedLength)
        }
    }

    private fun viturePacket(message: Int, payload: ByteArray): ByteArray {
        val out = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN)
        val checksum = payload.sumOf { it.toInt() and 255 }
        out.putShort(0x10).putShort(message.toShort()).putShort(payload.size.toShort()).putShort(checksum.toShort())
        return out.put(payload).array()
    }
}
