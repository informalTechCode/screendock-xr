// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import android.app.AlertDialog
import android.hardware.usb.UsbDevice
import android.widget.LinearLayout
import io.github.informaltechcode.quietview.capture.connectionKey
import io.github.informaltechcode.quietview.peer.PeerLink
import io.github.informaltechcode.quietview.peer.ViewerRole
import io.github.informaltechcode.quietview.peer.ViewerRole.*
import io.github.informaltechcode.quietview.setups.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Shared records are owned by the primary package. Individual records stay in their viewer. */
internal class SetupMenus(
    private val dialogs: ViewerDialogs,
    private val library: SetupLibrary,
    peers: List<PeerLink>,
    viewerPackage: String,
    private val home: () -> Boolean,
    private val usable: () -> Boolean,
    private val snapshot: () -> ViewerSetup,
    private val cards: () -> List<UsbDevice>,
    private val cardName: (UsbDevice) -> String,
    private val restore: (JSONObject, Map<PeerLink, JSONObject>) -> Unit,
) {
    private val role = ViewerRole.of(viewerPackage)
    private val links = peers.associateBy { ViewerRole.of(it.sibling) }
    private val primary = links[PRIMARY]
    private val groups = listOf(listOf(PRIMARY, COMPANION), listOf(PRIMARY, COMPANION2), ViewerRole.entries)
    private data class Entry(val id: String, val name: String, val viewers: List<ViewerRole>)
    private data class Assignment(val viewer: ViewerRole, val input: SavedInput, val choices: List<UsbDevice>,
        var key: String? = null, var resolved: Boolean = true)

    fun show() {
        val entries = library.list().map { Entry(it.id, it.name, it.sharedViewers.keys.toList()) }
        if (primary?.connected != true) return menu(entries)
        primary.request("list", JSONObject().put("includeCompanion2", true)) { reply ->
            val rows = reply?.optJSONArray("rows")
            val shared = List(rows?.length() ?: 0) {
                val row = requireNotNull(rows).getJSONObject(it)
                val viewers = row.optJSONArray("viewers")?.let { ids ->
                    List(ids.length()) { ViewerRole.valueOf(ids.getString(it)) }
                } ?: listOf(PRIMARY, COMPANION)
                Entry(row.getString("id"), row.getString("name"), viewers)
            }.filter { role in it.viewers }
            if (usable()) menu(entries + shared)
        }
    }

    private fun menu(entries: List<Entry>) {
        if (!usable()) return
        val pane = dialogs.body()
        lateinit var dialog: AlertDialog
        dialogs.action(pane, "Save this viewer") { dialog.dismiss(); newSetup(emptyList()) }
        for (group in groups.filter { role in it && canSave(it) }) {
            val label = if (group.size == 3) "Save all three viewers"
                else group.joinToString(" and ", prefix = "Save ") { it.setupName }
            dialogs.action(pane, label) { dialog.dismiss(); newSetup(group) }
        }
        if (entries.isNotEmpty()) dialogs.section(pane, "Saved setups")
        for (entry in entries.sortedBy { it.name.lowercase() }) {
            val suffix = if (entry.viewers.isEmpty()) "" else entry.viewers.joinToString(" + ", prefix = " · ") { it.setupName }
            dialogs.action(pane, entry.name + suffix) {
                dialog.dismiss()
                if (entry.viewers.isNotEmpty() && primary != null) primary.request("read", JSONObject().put("id", entry.id)) {
                    if (usable()) it?.let { value -> manage(NamedSetup.decode(value)) } ?: unavailable(entry.viewers)
                } else library.list().find { it.id == entry.id }?.let(::manage)
            }
        }
        dialog = dialogs.panel("Setups", pane)
    }

    private fun canSave(viewers: List<ViewerRole>) = home() && viewers.filter { it != role }.all {
        links[it]?.let { peer -> peer.connected && peer.status.optBoolean("home") } == true
    }

    private fun newSetup(viewers: List<ViewerRole>) {
        dialogs.name("Name this setup", "") { name ->
            val local = snapshot()
            val id = UUID.randomUUID().toString()
            if (viewers.isEmpty()) write(NamedSetup(id, name, local))
            else {
                if (!canSave(viewers)) return@name unavailable(viewers)
                val parts = mutableMapOf(role to local)
                val remote = viewers.filter { it != role }.iterator()
                fun collect() {
                    if (!usable()) return
                    if (!remote.hasNext()) {
                        write(NamedSetup(id, name, parts.getValue(PRIMARY), parts[COMPANION], parts[COMPANION2]))
                        return
                    }
                    val viewer = remote.next()
                    links.getValue(viewer).request("snapshot") { result ->
                        if (!usable()) return@request
                        if (result == null) unavailable(viewers)
                        else {
                            parts[viewer] = ViewerSetup.decode(result)
                            collect()
                        }
                    }
                }
                collect()
            }
        }
    }

    private fun write(setup: NamedSetup) {
        if (setup.sharedViewers.isNotEmpty() && primary != null) primary.request("save", setup.encode()) {
            if (usable()) { if (it != null) show() else unavailable(setup.sharedViewers.keys) }
        } else {
            try { library.save(setup); show() }
            catch (_: IllegalArgumentException) { dialogs.message("Setups", "The setup library is full. Delete a setup to make room.") }
        }
    }

    private fun manage(setup: NamedSetup) {
        val viewers = setup.sharedViewers.keys
        dialogs.picker(setup.name, listOf("Load setup", "Rename", "Delete")) { index ->
            when (index) {
                0 -> if (viewers.isNotEmpty() && (!home() || viewers.any { it != role && links[it]?.connected != true }))
                    unavailable(viewers) else preview(setup)
                1 -> dialogs.name("Rename setup", setup.name) { write(setup.copy(name = it)) }
                2 -> dialogs.message("Delete setup", "Delete “${setup.name}”?") {
                    if (viewers.isNotEmpty() && primary != null) primary.request("delete", JSONObject().put("id", setup.id)) {
                        if (usable()) { if (it != null) show() else unavailable(viewers) }
                    } else { library.delete(setup.id); show() }
                }
            }
        }
    }

    private fun unavailable(viewers: Collection<ViewerRole>) = dialogs.message("Shared setup unavailable",
        "Open ${viewers.joinToString(" + ") { it.setupName }} from the same release in Home Space.")

    private fun preview(setup: NamedSetup) {
        val parts = setup.sharedViewers.ifEmpty { mapOf(role to setup.first) }
        // A shared restore can transfer cards among its participants.
        fun availableCards() = cards().filter { card ->
            links.none { (viewer, link) -> viewer !in parts && link.owner(card.connectionKey) }
        }
        val available = availableCards()
        val targets = parts.flatMap { (viewer, part) -> part.inputs.map { viewer to it } }
        fun matches(input: SavedInput, cards: List<UsbDevice>) = cards.filter { device ->
            input.card?.let { it.vendor == device.vendorId && it.product == device.productId } == true
        }
        val rows = targets.map { (viewer, input) ->
            val model = input.card
            val choices = matches(input, available)
            val sameModelSlots = targets.count { (_, other) -> model != null && other.card?.vendor == model.vendor && other.card.product == model.product }
            val ambiguous = model != null && requiresCardChoice(model, choices.size, sameModelSlots)
            Assignment(viewer, input, choices, if (ambiguous) null else choices.singleOrNull()?.connectionKey, !ambiguous)
        }
        val body = dialogs.body()
        val choicesPane = LinearLayout(body.context).apply { orientation = LinearLayout.VERTICAL }
        body.addView(choicesPane)
        lateinit var dialog: AlertDialog
        val apply = dialogs.action(body, "Load setup") {
            val now = availableCards()
            if (rows.any { row -> matches(row.input, now).map { it.connectionKey }.toSet() !=
                    row.choices.map { it.connectionKey }.toSet() }) {
                dialog.dismiss()
                preview(setup)
            } else {
                dialog.dismiss()
                val tx = UUID.randomUUID().toString()
                val packets = parts.mapValues { (viewer, part) ->
                    val assignments = rows.filter { it.viewer == viewer }
                    JSONObject().put("transaction", tx).put("setup", part.encode())
                        .put("missing", JSONArray(assignments.filter { it.input.card != null && it.choices.isEmpty() }
                            .map { it.input.plane.slot }))
                        .put("keys", JSONObject().apply {
                            assignments.filter { it.key != null }.forEach { put(it.input.plane.slot.toString(), it.key) }
                        })
                }
                val remote = packets.filterKeys { it != role }.mapKeys { (viewer, _) -> links.getValue(viewer) }
                restore(packets.getValue(role), remote)
            }
        }
        fun render() {
            choicesPane.removeAllViews()
            var heading: ViewerRole? = null
            for (row in rows) {
                if (heading != row.viewer) {
                    dialogs.section(choicesPane, body.context.getString(row.viewer.appName))
                    heading = row.viewer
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
        if (parts.size > 1) {
            for ((viewer, part) in parts) {
                val name = body.context.getString(viewer.appName)
                val source = part.audioSlot?.let { "Display ${it + 1}" } ?: "Muted"
                dialogs.note(body, "$name audio · $source")
            }
        }
        dialog = dialogs.panel("Load ${setup.name}", body, "Cancel")
    }
}
