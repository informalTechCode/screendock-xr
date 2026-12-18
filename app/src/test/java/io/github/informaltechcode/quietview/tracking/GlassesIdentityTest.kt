// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.tracking

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassesIdentityTest {
    @Test fun trackedUsbIdentitiesSelectTheirDrivers() {
        assertEquals(GlassesDriver.VITURE_PRO_2, glassesDriver(0x35CA, 0x1301) { null })
        for (productId in listOf(0x1011, 0x1013, 0x1015, 0x1017, 0x101B)) {
            assertEquals(GlassesDriver.VITURE_ONE, glassesDriver(0x35CA, productId) { null })
        }
        for (productId in listOf(0x1019, 0x101D)) assertEquals(GlassesDriver.VITURE_PRO, glassesDriver(0x35CA, productId) { null })
        for (productId in listOf(0x1121, 0x1131, 0x1141, 0x1151)) {
            assertEquals(GlassesDriver.VITURE_LUMA, glassesDriver(0x35CA, productId) { null })
        }
        assertEquals(GlassesDriver.RAYNEO_AIR, glassesDriver(0x1BBB, 0xAF50) { null })
        assertEquals(GlassesDriver.RAYNEO_AIR, glassesDriver(0x22D9, 0x1234) { "TCL RayNeo Air 2" })
        assertEquals(GlassesDriver.RAYNEO_GT, glassesDriver(0x3941, 0xAF50) { null })
        assertEquals(GlassesDriver.ROKID_AIR, glassesDriver(0x04D2, 0x162F) { " Rokid Air " })
        assertEquals(GlassesDriver.ROKID_AIR, glassesDriver(0x04D2, 0x162F) { "Rokid" })
        assertEquals(GlassesDriver.ROKID_MAX_2, glassesDriver(0x04D2, 0x2002) { "Rokid Max2" })
        assertEquals(GlassesDriver.ROKID_MAX, glassesDriver(0x04D2, 0x162F) { "Rokid Max" })
        assertEquals(GlassesDriver.ROKID_MAX, glassesDriver(0x04D2, 0x162F) { "ROKID MAX Pro" })
        assertEquals(43f, GlassesDriver.VITURE_ONE.vitureFov, 0f)
        assertEquals(46f, GlassesDriver.VITURE_PRO.vitureFov, 0f)
        assertEquals(50f, GlassesDriver.VITURE_LUMA.vitureFov, 0f)
        // Luma Ultra and Beast need the vendor SDK. The GT firmware updater and unnamed devices stay display-only.
        for (productId in listOf(0x1101, 0x1104, 0x1201, 0x1211)) assertNull(glassesDriver(0x35CA, productId) { null })
        assertNull(glassesDriver(0x3941, 0xAF51) { null })
        assertNull(glassesDriver(0x22D9, 0x1234) { "Phone" })
        assertNull(glassesDriver(0x1BBB, 0x1234) { null })
        assertNull(glassesDriver(0x04D2, 0x162F) { "Keyboard" })
        assertNull(glassesDriver(0x04D2, 0x162F) { null })
        assertNull(glassesDriver(0x04D2, 0x2002) { null })
        assertNull(glassesDriver(0x04D2, 0x1234) { "Rokid Max" })
        assertNull(glassesDriver(0x3318, 0x0438) { "XREAL One" })
    }

    @Test fun xrealUsbEthernetModelsAreExactIdentities() {
        assertEquals(XrealGlasses.AURA, XrealGlasses.of(0x3318, 0x043a))
        assertEquals(XrealGlasses.ONE, XrealGlasses.of(0x3318, 0x0438))
        assertEquals(XrealGlasses.ONE_PRO, XrealGlasses.of(0x3318, 0x0436))
        assertEquals(XrealGlasses.ONE_S, XrealGlasses.of(0x3318, 0x043e))
        assertEquals(XrealGlasses.ONE_PRO_PLUS, XrealGlasses.of(0x3318, 0x0444))
        // Recovery mode is one below each product ID.
        for (productId in listOf(0x0437, 0x0435, 0x0439, 0x043d, 0x0443)) assertNull(XrealGlasses.of(0x3318, productId))
        assertNull(XrealGlasses.of(0x3319, 0x043a))
        assertEquals(50f, XrealGlasses.ONE.diagonalFov, 0f)
        assertEquals(57f, XrealGlasses.ONE_PRO.diagonalFov, 0f)
        assertEquals(52f, XrealGlasses.ONE_S.diagonalFov, 0f)
        assertEquals(57f, XrealGlasses.ONE_PRO_PLUS.diagonalFov, 0f)
        assertEquals(XrealGlasses.ONE.sensorToHead, XrealGlasses.ONE_PRO.sensorToHead)
        assertEquals(XrealGlasses.ONE.sensorToHead, XrealGlasses.ONE_S.sensorToHead)
    }

    @Test fun xreal1sUsesItsTallerEyeRaster() {
        assertEquals(28.99f, XrealGlasses.ONE_S.verticalFovDegrees, .01f)
        assertEquals(verticalFov(57f, 1920, 1080), XrealGlasses.ONE_PRO_PLUS.verticalFovDegrees, .001f)
    }

    @Test fun oneAxesAreAHalfTurnAboutXFromAura() {
        // At rest a One reports gravity along -Y and a right turn as positive Y rotation.
        val filter = InertialOrientation(XrealGlasses.ONE.sensorToHead)
        val level = ImuSample(0, Vector3(0f, -9.81f, 0f), Vector3.ZERO)
        assertEquals(0f, filter.update(level, 0f)!!.rotationDistance(Quaternion.IDENTITY), .0001f)
        val turningRight = level.copy(rotationRate = Vector3(0f, (Math.PI / 2).toFloat(), 0f))
        repeat(99) { filter.update(turningRight, .01f) }
        val forward = filter.update(turningRight, .01f)!!.rotate(Vector3(0f, 0f, -1f))
        assertEquals(1f, forward.x, .0002f)
        assertEquals(0f, forward.y, .0002f)
        assertEquals(Quaternion.IDENTITY, XrealGlasses.AURA.sensorToHead)
    }

    @Test fun oneProPlusSeparatesRightTurnsFromShoulderTilts() {
        val mount = XrealGlasses.ONE_PRO_PLUS.sensorToHead
        // Synthetic sensor directions for a 35° mount. The level accelerometer points opposite a right turn.
        val turn = Vector3(0f, .819152f, -.573576f)
        val tilt = Vector3(0f, .573576f, .819152f)
        val filter = InertialOrientation(mount)
        val level = ImuSample(0, turn * -9.81f, Vector3.ZERO)
        assertEquals(0f, filter.update(level, 0f)!!.rotationDistance(Quaternion.IDENTITY), .0001f)
        assertEquals(-1f, mount.rotate(turn).y, .0001f)
        assertEquals(0f, mount.rotate(turn).z, .0001f)
        assertEquals(0f, mount.rotate(tilt).y, .0001f)
        assertEquals(-1f, mount.rotate(tilt).z, .0001f)
        assertEquals(1f, mount.rotate(Vector3(1f, 0f, 0f)).x, .0001f)
    }

    @Test fun rayNeoAirNamesUseTheStandardProfile() {
        for (name in listOf("RayNeo Air 3S Pro", "TCL RayNeo Air 3s Pro", "RayNeo Air 2s", " rayneo air 3 ", "TCL NxtWear Air", "RayNeo Air3")) {
            assertTrue(name, isRayNeoAirName(name))
        }
        for (name in listOf(null, "RayNeo X2", "RayNeo GT", "Airwave RayNeo", "RayNeo Airflow", "Rokid Air")) {
            assertFalse(name.toString(), isRayNeoAirName(name))
        }
    }

    @Test fun rayNeoMountsLevelTheRecordedGtCaptures() {
        fun tiltFromUp(mount: Quaternion, gravity: Vector3): Double {
            val up = mount.rotate(gravity * (1f / gravity.length()))
            return Math.toDegrees(kotlin.math.acos(up.y.toDouble().coerceIn(-1.0, 1.0)))
        }
        // Level poses recorded on worn glasses (m/s²). GT Max is board 0x41.
        val gtMax = RayNeoAir.mount(gt = true, board = 0x41)
        assertEquals(0.0, tiltFromUp(gtMax, Vector3(5.70f, 0f, 7.95f)), 1.0)
        val gt = RayNeoAir.mount(gt = true, board = RayNeoAir.GT_BOARD)
        assertEquals(0.0, tiltFromUp(gt, Vector3(.09f, 9.26f, 3.11f)), 8.0)
        // The GT Max permutation: head X is sensor -Y, head Y is sensor Z, head Z is sensor -X.
        val axes = Quaternion.axisAngle(Vector3(1f, 0f, 0f), Math.toRadians(-35.0).toFloat()) * gtMax
        val mapped = axes.rotate(Vector3(1f, 2f, 3f))
        assertEquals(-2f, mapped.x, .0001f)
        assertEquals(3f, mapped.y, .0001f)
        assertEquals(-1f, mapped.z, .0001f)
        assertEquals(Quaternion.IDENTITY, RayNeoAir.mount(gt = false, board = 0x30))
        val air4 = RayNeoAir.mount(gt = false, board = RayNeoAir.AIR_4_PRO_BOARD)
        assertEquals(Math.toRadians(20.0).toFloat(), air4.rotationDistance(Quaternion.IDENTITY), .0001f)
    }

    @Test fun rokidMax2AcceptsShortCombinedReportsOnly() {
        val report = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN)
        report.put(0, 17).putLong(1, 5_000_000L).putFloat(13, 9.81f).putFloat(25, .5f)
        val max2 = RokidReports(shortCombined = true)
        val sample = max2.sample(report.array(), ROKID_COMBINED_BYTES)!!
        assertEquals(5_000_000L, sample.tick)
        assertEquals(9.81f, sample.acceleration.y, 0f)
        assertEquals(.5f, sample.rotationRate.y, 0f)
        assertNull(max2.sample(report.array(), ROKID_COMBINED_BYTES - 1))
        assertNull(max2.sample(report.array(), 65))
        assertNull(RokidReports().sample(report.array(), ROKID_COMBINED_BYTES))
        assertEquals(5_000_000L, RokidReports().sample(report.array(), 64)!!.tick)
        report.put(0, 4).put(1, 1)
        assertNull(max2.sample(report.array(), ROKID_COMBINED_BYTES))
    }

    @Test fun rayNeoGtDiscardsBothTheStartupIntervalAndTheFirst150FreshSamples() {
        val ack = 100_000_000L
        val gt = RayNeoMotionClock(gt = true, ack)
        assertEquals(ack + 4_000_000_000L, gt.readyAt)
        repeat(200) { assertNull(gt.advance(it * 20L, ack + it * 2_000_000L)) }
        assertNull(gt.advance(39_999, gt.readyAt - 1))
        assertEquals(0f, gt.advance(40_020, gt.readyAt)!!, 0f)
        assertEquals(.002f, gt.advance(40_040, gt.readyAt + 2_000_000L)!!, .000001f)

        val sparse = RayNeoMotionClock(gt = true, ack)
        repeat(150) {
            val at = ack + it * 30_000_000L
            assertNull(sparse.advance(it * 300L, at))
            assertNull(sparse.advance(it * 300L, at + 1))
        }
        assertEquals(0f, sparse.advance(45_000, ack + 4_500_000_000L)!!, 0f)
        val air = RayNeoMotionClock(gt = false, ack)
        assertEquals(0f, air.advance(0, ack)!!, 0f)
        assertEquals(.002f, air.advance(20, ack + 2_000_000L)!!, .000001f)
    }

    @Test fun rayNeoGtPacketsCarryTheBoardIdInsteadOfALength() {
        val packet = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN)
        packet.put(0, 0x99.toByte()).put(1, 0x65).put(2, 0x41)
        packet.putFloat(12, 9.81f).putFloat(16, 90f).putInt(40, 21)
        val sample = RayNeoAir.sample(packet.array(), 64, gt = true)!!
        assertEquals(21L, sample.tick)
        assertEquals((Math.PI / 2).toFloat(), sample.rotationRate.x, .0001f)
        assertEquals(9.81f, sample.acceleration.z, 0f)
        // GT Max's board ID is not a valid Air length, and GT reports are always complete.
        assertNull(RayNeoAir.sample(packet.array(), 64))
        assertNull(RayNeoAir.sample(packet.array(), 60, gt = true))
        packet.put(1, 0xC8.toByte()).put(8, RayNeoAir.OPEN_IMU.toByte())
        assertTrue(RayNeoAir.acknowledges(packet.array(), 64, RayNeoAir.OPEN_IMU, gt = true))
        assertEquals(0x41, RayNeoAir.gtBoard(packet.array(), 64))
        assertNull(RayNeoAir.gtBoard(packet.array(), 63))
        assertFalse(RayNeoAir.acknowledges(packet.array(), 64, RayNeoAir.CLOSE_IMU, gt = true))
    }

    private fun vitureMotionFrame(payload: ByteBuffer): ByteArray {
        val body = payload.array().copyOf(payload.position())
        val frame = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN)
        frame.put(0, 0xFF.toByte()).put(1, 0xFC.toByte()).putShort(4, (body.size + 12).toShort()).putShort(14, 0x0201)
        frame.position(18)
        frame.put(body)
        val bytes = frame.array()
        frame.putShort(2, VitureMcu.crc16(bytes, 4, 18 + body.size).toShort())
        return bytes
    }

    @Test fun vitureMcuChecksumIsCrc16Xmodem() {
        assertEquals(0x31C3, VitureMcu.crc16("123456789".toByteArray(), 0, 9))
    }

    @Test fun vitureMcuCommandsAreFramedAndChecked() {
        val enable = VitureMcu.command(VitureMcu.ENABLE_IMU, 1)
        assertEquals(64, enable.size)
        assertEquals(listOf(0xFF, 0xFE, 13, 0, 0x15, 0, 1), listOf(0, 1, 4, 5, 14, 15, 18).map { enable[it].toInt() and 255 })
        val crc = (enable[2].toInt() and 255) or (enable[3].toInt() and 255 shl 8)
        assertEquals(VitureMcu.crc16(enable, 4, 19), crc)
        val rate = VitureMcu.command(VitureMcu.IMU_RATE, VitureMcu.IMU_RATE_240_HZ)
        assertEquals(0x18, rate[14].toInt())
        assertEquals(3, rate[18].toInt())
        // Commands are not motion frames.
        assertNull(VitureMcu.orientation(enable, 64))
    }

    @Test fun vitureMcuQuaternionMapsForwardLeftUpToHeadAxes() {
        val half = Math.toRadians(30.0) / 2
        val payload = ByteBuffer.allocate(36).order(ByteOrder.BIG_ENDIAN)
        payload.position(20)
        payload.putFloat(kotlin.math.cos(half).toFloat()).putFloat(0f).putFloat(0f).putFloat(kotlin.math.sin(half).toFloat())
        val frame = vitureMotionFrame(payload)
        val head = VitureMcu.orientation(frame, 64)!!
        // A turn about the glasses' up axis is a turn about head Y: forward swings left.
        val forward = head.rotate(Vector3(0f, 0f, -1f))
        assertEquals(-.5f, forward.x, .0001f)
        assertEquals(0f, forward.y, .0001f)
        // Damaged, truncated or foreign frames are ignored.
        val damaged = frame.copyOf().also { it[40] = (it[40] + 1).toByte() }
        assertNull(VitureMcu.orientation(damaged, 64))
        assertNull(VitureMcu.orientation(frame, 40))
        assertNull(VitureMcu.orientation(frame.copyOf().also { it[1] = 0xFD.toByte() }, 64))
    }

    @Test fun vitureMcuRejectsBadLongQuaternionsEvenWithValidCrcAndFiniteEulerPrefix() {
        for (w in listOf(0f, .8f, 1.2f, Float.NaN, Float.POSITIVE_INFINITY)) {
            val payload = ByteBuffer.allocate(36).apply {
                putFloat(20, w)
                position(36)
            }
            assertNull(VitureMcu.orientation(vitureMotionFrame(payload), 64))
        }
    }

    @Test fun vitureMcuEulerFramesMatchTheQuaternionConvention() {
        val payload = ByteBuffer.allocate(12).order(ByteOrder.BIG_ENDIAN).putFloat(10f).putFloat(-20f).putFloat(35f)
        val head = VitureMcu.orientation(vitureMotionFrame(payload), 64)!!
        // Reference: the same angles composed in forward-left-up axes, then mapped to head axes.
        val r = Math.toRadians(10.0) / 2
        val p = Math.toRadians(-20.0) / 2
        val y = Math.toRadians(35.0) / 2
        val cr = kotlin.math.cos(r); val sr = kotlin.math.sin(r)
        val cp = kotlin.math.cos(p); val sp = kotlin.math.sin(p)
        val cy = kotlin.math.cos(y); val sy = kotlin.math.sin(y)
        val forward = sr * cp * cy - cr * sp * sy
        val left = cr * sp * cy + sr * cp * sy
        val up = cr * cp * sy + sr * sp * cy
        val w = cr * cp * cy - sr * sp * sy
        val expected = Quaternion(-left.toFloat(), up.toFloat(), -forward.toFloat(), w.toFloat())
        val sign = if (head.w * expected.w < 0f) -1f else 1f
        assertEquals(expected.x, sign * head.x, 1e-5f)
        assertEquals(expected.y, sign * head.y, 1e-5f)
        assertEquals(expected.z, sign * head.z, 1e-5f)
        assertEquals(expected.w, sign * head.w, 1e-5f)
        val nan = ByteBuffer.allocate(12).order(ByteOrder.BIG_ENDIAN).putFloat(Float.NaN).putFloat(0f).putFloat(0f)
        assertNull(VitureMcu.orientation(vitureMotionFrame(nan), 64))
        assertNull(VitureMcu.orientation(vitureMotionFrame(ByteBuffer.allocate(8).apply { position(8) }), 64))
    }
}
