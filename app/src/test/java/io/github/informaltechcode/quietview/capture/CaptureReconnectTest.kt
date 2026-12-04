// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CaptureReconnectTest {
    private data class Card(val address: Int, val serial: String? = null)
    private val unique = CaptureCardIdentity(7, 12, null, false)

    @Test fun previouslyUniqueModelCanReturnAtANewAddress() {
        val returned = Card(19)
        assertEquals(returned, unique.returningCard(listOf(returned), Card::serial))
        assertNull(unique.returningCard(emptyList<Card>(), Card::serial))
    }

    @Test fun identicalCardsStayUnassignedWithoutAReadableSerial() {
        val first = Card(4)
        val second = Card(7)
        val shared = unique.copy(modelSeenTwice = true)
        assertNull(unique.returningCard(listOf(first, second), Card::serial))
        assertNull(shared.returningCard(listOf(first), Card::serial))
    }

    @Test fun serialSelectsTheSameCardAfterEnumerationOrderChanges() {
        val original = unique.copy(serial = "first", modelSeenTwice = true)
        val returning = Card(9, "first")
        val other = Card(8, "second")
        assertEquals(returning, original.returningCard(listOf(other, returning), Card::serial))
        assertNull(original.returningCard(listOf(other), Card::serial))
        assertNull(original.returningCard(listOf(returning), Card::serial))
        assertNull(original.returningCard(listOf(returning, Card(10, "first")), Card::serial))
        assertNull(original.returningCard(listOf(returning, Card(10)), Card::serial))
    }

    @Test fun unknownSerialCanWaitForPermissionButDifferentSerialIsRejected() {
        val original = unique.copy(serial = "first")
        val pending = Card(3)
        assertEquals(pending, original.returningCard(listOf(pending), Card::serial))
        assertNull(original.returningCard(listOf(pending.copy(serial = "different")), Card::serial))
    }
}
