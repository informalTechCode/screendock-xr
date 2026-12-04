// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.audio

import org.junit.Assert.assertEquals
import org.junit.Test

class RecoveryCaptureWindowTest {
    @Test fun lateMicrophoneGetsTheFullRecordingInterval() {
        val window = RecoveryCaptureWindow(100)
        assertEquals(RecoveryStatus.STARTING, window.update(150, true, false, false))
        assertEquals(RecoveryStatus.STARTING, window.update(300, false, true, false))
        assertEquals(RecoveryStatus.RECORDING, window.update(30_099, false, false, true))
        assertEquals(RecoveryStatus.RECORDING, window.update(40_098, false, true, true))
        assertEquals(RecoveryStatus.FINISHED, window.update(40_099, false, true, true))
    }

    @Test fun eachInputIsRequiredBeforeRecordingStarts() {
        for (missing in 0..2) {
            val window = RecoveryCaptureWindow(0)
            assertEquals(RecoveryStatus.STARTING, window.update(29_999, missing != 0, missing != 1, missing != 2))
            assertEquals(RecoveryStatus.TIMED_OUT, window.update(30_000, true, true, true))
        }
    }
}
