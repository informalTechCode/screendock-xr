// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.capture

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StableCaptureInventoryTest {
    private val inventory = StableCaptureInventory()
    private val card = setOf("port/1")

    @Test fun waitsForALateCardAndThenForItToSettle() {
        assertFalse(inventory.ready(emptySet(), 0))
        assertFalse(inventory.ready(emptySet(), 8_000))
        assertFalse(inventory.ready(card, 9_000))
        assertFalse(inventory.ready(card, 10_499))
        assertTrue(inventory.ready(card, 10_500))
    }

    @Test fun staggeredCardsSettleTogetherRegardlessOfEnumerationOrder() {
        assertFalse(inventory.ready(card, 0))
        assertFalse(inventory.ready(setOf("port/1", "port/2"), 1_000))
        assertFalse(inventory.ready(setOf("port/2", "port/1"), 1_500))
        assertTrue(inventory.ready(setOf("port/2", "port/1"), 2_500))
    }

    @Test fun disappearanceAndChangedAddressesEachRestartTheWait() {
        assertFalse(inventory.ready(card, 0))
        assertTrue(inventory.ready(card, 1_500))
        assertFalse(inventory.ready(emptySet(), 2_000))
        assertFalse(inventory.ready(card, 3_000))
        val reconnected = setOf("port/3")
        assertFalse(inventory.ready(reconnected, 4_000))
        assertFalse(inventory.ready(reconnected, 4_500))
        assertTrue(inventory.ready(reconnected, 5_500))
    }

    @Test fun resetRequiresNewObservationsEvenForTheSameCard() {
        assertFalse(inventory.ready(card, 0))
        inventory.reset()
        assertFalse(inventory.ready(card, 30_000))
        assertTrue(inventory.ready(card, 31_500))
    }
}
