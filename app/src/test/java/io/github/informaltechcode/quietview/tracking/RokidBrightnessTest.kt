// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.tracking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RokidBrightnessTest {
    @Test fun modelScaleAndReadbackDriveReportedSetting() {
        for ((scale, start, change) in listOf(
            Triple(RokidBrightnessScale.AIR, 6, 3), Triple(RokidBrightnessScale.MAX, 32, 80),
        )) {
            var deviceLevel = start
            var transfers = 0
            val register = RokidBrightnessRegister(scale) { type, request, value, index, bytes ->
                assertEquals(2, index)
                transfers++
                if (type == 0xc0) {
                    assertEquals(0x82, request)
                    assertEquals(0, value)
                    bytes[0] = deviceLevel.toByte()
                } else {
                    assertEquals(0x40, type)
                    assertEquals(2, request)
                    assertEquals(listOf(1.toByte()), bytes.toList())
                    assertEquals(change, value)
                    deviceLevel = value
                }
                1
            }
            assertEquals(change, register.setAndRead(change) { true })
            assertEquals(3, transfers)
            assertEquals(change, register.setAndRead(change) { true })
            assertEquals(4, transfers)
        }
    }

    @Test fun unsupportedLevelFailedReadAndCancelledSessionSendNoWrites() {
        var returned = 1
        var reading = 2
        val register = RokidBrightnessRegister(RokidBrightnessScale.AIR) { type, _, _, _, data ->
            assertEquals(0xc0, type)
            data[0] = reading.toByte()
            returned
        }
        assertNull(register.setAndRead(8) { true })
        assertNull(register.setAndRead(1) { false })
        reading = 80
        assertNull(register.setAndRead(2) { true })
        returned = 0
        assertNull(register.read())
    }

    @Test fun failedWriteAndIgnoredWriteReportWhatTheDeviceConfirmed() {
        var writeResult = -1
        val register = RokidBrightnessRegister(RokidBrightnessScale.MAX) { type, _, _, _, data ->
            if (type == 0xc0) {
                data[0] = 60
                1
            } else writeResult
        }
        assertNull(register.setAndRead(43) { true })
        assertNull(register.setAndRead(40) { true })
        writeResult = 0
        assertNull(register.setAndRead(40) { true })
        writeResult = 1
        assertEquals(60, register.setAndRead(40) { true })
    }
}
