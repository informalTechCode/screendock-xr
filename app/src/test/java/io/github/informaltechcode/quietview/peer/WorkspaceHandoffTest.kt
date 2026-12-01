// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.peer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceHandoffTest {
    @Test fun windowCreatedDuringCloseMustDrainBeforeEitherRequesterGetsItsAck() {
        val events = mutableListOf<String>()
        val state = WorkspaceHandoffState({ 100L }) { events += "cancel restore" }
        lateinit var firstDrained: () -> Unit
        lateinit var secondDrained: () -> Unit
        state.register("first") { firstDrained = it }
        state.closeViewers("primary", 90L, { events += "remove tasks" }) { events += "first ack $it" }
        state.register("new window") { secondDrained = it }
        state.closeViewers("companion", 91L, { error("removed tasks twice") }) { events += "second ack $it" }
        firstDrained()
        assertNull(state.begin("local"))
        assertEquals(listOf("cancel restore"), events)
        secondDrained()
        assertEquals(listOf("cancel restore", "remove tasks", "first ack true", "second ack true"), events)
    }

    @Test fun destroyedActivityStillOwnsItsInputsUntilTheWorkersDrain() {
        val state = WorkspaceHandoffState({ 200L }) {}
        lateinit var workersDrained: () -> Unit
        val window = Any()
        state.register(window) { error("called a destroyed activity") }
        state.unregister(window) { workersDrained = it }
        var removed = false
        var ack = false
        state.closeViewers("primary", 190L, { removed = true }) { ack = it }
        assertFalse(removed)
        assertFalse(ack)
        workersDrained()
        assertTrue(removed)
        assertTrue(ack)
        ack = false
        state.closeViewers("companion", 195L, {}) { ack = it }
        assertTrue(ack)
    }

    @Test fun delayedOlderConfirmationCannotCloseTheWinningViewer() {
        var now = 50L
        val state = WorkspaceHandoffState({ now }) {}
        val own = requireNotNull(state.begin("companion"))
        val results = mutableListOf<Boolean>()
        state.closeViewers("primary", 49L, { error("stale close") }) { results += it }
        assertTrue(state.finish(own))
        state.closeViewers("primary", 49L, { error("stale close after entry") }) { results += it }
        now = 51L
        val previous = requireNotNull(state.begin("companion"))
        now = 52L
        state.closeViewers("primary", now, {}) { results += it }
        assertFalse(state.finish(previous))
        assertEquals(listOf(false, false, true), results)
    }
}
