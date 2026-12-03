// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.geometry

import android.content.Context
import android.content.SharedPreferences

class LayoutStore(context: Context) {
    private val settings = context.getSharedPreferences("workspace", Context.MODE_PRIVATE)
    private var current = List(INPUT_LIMIT, ::load)
    private var mask = settings.getInt("displayMask", 3) and ((1 shl INPUT_LIMIT) - 1)
    val visible get() = current.filter { mask and (1 shl it.slot) != 0 }
    var matchFullSpaceCapture = settings.getBoolean("matchFullSpaceCapture", true)
        set(value) {
            field = value
            settings.edit().putBoolean("matchFullSpaceCapture", value).apply()
        }
    var fitHomeWindow = settings.getBoolean("fitHomeWindow", true)
        set(value) {
            field = value
            settings.edit().putBoolean("fitHomeWindow", value).apply()
        }

    operator fun get(index: Int): Plane = current[index]

    fun add(): Int? {
        val next = (0 until INPUT_LIMIT).firstOrNull { mask and (1 shl it) == 0 } ?: return null
        setMask(mask or (1 shl next))
        return next
    }

    fun remove(slot: Int) {
        setMask(mask and (1 shl slot).inv())
    }

    private fun setMask(value: Int) {
        mask = value
        settings.edit().putInt("displayMask", mask).apply()
    }

    fun update(plane: Plane) = update(listOf(plane))

    fun update(planes: List<Plane>) {
        val next = current.toMutableList()
        val editor = settings.edit()
        for (plane in planes) {
            val safe = plane.bounded()
            next[safe.slot] = safe
            editor.writePlane(safe)
        }
        current = next
        editor.apply()
    }

    fun replace(planes: List<Plane>) {
        require(planes.all { it.slot in 0 until INPUT_LIMIT })
        val bySlot = planes.associateBy { it.slot }
        require(bySlot.size == planes.size)
        val next = List(INPUT_LIMIT) { slot -> bySlot[slot]?.bounded() ?: initialPlane(slot) }
        val nextMask = bySlot.keys.fold(0) { bits, slot -> bits or (1 shl slot) }
        val editor = settings.edit().putInt("displayMask", nextMask)
        next.forEach { editor.writePlane(it) }
        current = next
        mask = nextMask
        editor.apply()
    }

    private fun SharedPreferences.Editor.writePlane(plane: Plane): SharedPreferences.Editor {
        val geometry = listOf(plane.x, plane.y, plane.depth, plane.yaw, plane.size.width, plane.size.height, if (plane.locked) 1 else 0)
        return putString("plane${plane.slot}", geometry.joinToString(","))
            .putInt("brightness${plane.slot}", plane.brightness)
            .putString("label${plane.slot}", plane.label)
            .putString("framing${plane.slot}", plane.framing.name)
            .putInt("pictureRotation${plane.slot}", plane.pictureRotation.clockwiseDegrees)
    }

    fun arrange(arrangement: Arrangement) = arrange(visible, arrangement).forEach(::update)

    private fun load(slot: Int): Plane {
        val fields = settings.getString("plane$slot", null)?.split(',')?.map { it.toFloatOrNull() }
            ?: return initialPlane(slot)
        if (fields.size != 7 || fields.any { it == null || !it.isFinite() }) return initialPlane(slot)
        val (x, y, depth, yaw, width) = fields.filterNotNull()
        return Plane(slot, x, y, depth, yaw, Size(width, fields[5]!!), fields[6] == 1f,
            settings.getInt("brightness$slot", 100), settings.getString("label$slot", "").orEmpty(),
            PictureFraming.fromStored(settings.getString("framing$slot", null)),
            PictureRotation.fromStored(settings.getInt("pictureRotation$slot", 0))).bounded()
    }
}
