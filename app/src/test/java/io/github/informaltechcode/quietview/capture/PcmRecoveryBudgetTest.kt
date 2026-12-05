// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.capture

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PcmRecoveryBudgetTest {
    @Test fun terminalReadTimeoutCarriesDiagnosticIntoReopenButOtherErrorsStayFinal() {
        val detail = "The selected alternate remained active without delivering PCM."
        val timeout = pcmReadFailure(110, detail)
        assertTrue(timeout is PcmReadTimeout)
        assertTrue(timeout.message.orEmpty().contains(detail))

        for (errno in listOf(1, 2, 5, 13, 16, 19, 28, 34, 71, 108)) {
            val failure = pcmReadFailure(errno)
            assertTrue("Unexpected reopen for read error $errno", failure is UsbStreamException)
            assertEquals(errno, (failure as UsbStreamException).error)
        }
    }

    @Test fun zeroAndMissingSubmissionsStayInOneConfirmationUntilActualPcm() {
        var now = 0L
        val reads = listOf(0, MISSING_ENDPOINT, NO_VALID_PCM, MISSING_ENDPOINT, 192).iterator()
        val result = confirmAudioPcm(750_000_000L, { now }) { delayMs ->
            now += delayMs * 1_000_000L
            reads.next()
        }
        assertEquals(192, result)
        assertFalse(reads.hasNext())
    }

    @Test fun confirmationHonorsRemainingStallTimeAndPreservesTheFinalTransportError() {
        for ((input, expected) in listOf(0 to -110, NO_VALID_PCM to -110, MISSING_ENDPOINT to MISSING_ENDPOINT, -19 to -19)) {
            var now = 730_000_000L
            val result = confirmAudioPcm(750_000_000L, { now }) { delayMs ->
                now += delayMs * 1_000_000L
                input
            }
            assertEquals(expected, result)
            assertEquals(if (input == -19) 738_000_000L else 750_000_000L, now)
        }
    }

    @Test fun ordinaryStallsGetOneProbePerGapAndDoNotSpendAnEpisode() {
        val budget = PcmRecoveryBudget()
        repeat(20) { index ->
            assertTrue(budget.firstProbeForGap())
            assertFalse(budget.firstProbeForGap())
            budget.receivedPcm(index * 1_000L)
        }
        assertTrue(budget.begin(20_000))
    }

    @Test fun repeatedLossWithoutFiveSecondsOfHealthyPcmCannotRearm() {
        val budget = PcmRecoveryBudget()
        assertTrue(budget.begin(0))
        for (ms in 0L..4_900L step 100L) budget.receivedPcm(ms)
        assertFalse(budget.begin(4_999))
        // A 250 ms gap interrupts the healthy interval.
        for (ms in 5_150L..10_050L step 100L) budget.receivedPcm(ms)
        assertFalse(budget.begin(10_050))
        budget.receivedPcm(10_150)
        assertTrue(budget.begin(10_150))
    }

    @Test fun rateLimitSlidesAndAllowsAnotherLossOnTheSameLongRunningSession() {
        val budget = PcmRecoveryBudget()
        assertTrue(budget.begin(1_000))
        for (ms in 1_001L..6_001L step 100L) budget.receivedPcm(ms)
        assertTrue(budget.begin(6_100))
        for (ms in 6_101L..11_101L step 100L) budget.receivedPcm(ms)
        assertFalse(budget.begin(60_999))
        assertTrue(budget.begin(61_000))
        assertFalse(budget.begin(180_000)) // Time without PCM never replenishes healthy capture.
    }
}
