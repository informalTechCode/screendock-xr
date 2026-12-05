// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.audio

import org.junit.Assert.assertEquals
import org.junit.Test

class RecoveryCaptureWindowTest {
    @Test fun firstFrameStartsThreeSecondHoldEvenWithoutFurtherFrames() {
        val window = RecoveryCaptureWindow(100)
        assertEquals(RecoveryStatus.STARTING, window.update(30_098, false))
        assertEquals(RecoveryStatus.RECORDING, window.update(30_099, true))
        assertEquals(RecoveryStatus.RECORDING, window.update(31_099, true))
        assertEquals(RecoveryStatus.RECORDING, window.update(33_098, false))
        assertEquals(RecoveryStatus.FINISHED, window.update(33_099, false))
    }

    @Test fun startupTimesOutWithoutAScreenFrame() {
        val window = RecoveryCaptureWindow(100)
        assertEquals(RecoveryStatus.STARTING, window.update(30_099, false))
        assertEquals(RecoveryStatus.TIMED_OUT, window.update(30_100, false))
    }

    @Test fun completionReportsWhichAudioInputsDeliveredSamplesAndStayedAvailable() {
        assertEquals(RecoveryStatus.FINISHED, recoveryResult(deviceAudio = true, microphone = true))
        assertEquals(RecoveryStatus.FINISHED_DEVICE_ONLY, recoveryResult(deviceAudio = true, microphone = false))
        assertEquals(RecoveryStatus.FINISHED_MIC_ONLY, recoveryResult(deviceAudio = false, microphone = true))
        assertEquals(RecoveryStatus.FINISHED_SCREEN_ONLY, recoveryResult(deviceAudio = false, microphone = false))
    }
}
