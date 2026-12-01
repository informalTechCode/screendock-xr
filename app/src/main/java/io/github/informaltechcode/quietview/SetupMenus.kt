// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import android.app.AlertDialog
import android.hardware.usb.UsbDevice
import android.widget.LinearLayout
import io.github.informaltechcode.quietview.capture.connectionKey
import io.github.informaltechcode.quietview.peer.PeerLink
import io.github.informaltechcode.quietview.peer.isCompanion
import io.github.informaltechcode.quietview.peer.isSecondCompanion
import io.github.informaltechcode.quietview.setups.*
import org.json.JSONObject
import java.util.UUID

/** Paired records are owned by the primary package. Individual records stay in their viewer. */
internal class SetupMenus(
    private val dialogs: ViewerDialogs,
    private val library: SetupLibrary,
    private val peers: List<PeerLink>,
    viewerPackage: String,
    private val home: () -> Boolean,
    private val usable: () -> Boolean,
    private val snapshot: () -> ViewerSetup,
    private val cards: () -> List<UsbDevice>,
    private val cardName: (UsbDevice) -> String,
    private val restore: (JSONObject, JSONObject?) -> Unit,
) {
    private val peer = peers.first()
    private val companion = isCompanion(viewerPackage)
    private val supportsPairedSetups = !isSecondCompanion(viewerPackage)
    private data class Entry(val id: String, val name: String, val paired: Boolean)
    private data class Assignment(val companion: Boolean, val input: SavedInput, val choices: List<UsbDevice>,
        var key: String? = null, var resolved: Boolean = true)

    fun show() {
        val entries = library.list().map { Entry(it.id, it.name, it.paired) }
        if (!supportsPairedSetups || !companion || !peer.connected) return menu(entries)
        peer.request("list") { reply ->
            val rows = reply?.optJSONArray("rows")
            val shared = List(rows?.length() ?: 0) {
                val row = requireNotNull(rows).getJSONObject(it)
                Entry(row.getString("id"), row.getString("name"), true)
            }
            if (usable()) menu(entries + shared)
        }
    }

    private fun menu(entries: List<Entry>) {
        if (!usable()) return
        val pane = dialogs.body()
        lateinit var dialog: AlertDialog
        dialogs.action(pane, "Save this viewer") { dialog.dismiss(); newSetup(false) }
        if (supportsPairedSetups && home() && peer.status.optBoolean("home")) {
            dialogs.action(pane, "Save Primary and Companion") { dialog.dismiss(); newSetup(true) }
        }
        if (entries.isNotEmpty()) dialogs.section(pane, "Saved setups")
        for (entry in entries.sortedBy { it.name.lowercase() }) {
            dialogs.action(pane, entry.name + if (entry.paired) " · Primary + Companion" else "") {
                dialog.dismiss()
                if (entry.paired && companion) peer.request("read", JSONObject().put("id", entry.id)) {
                    if (usable()) it?.let { value -> manage(NamedSetup.decode(value)) } ?: unavailable()
                } else library.list().find { it.id == entry.id }?.let(::manage)
            }
        }
        dialog = dialogs.panel("Setups", pane)
    }

    private fun newSetup(paired: Boolean) {
        dialogs.name("Name this setup", "") { name ->
            val local = snapshot()
            val id = UUID.randomUUID().toString()
            if (!paired) write(NamedSetup(id, name, local))
            else peer.request("snapshot") { result ->
                if (usable()) {
                    if (result == null) unavailable()
                    else {
                        val other = ViewerSetup.decode(result)
                        val primary = if (companion) other else local
                        val secondary = if (companion) local else other
                        write(NamedSetup(id, name, primary, secondary))
                    }
                }
            }
        }
    }

    private fun write(setup: NamedSetup) {
        if (setup.paired && companion) peer.request("save", setup.encode()) {
            if (usable()) { if (it != null) show() else unavailable() }
        } else {
            try { library.save(setup); show() }
            catch (_: IllegalArgumentException) { dialogs.message("Setups", "The setup library is full. Delete a setup to make room.") }
        }
    }

    private fun manage(setup: NamedSetup) {
        dialogs.picker(setup.name, listOf("Load setup", "Rename", "Delete")) { index ->
            when (index) {
                0 -> if (setup.paired && (!home() || !peer.connected)) unavailable() else preview(setup)
                1 -> dialogs.name("Rename setup", setup.name) { write(setup.copy(name = it)) }
                2 -> dialogs.message("Delete setup", "Delete “${setup.name}”?") {
                    if (setup.paired && companion) peer.request("delete", JSONObject().put("id", setup.id)) {
                        if (usable()) { if (it != null) show() else unavailable() }
                    } else { library.delete(setup.id); show() }
                }
            }
        }
    }

    private fun unavailable() = dialogs.message("Paired setup unavailable",
        "Open ScreenDock XR and ScreenDock XR Companion from the same release in Home Space.")

    private fun preview(setup: NamedSetup) {
        // A paired restore can transfer cards between its two participants.
        fun availableCards() = cards().filter { card ->
            peers.none { other -> (!setup.paired || other !== peer) && other.owner(card.connectionKey) }
        }
        val available = availableCards()
        val targets = mutableListOf<Pair<Boolean, SavedInput>>()
        setup.first.inputs.forEach { targets.add((!setup.paired && companion) to it) }
        setup.companion?.inputs?.forEach { targets.add(true to it) }
        val rows = targets.map { (second, input) ->
            val model = input.card
            val choices = if (model == null) emptyList() else available.filter {
                it.vendorId == model.vendor && it.productId == model.product
            }
            val sameModelSlots = targets.count { (_, other) -> model != null && other.card?.vendor == model.vendor && other.card.product == model.product }
            val ambiguous = model != null && requiresCardChoice(model, choices.size, sameModelSlots)
            Assignment(second, input, choices, if (ambiguous) null else choices.singleOrNull()?.connectionKey, !ambiguous)
        }
        val body = dialogs.body()
        val primaryName = body.context.getString(R.string.primary_app_name)
        val companionName = body.context.getString(R.string.companion_app_name)
        val choicesPane = LinearLayout(body.context).apply { orientation = LinearLayout.VERTICAL }
        body.addView(choicesPane)
        lateinit var dialog: AlertDialog
        val apply = dialogs.action(body, "Load setup") {
            val now = availableCards()
            if (rows.any { row -> row.key != null && now.none { it.connectionKey == row.key } }) {
                dialog.dismiss()
                preview(setup)
            } else {
                dialog.dismiss()
                val tx = UUID.randomUUID().toString()
                fun packet(part: ViewerSetup, second: Boolean) = JSONObject().put("transaction", tx)
                    .put("setup", part.encode()).put("paired", setup.paired)
                    .put("missing", org.json.JSONArray(rows.filter { it.companion == second && it.input.card != null && it.choices.isEmpty() }
                        .map { it.input.plane.slot }))
                    .put("keys", JSONObject().apply {
                        rows.filter { it.companion == second && it.key != null }.forEach { put(it.input.plane.slot.toString(), it.key) }
                    })
                val primary = packet(setup.first, !setup.paired && companion)
                val secondary = setup.companion?.let { packet(it, true) }
                if (secondary != null && companion) restore(secondary, primary) else restore(primary, secondary)
            }
        }
        fun render() {
            choicesPane.removeAllViews()
            var heading: Boolean? = null
            for (row in rows) {
                if (heading != row.companion) {
                    val viewerName = if (!setup.paired) body.context.getString(R.string.app_name)
                        else if (row.companion) companionName else primaryName
                    dialogs.section(choicesPane, viewerName)
                    heading = row.companion
                }
                val plane = row.input.plane
                val title = plane.label.ifBlank { "Display ${plane.slot + 1}" }
                val selected = row.choices.find { it.connectionKey == row.key }
                val state = when {
                    selected != null -> cardName(selected)
                    !row.resolved -> "Choose which card"
                    row.input.card == null -> "Unassigned"
                    row.choices.isEmpty() -> "Missing · ${row.input.card.title}"
                    else -> "Leave disconnected"
                }
                val button = dialogs.action(choicesPane, "$title · $state") {
                    dialogs.picker(title, row.choices.map(cardName) + "Leave disconnected") { index ->
                        val key = row.choices.getOrNull(index)?.connectionKey
                        if (key != null) rows.filter { it !== row && it.key == key }.forEach { it.key = null; it.resolved = false }
                        row.key = key
                        row.resolved = true
                        render()
                    }
                }
                button.isEnabled = row.choices.isNotEmpty()
            }
            apply.isEnabled = rows.all { it.resolved }
        }
        render()
        setup.companion?.let { secondary ->
            for ((name, part) in listOf(primaryName to setup.first, companionName to secondary)) {
                val source = part.audioSlot?.let { "Display ${it + 1}" } ?: "Muted"
                dialogs.note(body, "$name audio · $source")
            }
        }
        dialog = dialogs.panel("Load ${setup.name}", body, "Cancel")
    }
}
