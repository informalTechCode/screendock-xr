// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.setups

import android.content.Context
import io.github.informaltechcode.quietview.capture.ModePreference
import io.github.informaltechcode.quietview.capture.VideoFormat
import io.github.informaltechcode.quietview.geometry.INPUT_LIMIT
import io.github.informaltechcode.quietview.geometry.PictureFraming
import io.github.informaltechcode.quietview.geometry.PictureRotation
import io.github.informaltechcode.quietview.geometry.Plane
import io.github.informaltechcode.quietview.geometry.Size
import io.github.informaltechcode.quietview.peer.ViewerRole
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class CardModel(val vendor: Int, val product: Int, val title: String, val ambiguous: Boolean)
internal fun requiresCardChoice(model: CardModel, candidates: Int, assignedDisplays: Int): Boolean =
    candidates > 0 && (model.ambiguous || candidates > 1 || assignedDisplays > 1)
internal data class SavedInput(val plane: Plane, val card: CardModel?, val mode: ModePreference?)
internal data class ViewerSetup(val inputs: List<SavedInput>, val audioSlot: Int?, val tiled: Boolean) {
    fun encode() = JSONObject().put("audio", audioSlot ?: -1).put("tiled", tiled).put("inputs", JSONArray().apply {
        for ((p, card, mode) in inputs) put(JSONObject().apply {
            put("slot", p.slot)
            put("name", p.label)
            put("brightness", p.brightness)
            put("framing", p.framing.name)
            put("pictureRotation", p.pictureRotation.clockwiseDegrees)
            put("geometry", JSONArray(listOf(p.x, p.y, p.depth, p.yaw, p.size.width, p.size.height)))
            put("lock", p.locked)
            card?.let { put("card", JSONArray(listOf(it.vendor, it.product, it.title, it.ambiguous))) }
            mode?.let {
                val identity = JSONArray(listOf(it.format.name, it.width, it.height, it.interval100ns))
                it.pixelAspect?.let { aspect -> identity.put(aspect.toDouble()) }
                put("mode", identity)
            }
        })
    })

    companion object {
        fun decode(json: JSONObject): ViewerSetup {
            val rows = json.getJSONArray("inputs")
            require(rows.length() <= INPUT_LIMIT)
            val inputs = List(rows.length()) { index ->
                val row = rows.getJSONObject(index)
                val slot = row.getInt("slot").also { require(it in 0 until INPUT_LIMIT) }
                val g = row.getJSONArray("geometry")
                fun coordinate(i: Int) = g.getDouble(i).toFloat().also { require(it.isFinite()) }
                val plane = Plane(slot, coordinate(0), coordinate(1), coordinate(2), coordinate(3),
                    Size(coordinate(4), coordinate(5)), row.getBoolean("lock"),
                    brightness = row.getInt("brightness").coerceIn(10, 100), label = cleanName(row.optString("name")),
                    framing = PictureFraming.fromStored(row.optString("framing")),
                    pictureRotation = PictureRotation.fromStored(row.optInt("pictureRotation"))).bounded()
                val card = row.optJSONArray("card")?.let {
                    CardModel(it.getInt(0), it.getInt(1), cleanName(it.getString(2)), it.getBoolean(3))
                }
                val mode = row.optJSONArray("mode")?.let {
                    val aspect = if (it.length() < 5) null else it.getDouble(4).toFloat().also { value ->
                        require(value.isFinite() && value > 0f)
                    }
                    ModePreference(VideoFormat.valueOf(it.getString(0)), it.getInt(1), it.getInt(2), it.getInt(3), aspect)
                }
                SavedInput(plane, card, mode)
            }
            require(inputs.distinctBy { it.plane.slot }.size == inputs.size)
            val audio = json.optInt("audio", -1).takeIf { slot -> inputs.any { it.plane.slot == slot } }
            return ViewerSetup(inputs, audio, json.optBoolean("tiled"))
        }
    }
}

internal fun cleanName(value: String) = value.filterNot(Char::isISOControl).trim().take(60)

internal data class NamedSetup(
    val id: String,
    val name: String,
    val first: ViewerSetup,
    val companion: ViewerSetup? = null,
    val companion2: ViewerSetup? = null,
) {
    val sharedViewers: Map<ViewerRole, ViewerSetup> get() = buildMap {
        if (companion != null || companion2 != null) put(ViewerRole.PRIMARY, first)
        companion?.let { put(ViewerRole.COMPANION, it) }
        companion2?.let { put(ViewerRole.COMPANION2, it) }
    }

    fun encode() = JSONObject().put("v", if (companion2 == null) 1 else 2).put("id", id).put("name", name)
        .put("first", first.encode()).apply {
            companion?.let { put("companion", it.encode()) }
            companion2?.let { put("companion2", it.encode()) }
        }
    companion object {
        fun decode(json: JSONObject): NamedSetup {
            val version = json.getInt("v").also { require(it == 1 || it == 2) }
            val id = UUID.fromString(json.getString("id")).toString()
            val name = cleanName(json.getString("name")).also { require(it.isNotEmpty()) }
            return NamedSetup(id, name, ViewerSetup.decode(json.getJSONObject("first")),
                json.optJSONObject("companion")?.let(ViewerSetup::decode),
                if (version == 2) ViewerSetup.decode(json.getJSONObject("companion2")) else null)
        }
    }
}

internal class SetupLibrary(context: Context) {
    private val prefs = context.getSharedPreferences("named_setups_v1", Context.MODE_PRIVATE)
    fun list(): List<NamedSetup> = prefs.all.values.mapNotNull {
        runCatching { NamedSetup.decode(JSONObject(it as String)) }.getOrNull()
    }.sortedBy { it.name.lowercase() }

    fun save(setup: NamedSetup) {
        require(setup.id in prefs.all || prefs.all.size < 64) { "The setup library is full." }
        prefs.edit().putString(setup.id, setup.encode().toString()).apply()
    }

    fun delete(id: String) = prefs.edit().remove(id).apply()
}
