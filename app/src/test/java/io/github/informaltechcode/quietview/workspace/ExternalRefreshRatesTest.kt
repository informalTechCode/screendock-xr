// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalRefreshRatesTest {
    private val session = Any()
    private val sixty = ExternalDisplayMode(1, 1920, 1080, 60.000004f)
    private val ninety = sixty.copy(id = 2, hz = 90f)
    private val stereo = ninety.copy(id = 3, width = 3840)

    @Test fun offersDistinctRatesAtCurrentResolutionAndKeepsExplicitChoice() {
        val duplicate = sixty.copy(id = 4, hz = 60f)
        val fractional = sixty.copy(id = 5, hz = 59.94f)
        val supported = listOf(stereo, duplicate, ninety, fractional, sixty)
        val automatic = ExternalRefreshRates(session, sixty, supported, 0)
        assertEquals(listOf(fractional, sixty, ninety), automatic.modes)
        val requested = ExternalRefreshRates(session, sixty, supported, duplicate.id)
        assertEquals(listOf(fractional, duplicate, ninety), requested.modes)
        assertEquals(sixty, requested.active)
    }

    @Test fun choiceMustStillExistOnTheSamePresentationAndRaster() {
        val supported = listOf(sixty, ninety, stereo)
        val original = ExternalRefreshRates(session, sixty, supported, 0)
        assertTrue(original.acceptsChoice(original, ninety.id))
        assertFalse(original.acceptsChoice(original, stereo.id))
        val reconfigured = ExternalRefreshRates(session, stereo, supported, 0)
        assertFalse(reconfigured.acceptsChoice(original, ninety.id))
        assertTrue(reconfigured.acceptsChoice(original, 0))
        val reusedModeId = ExternalRefreshRates(session, sixty, listOf(sixty, ninety.copy(hz = 75f)), 0)
        assertFalse(reusedModeId.acceptsChoice(original, ninety.id))
        val reconnected = ExternalRefreshRates(Any(), sixty, supported, 0)
        assertFalse(reconnected.acceptsChoice(original, ninety.id))
        assertFalse(reconnected.acceptsChoice(original, 0))
    }
}
