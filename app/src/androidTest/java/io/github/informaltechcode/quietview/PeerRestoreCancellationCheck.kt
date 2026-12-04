// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import android.content.Intent
import android.os.Handler
import android.os.Looper
import io.github.informaltechcode.quietview.audio.AudioPlayback
import io.github.informaltechcode.quietview.capture.InputController
import io.github.informaltechcode.quietview.peer.PeerHost
import io.github.informaltechcode.quietview.peer.PeerSession
import io.github.informaltechcode.quietview.peer.peerPackages
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

internal fun ViewerInstrumentation.checkPeerRestoreCancellation() {
    checkExplicitPeerCancellation()
    checkPreparedPeerExpires()
    checkRestoreWaitsForBothWorkers()
}

private fun ViewerInstrumentation.checkExplicitPeerCancellation() = mainCall {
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
                check(!PeerSession.stage(otherPeer, JSONObject().put("transaction", UUID.randomUUID().toString()))) {
                    "A new restore started before the canceled preparation finished draining"
                }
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

private fun ViewerInstrumentation.checkPreparedPeerExpires() {
    val coordinator = peerPackages(targetContext.packageName).first()
    val before = JSONObject().put("layout", "original")
    val id = UUID.randomUUID().toString()
    val rolledBack = CountDownLatch(1)
    val applied = mutableListOf<JSONObject>()
    var holdRelease = false
    var finishRelease: (() -> Unit)? = null
    val previousHost = mainCall { PeerSession.host }
    try {
        mainCall {
            PeerSession.host = object : PeerHost {
                override fun availableForRestore() = true
                override fun status() = JSONObject()
                override fun snapshot() = before
                override fun restorePoint() = before
                override fun prepareRestore(data: JSONObject, ready: () -> Unit) {
                    if (holdRelease) finishRelease = ready else ready()
                }
                override fun applyRestore(data: JSONObject) {
                    applied.add(data)
                    rolledBack.countDown()
                }
            }
            check(PeerSession.stage(coordinator, JSONObject().put("transaction", id), timeoutMs = 150))
            PeerSession.prepare(coordinator, id) { check(it) }
            check(applied.isEmpty())
        }
        // No poll, incoming transaction, or lifecycle notification should be needed after preparation.
        check(rolledBack.await(5, TimeUnit.SECONDS)) { "Abandoned restore held the prepared viewer past its deadline" }
        mainCall {
            PeerSession.commit(coordinator, id) { check(!it) }
            check(!PeerSession.pendingRestore && applied == listOf(before))
        }

        // A cold peer can receive the committed decision before it has prepared its local capture workers.
        val retryId = UUID.randomUUID().toString()
        val decision = JSONObject().put("transaction", retryId)
        val expired = CountDownLatch(1)
        val replies = mutableListOf<Boolean>()
        mainCall {
            holdRelease = true
            check(PeerSession.stage(coordinator, decision, timeoutMs = 150))
            PeerSession.commit(coordinator, retryId) { replies.add(it) }
            check(finishRelease != null && replies.isEmpty())
            Handler(Looper.getMainLooper()).postDelayed({ expired.countDown() }, 250)
        }
        check(expired.await(5, TimeUnit.SECONDS))
        mainCall {
            check(!PeerSession.stage(coordinator, decision)) { "Replayed while the expired commit was still preparing" }
            check(applied == listOf(before) && replies.isEmpty())
            checkNotNull(finishRelease).invoke()
            check(applied == listOf(before, before) && replies == listOf(false)) { "Late commit release skipped rollback" }
            holdRelease = false
            check(PeerSession.stage(coordinator, decision))
            PeerSession.commit(coordinator, retryId) { replies.add(it) }
            check(applied == listOf(before, before, decision) && replies == listOf(false, true))
            check(!PeerSession.pendingRestore)
        }
    } finally {
        mainCall {
            PeerSession.clear()
            PeerSession.host = previousHost
        }
    }
}

private fun ViewerInstrumentation.checkRestoreWaitsForBothWorkers() {
    val activity = startActivitySync(Intent(targetContext, ViewerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    try {
        val inputs = field(activity, "inputs") as InputController
        val audio = field(activity, "audio") as AudioPlayback
        val pairing = field(activity, "pairing") as ViewerPairing
        val audioWorker = field(audio, "worker") as ExecutorService
        // Delay both workers without claiming a physical USB device.
        if (mainCall { inputs.rescan(); inputs.devices.isNotEmpty() }) return
        for (audioFirst in listOf(true, false)) {
            val unblockAudio = CountDownLatch(1)
            val unblockVideo = CountDownLatch(1)
            val audioDrained = CountDownLatch(1)
            val videoDrained = CountDownLatch(1)
            val prepared = CountDownLatch(1)
            try {
                mainCall {
                    audioWorker.execute { unblockAudio.await(15, TimeUnit.SECONDS) }
                    inputs.slots.first().worker.execute { unblockVideo.await(15, TimeUnit.SECONDS) }
                    pairing.prepareRestore(pairing.restorePoint()) { prepared.countDown() }
                    audio.afterRelease { audioDrained.countDown() }
                    inputs.afterReleases { videoDrained.countDown() }
                }
                (if (audioFirst) unblockAudio else unblockVideo).countDown()
                check((if (audioFirst) audioDrained else videoDrained).await(5, TimeUnit.SECONDS))
                check(prepared.count == 1L) { "Restore acknowledged while the other capture worker was still busy" }
                (if (audioFirst) unblockVideo else unblockAudio).countDown()
                check(prepared.await(5, TimeUnit.SECONDS)) { "Restore did not acknowledge both capture releases" }
            } finally {
                unblockAudio.countDown()
                unblockVideo.countDown()
            }
        }
    } finally {
        mainCall { activity.finish() }
    }
}
