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
        assertEquals(GlassesDriver.RAYNEO_AIR, glassesDriver(0x1BBB, 0xAF50) { null })
        assertEquals(GlassesDriver.RAYNEO_GT, glassesDriver(0x3941, 0xAF50) { null })
        assertEquals(GlassesDriver.ROKID_AIR, glassesDriver(0x04D2, 0x162F) { " Rokid Air " })
        assertEquals(GlassesDriver.ROKID_MAX, glassesDriver(0x04D2, 0x162F) { "Rokid Max" })
        assertEquals(GlassesDriver.ROKID_MAX_2, glassesDriver(0x04D2, 0x2002) { null })
        // Legacy VITURE, the GT firmware updater and ambiguous Rokid names stay display-only.
        assertNull(glassesDriver(0x35CA, 0x101D) { "VITURE Pro XR" })
        assertNull(glassesDriver(0x3941, 0xAF51) { null })
        assertNull(glassesDriver(0x04D2, 0x162F) { "Rokid" })
        assertNull(glassesDriver(0x3318, 0x0438) { "XREAL One" })
    }

    @Test fun xrealUsbEthernetModelsAreExactIdentities() {
        assertEquals(XrealGlasses.AURA, XrealGlasses.of(0x3318, 0x043a))
        assertEquals(XrealGlasses.ONE, XrealGlasses.of(0x3318, 0x0438))
        assertEquals(XrealGlasses.ONE_PRO, XrealGlasses.of(0x3318, 0x0436))
        // Recovery mode is one below each product ID. 1S and One Pro+ lack permissive evidence.
        for (productId in listOf(0x0437, 0x0435, 0x043e, 0x0444)) assertNull(XrealGlasses.of(0x3318, productId))
        assertNull(XrealGlasses.of(0x3319, 0x043a))
        assertEquals(50f, XrealGlasses.ONE.diagonalFov, 0f)
        assertEquals(57f, XrealGlasses.ONE_PRO.diagonalFov, 0f)
    }

    @Test fun oneFamilyAxesAreAHalfTurnAboutXFromAura() {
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

    @Test fun rayNeoAirNamesUseTheStandardProfile() {
        for (name in listOf("RayNeo Air 3S Pro", "TCL RayNeo Air 3s Pro", "RayNeo Air 2s", " rayneo air 3 ")) {
            assertTrue(name, isRayNeoAirName(name))
        }
        for (name in listOf(null, "RayNeo X2", "RayNeo GT", "My RayNeo Air", "RayNeo Airflow")) {
            assertFalse(name.toString(), isRayNeoAirName(name))
        }
    }

    @Test fun rayNeoGtMountMapsTheFlatSensorBoardToHeadAxes() {
        val mount = Quaternion.axisAngle(Vector3(1f, 0f, 0f), Math.toRadians(-90.0).toFloat())
        val up = mount.rotate(Vector3(0f, 0f, 1f))
        assertEquals(1f, up.y, .0001f)
        val forward = mount.rotate(Vector3(0f, 1f, 0f))
        assertEquals(-1f, forward.z, .0001f)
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
        assertFalse(RayNeoAir.acknowledges(packet.array(), 64, RayNeoAir.CLOSE_IMU, gt = true))
    }
}
