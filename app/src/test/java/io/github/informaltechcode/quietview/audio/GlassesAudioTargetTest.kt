// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GlassesAudioTargetTest {
    // On the Aura puck the USB glasses port appeared to the app as a built-in speaker.
    private val speakerId = 765

    private fun resolve(
        named: List<Int> = emptyList(),
        puckSpeakers: List<Int> = listOf(speakerId),
        auraPuck: Boolean = true,
    ): Int? = chooseGlassesOutput(named, puckSpeakers, auraPuck)

    @Test fun uniqueNamedGlassesTakePriorityAcrossDevices() {
        assertEquals(57, resolve(named = listOf(57)))
        assertEquals(57, resolve(named = listOf(57), auraPuck = false))
    }

    @Test fun conflictingNamedOutputsCannotUseSpeakerFallback() {
        assertNull(resolve(named = listOf(57, 62)))
    }

    @Test fun verifiedPuckCanSelectItsSpeakerIndependentlyOfTheCurrentRoute() {
        assertEquals(speakerId, resolve())
    }

    @Test fun puckNamedSpeakerRequiresKnownPuck() {
        assertNull(resolve(auraPuck = false))
    }

    @Test fun puckNamedSpeakerMustBePresentAndUnique() {
        assertNull(resolve(puckSpeakers = emptyList()))
        assertNull(resolve(puckSpeakers = listOf(speakerId, 8)))
    }
}
