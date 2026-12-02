// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import io.github.informaltechcode.quietview.peer.PeerHost
import io.github.informaltechcode.quietview.peer.PeerSession
import io.github.informaltechcode.quietview.peer.peerPackages
import org.json.JSONObject
import java.util.UUID

internal fun ViewerInstrumentation.checkPeerRestoreCancellation() = mainCall {
    val (coordinator, otherPeer) = peerPackages(targetContext.packageName)
    val previousHost = PeerSession.host
    check(!PeerSession.pendingRestore)
    try {
        for (cancelBeforeReady in listOf(true, false)) {
            val before = JSONObject().put("layout", "original")
            val id = UUID.randomUUID().toString()
            val proposed = JSONObject().put("transaction", id)
            val applied = mutableListOf<JSONObject>()
            val replies = mutableListOf<Boolean>()
            lateinit var finishReleasingInputs: () -> Unit
            PeerSession.host = object : PeerHost {
                override fun availableForRestore() = true
                override fun status() = JSONObject()
                override fun snapshot() = before
                override fun restorePoint() = before
                override fun prepareRestore(data: JSONObject, ready: () -> Unit) { finishReleasingInputs = ready }
                override fun applyRestore(data: JSONObject) { applied.add(data) }
            }

            check(PeerSession.stage(coordinator, proposed))
            PeerSession.prepare(coordinator, id) { replies.add(it) }
            check(replies.isEmpty())
            PeerSession.commit(coordinator, id) { replies.add(it) }
            check(replies == listOf(false)) { "Committed before inputs finished releasing" }
            if (!cancelBeforeReady) finishReleasingInputs()

            PeerSession.cancel(otherPeer, id)
            PeerSession.cancel(coordinator, UUID.randomUUID().toString())
            check(PeerSession.pendingRestore && applied.isEmpty())
            PeerSession.cancel(coordinator, id)
            check(!PeerSession.pendingRestore)
            if (cancelBeforeReady) {
                check(applied.isEmpty())
                finishReleasingInputs()
            }
            check(replies == listOf(false, !cancelBeforeReady))
            check(applied == listOf(before)) { "Cancellation did not restore the original layout exactly once" }
            PeerSession.commit(coordinator, id) { replies.add(it) }
            check(replies == listOf(false, !cancelBeforeReady, false) && applied == listOf(before))
        }
    } finally {
        PeerSession.clear()
        PeerSession.host = previousHost
    }
}
