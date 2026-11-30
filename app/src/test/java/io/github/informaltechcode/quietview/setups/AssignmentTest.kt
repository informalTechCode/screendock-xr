// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.setups

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssignmentTest {
    private val model = CardModel(123, 456, "HDMI", false)

    @Test fun restoresAnUnambiguousAttachmentAndLeavesMissingCardDisconnected() {
        assertFalse(requiresCardChoice(model, 1, 1))
        assertFalse(requiresCardChoice(model.copy(ambiguous = true), 0, 2))
    }

    @Test fun asksForIdenticalCardsEvenWhenOnlyOneHasReconnected() {
        assertTrue(requiresCardChoice(model.copy(ambiguous = true), 1, 1))
        assertTrue(requiresCardChoice(model, 1, 2))
        assertTrue(requiresCardChoice(model, 2, 1))
    }
}
