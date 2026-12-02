// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GlassesAudioTargetTest {
    // On the Aura puck the USB glasses port appeared to the app as its current built-in speaker.
    private val speakerId = 765

    private fun resolve(
        named: List<Int> = emptyList(),
        usbOutputs: List<Int> = emptyList(),
        speakers: List<Int> = listOf(speakerId),
        current: Int? = speakerId,
        canRetryPuckSpeaker: Boolean = true,
    ): Int? = chooseGlassesOutput(named, usbOutputs, speakers, current, canRetryPuckSpeaker)

    @Test fun uniqueNamedGlassesTakePriorityAcrossDevices() {
        assertEquals(57, resolve(named = listOf(57), usbOutputs = listOf(57, 62), canRetryPuckSpeaker = false))
    }

    @Test fun conflictingNamedOutputsCannotUseSpeakerFallback() {
        assertNull(resolve(named = listOf(57, 62)))
    }

    @Test fun verifiedPuckSelectsItsSoleCurrentSpeaker() {
        assertEquals(speakerId, resolve())
    }

    @Test fun genericSpeakerRequiresKnownPuckWithoutCompetingPlaybackPeripheral() {
        assertNull(resolve(canRetryPuckSpeaker = false))
    }

    @Test fun visibleUsbOutputBlocksGenericSpeakerFallback() {
        assertNull(resolve(usbOutputs = listOf(62)))
        assertNull(resolve(usbOutputs = listOf(62), current = 62))
    }

    @Test fun genericSpeakerMustBePresentUniqueAndCurrent() {
        assertNull(resolve(speakers = emptyList()))
        assertNull(resolve(speakers = listOf(speakerId, 8)))
        assertNull(resolve(current = null))
        assertNull(resolve(current = 8))
    }
}
