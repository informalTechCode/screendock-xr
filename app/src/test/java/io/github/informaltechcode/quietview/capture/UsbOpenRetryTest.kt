// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UsbOpenRetryTest {
    @Test fun allowsOnlyTwoDelayedRetriesForTransientStartupFailures() {
        for (error in listOf(5, 11, 71, 110)) {
            assertEquals(500L, usbOpenRetryDelay(error, 0))
            assertEquals(1_500L, usbOpenRetryDelay(error, 1))
            assertNull(usbOpenRetryDelay(error, 2))
        }
    }

    @Test fun permissionOwnershipDisconnectAndUnsupportedModeFailuresAreFinal() {
        for (error in listOf(1, 13, 16, 2001, 19, 108, 12, 28, 32, 34, 75)) {
            assertNull("Unexpected retry for USB error $error", usbOpenRetryDelay(error, 0))
        }
    }

    @Test fun resumingCanWaitBrieflyForThePreviousActivityToReleaseItsClaim() {
        assertEquals(500L, usbOpenRetryDelay(16, 0, resuming = true))
        assertEquals(1_500L, usbOpenRetryDelay(16, 1, resuming = true))
        assertNull(usbOpenRetryDelay(16, 2, resuming = true))
        assertNull(usbOpenRetryDelay(13, 0, resuming = true))
    }
}
