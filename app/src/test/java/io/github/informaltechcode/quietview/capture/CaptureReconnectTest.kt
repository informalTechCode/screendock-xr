// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CaptureReconnectTest {
    private data class Card(val address: Int, val serial: String? = null, val port: String? = null)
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

    @Test fun aSolitaryTwinOnTheWrongPortCannotTakeTheDelayedCardsPlace() {
        val assigned = unique.copy(serial = "factory", portPath = "hub/1")
        val first = Card(6, "factory", "hub/2")
        val returning = Card(7, "factory", "hub/1")
        assertNull(assigned.returningCard(listOf(first), Card::serial, Card::port))
        assertNull(assigned.copy(serial = null).returningCard(listOf(first), Card::serial, Card::port))
        assertEquals(returning, assigned.returningCard(listOf(first, returning), Card::serial, Card::port))
        val unknown = first.copy(serial = null, port = null)
        assertEquals(unknown, assigned.returningCard(listOf(unknown), Card::serial, Card::port))
        assertEquals(first, assigned.copy(portPath = null).returningCard(listOf(first), Card::serial, Card::port))
    }

    @Test fun aSavedPortRequiresPositiveVerificationBeforeCaptureOpens() {
        val assigned = unique.copy(serial = "factory", portPath = "hub/1")
        val unverified = Card(6, "factory", null)
        assertEquals(unverified, assigned.returningCard(listOf(unverified), Card::serial, Card::port))
        assertNull(assigned.returningCard(listOf(unverified), Card::serial, Card::port, allowUnverifiedPort = false))
        val verified = unverified.copy(port = "hub/1")
        assertEquals(verified, assigned.returningCard(listOf(verified), Card::serial, Card::port, allowUnverifiedPort = false))
        val knownSerial = assigned.observeModel(listOf("factory", "other"))
        assertEquals(unverified, knownSerial.returningCard(listOf(unverified), Card::serial, Card::port, allowUnverifiedPort = false))
        assertEquals(unverified, unique.returningCard(listOf(unverified), Card::serial, Card::port, allowUnverifiedPort = false))
    }

    @Test fun factorySerialTwinsStayWithTheirPhysicalPortsWhenEnumerationReverses() {
        val left = unique.copy(serial = "factory", portPath = "controller-a/1.2")
            .observeModel(listOf("factory", "factory"))
        val right = left.copy(portPath = "controller-a/1.4")
        val leftCard = Card(8, "factory", left.portPath)
        val rightCard = Card(3, "factory", right.portPath)
        val cards = listOf(rightCard, leftCard)
        assertEquals(leftCard, left.returningCard(cards, Card::serial, Card::port))
        assertEquals(rightCard, right.returningCard(cards, Card::serial, Card::port))
        assertNull(left.returningCard(listOf(rightCard), Card::serial, Card::port))
        assertEquals(leftCard, left.returningCard(listOf(leftCard), Card::serial, Card::port))
        assertNull(left.returningCard(listOf(rightCard, Card(5, "other")), Card::serial, Card::port))
        assertNull(left.returningCard(listOf(rightCard.copy(port = null)), Card::serial, Card::port))
    }

    @Test fun locationCanIdentifyAnUngrantedTwinButRejectsConflictingOrDuplicateEvidence() {
        val identity = unique.copy(serial = "factory", portPath = "controller-a/2")
            .observeModel(listOf("factory", "factory"))
        val pending = Card(6, port = identity.portPath)
        assertEquals(pending, identity.returningCard(listOf(pending, Card(5)), Card::serial, Card::port))
        assertNull(identity.returningCard(listOf(pending.copy(serial = "other")), Card::serial, Card::port))
        assertNull(identity.returningCard(listOf(pending, pending.copy(address = 7)), Card::serial, Card::port))
        assertNull(identity.returningCard(listOf(pending.copy(port = "controller-b/2")), Card::serial, Card::port))
        assertNull(identity.copy(portPath = "").returningCard(listOf(pending.copy(port = "")), Card::serial, Card::port))
    }

    @Test fun aDifferentModelOnTheSavedPortIsIneligible() {
        val identity = unique.copy(portPath = "hub/2").observeModel(listOf(null, null))
        val inventory = listOf(7 to 13, 8 to 12)
        val candidates = inventory.filter { (vendor, product) -> identity.matchesModel(vendor, product) }
        assertNull(identity.returningCard(candidates, { null }, { "hub/2" }))
    }

    @Test fun previouslyVerifiedDistinctSerialWinsAfterTheCardsMoveAndTheOtherPortReturnsFirst() {
        val original = unique.copy(serial = "a", portPath = "left").observeModel(listOf("a", "b"))
        val other = Card(6, "b", "left")
        val moved = Card(9, "a", "right")
        assertNull(original.returningCard(listOf(other), Card::serial, Card::port))
        assertEquals(moved, original.returningCard(listOf(moved), Card::serial, Card::port))
        assertEquals(moved, original.returningCard(listOf(other.copy(serial = null), moved), Card::serial, Card::port))
    }

    @Test fun unresolvedAndCollidingSerialsCannotGainUniquenessFromPartialEnumeration() {
        val waiting = unique.copy(serial = "a").observeModel(listOf("a", null, null))
        val partial = listOf(Card(1, "a"), Card(2, "b"))
        assertNull(waiting.observeModel(listOf("a", "b"), assigned = false).returningCard(partial, Card::serial))
        val distinct = waiting.observeModel(listOf("a", "b", "c"))
        assertEquals(CaptureSerialHistory.UNIQUE, distinct.serialHistory)
        val expanded = distinct.observeModel(listOf("a", "b", "c", null), assigned = false)
        assertEquals(CaptureSerialHistory.UNKNOWN, expanded.serialHistory)
        val duplicate = distinct.observeModel(listOf("a", "b", "a"), assigned = false)
        assertEquals(CaptureSerialHistory.DUPLICATED, duplicate.observeModel(listOf("a", "b", "c")).serialHistory)
        assertNull(duplicate.returningCard(partial, Card::serial))
    }
}
