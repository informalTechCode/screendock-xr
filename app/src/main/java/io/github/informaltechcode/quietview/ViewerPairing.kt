// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import android.app.Activity
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.os.SystemClock
import io.github.informaltechcode.quietview.capture.InputController
import io.github.informaltechcode.quietview.capture.InputStatus
import io.github.informaltechcode.quietview.capture.connectionKey
import io.github.informaltechcode.quietview.geometry.LayoutStore
import io.github.informaltechcode.quietview.peer.*
import io.github.informaltechcode.quietview.setups.*
import org.json.JSONObject

internal class ViewerPairing(
    private val activity: Activity,
    private val inputs: InputController,
    private val layout: LayoutStore,
    private val dialogs: ViewerDialogs,
    private val home: () -> Boolean,
    private val visible: () -> Boolean,
    private val tiled: () -> Boolean,
    private val desiredAudio: () -> Int?,
    private val playingAudio: () -> Int?,
    private val setAudio: (Int?) -> Unit,
    private val setLayout: (ViewerSetup) -> Unit,
    private val requestCamera: () -> Unit,
    private val redraw: () -> Unit,
    private val afterInputRelease: (() -> Unit) -> Unit,
    private val recoveryWindow: () -> Boolean = home,
) : PeerHost {
    val peers = peerPackages(activity.packageName).map { PeerLink(activity, it, redraw) }
    val peer get() = peers.first()
    fun owner(key: String): PeerLink? = peers.firstOrNull { it.owner(key) }
    private val hints = mutableMapOf<Int, SavedInput>()
    private val decisions = RestoreDecisions(activity)
    private var preparing = false
    private var preparedBefore: JSONObject? = null
    private var onResumeRestore: JSONObject? = null
    private var generation = 0
    val restoring get() = preparing || PeerSession.restoring || jobs.isNotEmpty()
    private val jobs = ArrayDeque<Pair<SavedInput, String>>()
    private var awaitingOwnerSince = 0L
    private var waitingForCamera = false
    private val heldStatuses = setOf(InputStatus.PERMISSION, InputStatus.OPENING, InputStatus.ACTIVE)
    val menus = SetupMenus(dialogs, SetupLibrary(activity), peers, activity.packageName, home, visible, ::saved,
        { inputs.rescan(); inputs.devices }, inputs::name, ::restore)

    fun registerWorkspaceClose(close: (() -> Unit) -> Unit) = WorkspaceHandoff.register(this, close)
    fun unregisterWorkspaceClose(afterReleases: (() -> Unit) -> Unit) = WorkspaceHandoff.unregister(this, afterReleases)

    fun closeOtherViewersForWorkspace(done: (List<String>) -> Unit) {
        val requestedAt = WorkspaceHandoff.begin(activity.packageName)
        if (requestedAt == null) { done(peers.map { it.name }); return }
        val failed = mutableListOf<String>()
        var remaining = peers.size
        for (peer in peers) peer.closeForWorkspace(requestedAt) { released ->
            if (!released) failed += peer.name
            if (--remaining == 0) {
                val current = WorkspaceHandoff.finish(requestedAt)
                done(if (current) failed else peers.map { it.name })
            }
        }
    }

    fun show() {
        PeerSession.host = this
        onResumeRestore?.let(::applyRestore)
        peers.forEach { it.start() }
        PeerSession.deliver()
        recoverLocalDecision()
    }

    fun hide() {
        generation++
        if (jobs.isNotEmpty()) onResumeRestore = restorePoint()
        PeerSession.detach(this)
        preparedBefore?.let { onResumeRestore = it }
        jobs.clear()
        waitingForCamera = false
        preparing = false
        peers.forEach { it.stop() }
    }

    fun savePendingRestore() = (preparedBefore ?: onResumeRestore ?: if (jobs.isNotEmpty()) restorePoint() else null)?.toString()
    fun restorePendingState(saved: String?) { onResumeRestore = saved?.let(::JSONObject) }

    private fun recoverLocalDecision() {
        val self = activity.packageName
        val packet = decisions.pending(self) ?: return
        PeerSession.acceptDecision(self, packet, decisions) {
            if (it) decisions.acknowledge(self, packet.getString("transaction"))
        }
    }

    fun tick() {
        recoverLocalDecision()
        for (link in peers) link.poll { status ->
            val packet = status.optJSONObject("sharedRestore") ?: return@poll
            if (visible() && PeerSession.host === this) {
                PeerSession.acceptDecision(link.sibling, packet, decisions) { applied ->
                    if (applied) link.request("ackRestore", JSONObject().put("transaction", packet.getString("transaction"))) {}
                }
            }
        }
        if (jobs.isEmpty() || preparing || waitingForCamera || inputs.slots.any { it.status == InputStatus.PERMISSION }) return
        val (input, key) = jobs.first()
        fun waitForWindow() {
            val notice = "Tap ${activity.getString(R.string.app_name)} to approve this input"
            if (inputs.slots[input.plane.slot].detail != notice) inputs.setupNotice(input.plane.slot, notice)
        }
        if (activity.checkSelfPermission(android.Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            if (activity.hasWindowFocus()) { waitingForCamera = true; requestCamera() }
            else waitForWindow()
            return
        }
        val device = inputs.devices.firstOrNull { it.connectionKey == key }
        // The last status reply can precede the remote viewer's confirmed release.
        if (device != null && owner(key) != null) {
            val now = SystemClock.elapsedRealtime()
            if (awaitingOwnerSince == 0L) awaitingOwnerSince = now
            if (now - awaitingOwnerSince < 2_000L) return
        }
        awaitingOwnerSince = 0L
        if (device != null && !inputs.stillGranted(device) && !activity.hasWindowFocus()) { waitForWindow(); return }
        jobs.removeFirst()
        if (matches(device, input) && owner(key) == null) {
            inputs.select(input.plane.slot, requireNotNull(device), input.mode)
        } else setMissing(input, if (device == null) "Missing card" else "Card unavailable")
    }

    fun cameraResult(approved: Boolean) {
        waitingForCamera = false
        if (!approved) {
            jobs.forEach { (input, _) -> setMissing(input, "Camera access denied") }
            jobs.clear()
        }
    }

    fun forget(slot: Int) {
        hints.remove(slot)
        jobs.removeAll { it.first.plane.slot == slot }
    }

    private fun setMissing(input: SavedInput, reason: String) {
        inputs.setupNotice(input.plane.slot, "$reason · ${input.card?.title.orEmpty()}")
    }

    private fun matches(device: UsbDevice?, saved: SavedInput) = device != null &&
        saved.card?.let { it.vendor == device.vendorId && it.product == device.productId } == true

    private fun saved(): ViewerSetup {
        val rows = layout.visible.map { p ->
            val slot = inputs.slots[p.slot]
            val device = slot.device
            val remembered = hints[p.slot]
            val model = device?.let {
                CardModel(it.vendorId, it.productId, it.productName?.let(::cleanName).orEmpty().ifBlank { "USB capture card" },
                    inputs.devices.count { other -> other.vendorId == it.vendorId && other.productId == it.productId } > 1)
            } ?: remembered?.card
            SavedInput(p, model, if (device == null) remembered?.mode else slot.preference)
        }
        return ViewerSetup(rows, desiredAudio(), tiled())
    }

    override fun status() = JSONObject().put("visible", true).put("home", home()).put("held", JSONObject().apply {
        for (slot in inputs.slots) if (slot.status in heldStatuses) slot.device?.let { put(it.connectionKey, slot.index) }
    })

    override fun availableForRestore() = home() && !preparing
    override fun availableForRecovery() = visible() && !preparing && recoveryWindow()
    override fun snapshot() = saved().encode().put("playing", playingAudio() ?: -1)
    override fun restorePoint() = JSONObject().put("setup", saved().encode())
            .put("keys", JSONObject().apply {
                for ((input, key) in jobs) put(input.plane.slot.toString(), key)
                for (slot in inputs.slots) if (slot.status in heldStatuses) {
                    slot.device?.let { put(slot.index.toString(), it.connectionKey) }
                }
            })

    private fun restore(local: JSONObject, remote: Map<PeerLink, JSONObject>) {
        if (preparing || PeerSession.restoring) return
        if (decisions.waitingFor(activity.packageName) || remote.keys.any { decisions.waitingFor(it.sibling) }) {
            dialogs.message("Shared restore in progress", "Open the viewers from the previous shared setup so they can finish loading it.")
            return
        }
        val started = generation
        if (remote.isEmpty()) {
            prepareRestore(local) { if (visible() && generation == started) applyRestore(local) }
            return
        }
        if (!home() || remote.keys.any { !it.connected }) return problem()
        val transaction = JSONObject().put("transaction", local.getString("transaction"))
        val commands = remote.mapValues { transaction }
        val before = restorePoint()
        preparing = true
        fun cancel() = remote.keys.forEach { it.request("cancel", transaction) {} }
        fun interrupted() {
            cancel()
            if (generation == started) {
                restorePrevious(before)
                if (visible()) problem()
            }
        }
        fun commit() {
            if (!visible() || !home() || generation != started) return interrupted()
            val self = activity.packageName
            val id = local.getString("transaction")
            if (!decisions.record(remote.mapKeys { it.key.sibling } + (self to local))) return interrupted()
            applyRestore(local)
            decisions.acknowledge(self, id)
            val cold = remote.keys.filter { !it.status.optBoolean("visible") }
            for ((link, packet) in remote) {
                link.request("finishRestore", packet) { result ->
                    if (result != null) decisions.acknowledge(link.sibling, id)
                }
            }
            if (cold.map { it.launch() }.any { !it } && visible()) {
                dialogs.message("Shared setup saved", "Open the remaining viewer to finish loading this setup.")
            }
        }
        requestAll("stageShared", remote) staged@{ staged ->
            if (!visible() || !staged || !home() || generation != started) {
                cancel()
                if (generation == started) {
                    preparing = false
                    if (visible()) problem()
                }
                return@staged
            }
            prepareRestore(local) {
                if (!visible() || !home() || generation != started) interrupted()
                else requestAll("prepare", commands) { ready ->
                    if (ready) commit() else interrupted()
                }
            }
        }
    }

    private fun requestAll(action: String, packets: Map<PeerLink, JSONObject>, complete: (Boolean) -> Unit) {
        var remaining = packets.size
        var succeeded = true
        for ((link, packet) in packets) link.request(action, packet) {
            if (it == null) succeeded = false
            if (--remaining == 0) complete(succeeded)
        }
    }

    private fun problem() = dialogs.message("Shared restore interrupted",
        "Check that the viewers in this setup can open in Home Space, then load it again.")

    override fun prepareRestore(data: JSONObject, ready: () -> Unit) {
        val setup = ViewerSetup.decode(data.getJSONObject("setup"))
        val keys = data.getJSONObject("keys")
        preparedBefore = restorePoint()
        preparing = true
        jobs.clear()
        setAudio(null)
        for (slot in inputs.slots) {
            val saved = setup.inputs.find { it.plane.slot == slot.index }
            val keep = slot.play != null && saved != null && slot.device?.connectionKey == keys.optString(slot.index.toString()) &&
                slot.preference == saved.mode
            if (!keep && slot.status != InputStatus.EMPTY) inputs.stop(slot.index)
        }
        afterInputRelease(ready)
    }

    override fun restorePrevious(data: JSONObject) {
        if (visible()) applyRestore(data)
        else {
            onResumeRestore = data
            preparedBefore = null
            preparing = false
        }
    }

    override fun applyRestore(data: JSONObject) {
        preparedBefore = null
        onResumeRestore = null
        preparing = false
        awaitingOwnerSince = 0L
        if (!visible()) return
        val setup = ViewerSetup.decode(data.getJSONObject("setup"))
        val keys = data.getJSONObject("keys")
        hints.clear()
        hints.putAll(setup.inputs.associateBy { it.plane.slot })
        jobs.clear()
        layout.replace(setup.inputs.map { it.plane })
        setLayout(setup)
        for (row in setup.inputs) {
            val index = row.plane.slot
            val key = keys.optString(index.toString())
            if (key.isNotEmpty()) {
                if (inputs.slots[index].play == null || inputs.slots[index].device?.connectionKey != key) jobs.addLast(row to key)
            } else if (row.card != null) {
                val missing = data.optJSONArray("missing")
                val reason = if ((0 until (missing?.length() ?: 0)).any { missing?.optInt(it) == index }) "Missing card" else "Unassigned"
                setMissing(row, reason)
            }
        }
        setAudio(setup.audioSlot)
        redraw()
    }

    fun changeAudio(slot: Int?) = setAudio(slot)
}
