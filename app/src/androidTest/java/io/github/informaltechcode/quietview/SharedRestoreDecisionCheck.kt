// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import io.github.informaltechcode.quietview.peer.PeerHost
import io.github.informaltechcode.quietview.peer.PeerSession
import io.github.informaltechcode.quietview.peer.RestoreDecisions
import io.github.informaltechcode.quietview.peer.peerPackages
import org.json.JSONObject
import java.util.UUID

/** Lose one delivery and the other peer's acknowledgement after the coordinator decides. */
internal fun ViewerInstrumentation.checkSharedRestoreDecision() = mainCall {
    val self = targetContext.packageName
    val (first, second) = peerPackages(self)
    val id = UUID.randomUUID().toString()
    fun packet(name: String) = JSONObject().put("transaction", id).put("setup", name)
        .put("keys", JSONObject().put("0", "temporary-attachment"))
    val packets = listOf(self, first, second).associateWith(::packet)
    val decisions = RestoreDecisions(targetContext)
    val before = PeerSession.host
    val prefs = targetContext.getSharedPreferences("shared_restore_decisions", 0)
    val applied = mutableListOf<String>()
    fun receiver() = object : PeerHost {
        override fun availableForRestore() = true
        override fun status() = JSONObject()
        override fun snapshot() = JSONObject()
        override fun restorePoint() = JSONObject()
        override fun prepareRestore(data: JSONObject, ready: () -> Unit) = ready()
        override fun applyRestore(data: JSONObject) { applied += data.getString("setup") }
    }
    try {
        check(decisions.record(packets))
        for (viewer in packets.keys) {
            val stored = JSONObject(checkNotNull(prefs.getString(viewer, null)))
            check(stored.getString("setup") == viewer && stored.getJSONObject("keys").length() == 0)
            check(decisions.pending(viewer)?.getJSONObject("keys")?.length() == 1)
        }
        decisions.acknowledge(self, id)
        PeerSession.host = receiver()
        // Model the two recipient sandboxes with distinct sender receipt keys in this test process.
        PeerSession.acceptDecision(first, packets.getValue(first), decisions) { check(it) }
        PeerSession.host = null
        PeerSession.acceptDecision(second, packets.getValue(second), decisions) { check(!it) }
        val recovered = RestoreDecisions(targetContext)
        check(!recovered.record(packets))
        recovered.acknowledge(second, UUID.randomUUID().toString())
        check(recovered.pending(second) != null && recovered.pending(first) != null)
        PeerSession.host = receiver()
        PeerSession.acceptDecision(first, checkNotNull(recovered.pending(first)), recovered) { check(it) }
        recovered.acknowledge(first, id)
        PeerSession.acceptDecision(second, checkNotNull(recovered.pending(second)), recovered) { check(it) }
        recovered.acknowledge(second, id)
        check(applied == listOf(first, second) && packets.keys.none(recovered::waitingFor))
    } finally {
        packets.keys.forEach { decisions.acknowledge(it, id) }
        prefs.edit().remove("applied.$first").remove("applied.$second").commit()
        PeerSession.clear()
        PeerSession.host = before
    }
}
