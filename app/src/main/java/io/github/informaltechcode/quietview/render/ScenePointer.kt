// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.render

import io.github.informaltechcode.quietview.geometry.Plane
import io.github.informaltechcode.quietview.geometry.wrapDegrees
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Coordinates across one eye, measured from its upper-left corner. */
internal data class PointerPosition(val x: Float, val y: Float) {
    val clipX get() = x * 2f - 1f
    val clipY get() = 1f - y * 2f

    fun offset(dx: Float, dy: Float) = PointerPosition((x + dx).coerceIn(0f, 1f), (y + dy).coerceIn(0f, 1f))
}

internal class ScenePointer {
    @Volatile var position = PointerPosition(.5f, .5f)
    @Volatile var hits = PointerHits()
}

/** Immutable drag input shared by the display worker and the drop handler. Always start from the saved plane. */
class PanelMove internal constructor(
    internal val slot: Int,
    private val anchor: Pair<Float, Float>,
    private val point: PointerPosition,
) {
    internal fun position(plane: Plane, hits: PointerHits): Plane {
        val ray = hits.aroundViewer(point, plane.distance) ?: return plane
        val turn = wrapDegrees(ray.first - anchor.first)
        val rise = ray.second - anchor.second
        if (turn == 0f && rise == 0f) return plane
        return plane.orbit(turn).copy(y = plane.y + rise).bounded()
    }
}

/** Bounds on the rendered quad, with positive Y toward the top of the panel. */
internal enum class PanelHandle(val centerX: Float, val centerY: Float, val halfWidth: Float, val halfHeight: Float) {
    MOVE(0f, .91f, .18f, .09f),
    RESIZE(.9f, -.89f, .1f, .11f);

    fun contains(x: Float, y: Float) =
        abs(x - centerX) <= halfWidth && abs(y - centerY) <= halfHeight
}

/** Geometry from the most recent draw, using the same transforms and viewports as the pictures. */
internal class PointerHits(
    private val tiles: List<Tile> = emptyList(),
    private val panels: List<Panel> = emptyList(),
    private val inverseViewProjection: FloatArray? = null,
) {
    data class Tile(val slot: Int, val left: Float, val top: Float, val right: Float, val bottom: Float) {
        fun contains(point: PointerPosition) = point.x >= left && point.x < right && point.y >= top && point.y < bottom
    }

    data class Hit(val slot: Int, val depth: Float, val handle: PanelHandle? = null)

    class Panel(val slot: Int, private val clip: FloatArray) {
        fun hitAt(point: PointerPosition): Hit? {
            // Solve the projected pointer equations for the panel's local X and Y at Z = 0.
            val x = point.clipX
            val y = point.clipY
            val a = clip[0] - x * clip[3]
            val b = clip[4] - x * clip[7]
            val c = x * clip[15] - clip[12]
            val d = clip[1] - y * clip[3]
            val e = clip[5] - y * clip[7]
            val f = y * clip[15] - clip[13]
            val determinant = a * e - b * d
            if (abs(determinant) < .00001f) return null
            val localX = (c * e - b * f) / determinant
            val localY = (a * f - c * d) / determinant
            if (localX !in -1f..1f || localY !in -1f..1f) return null
            val w = clip[3] * localX + clip[7] * localY + clip[15]
            if (w <= 0f) return null
            val depth = (clip[2] * localX + clip[6] * localY + clip[14]) / w
            if (depth !in -1f..1f) return null
            return Hit(slot, depth, PanelHandle.entries.firstOrNull { it.contains(localX, localY) })
        }
    }

    fun slotAt(point: PointerPosition) = hitAt(point)?.slot
    fun handleAt(point: PointerPosition) = hitAt(point)?.handle

    fun hitAt(point: PointerPosition): Hit? {
        var closest: Hit? = null
        for (panel in panels) {
            val hit = panel.hitAt(point) ?: continue
            // GL_LEQUAL lets the last panel drawn win a tie.
            if (closest == null || hit.depth <= closest.depth) closest = hit
        }
        return closest ?: tiles.firstOrNull { it.contains(point) }?.let { Hit(it.slot, 0f) }
    }

    /**
     * Where the pointer ray meets an upright cylinder of [distance] around the viewer: degrees clockwise
     * from straight ahead, and height. With head tracking this follows the view all the way around.
     */
    fun aroundViewer(point: PointerPosition, distance: Float): Pair<Float, Float>? {
        val m = inverseViewProjection ?: return null
        val near = unproject(m, point, -1f) ?: return null
        val far = unproject(m, point, 1f) ?: return null
        val dx = far[0] - near[0]
        val dy = far[1] - near[1]
        val dz = far[2] - near[2]
        val horizontal = hypot(dx, dz)
        // Looking straight up or down gives no direction around the viewer.
        if (!horizontal.isFinite() || horizontal < .0001f || abs(dy) > horizontal * 20f) return null
        return Math.toDegrees(atan2(dx, -dz).toDouble()).toFloat() to dy * distance / horizontal
    }

    private fun unproject(m: FloatArray, point: PointerPosition, z: Float): FloatArray? {
        val x = point.clipX
        val y = point.clipY
        val w = m[3] * x + m[7] * y + m[11] * z + m[15]
        if (abs(w) < .0000001f) return null
        return floatArrayOf((m[0] * x + m[4] * y + m[8] * z + m[12]) / w,
            (m[1] * x + m[5] * y + m[9] * z + m[13]) / w, (m[2] * x + m[6] * y + m[10] * z + m[14]) / w)
    }

    /** Local meters from the plane center, including positions beyond the panel border. */
    fun positionOnPlane(point: PointerPosition, plane: Plane): Pair<Float, Float>? {
        val yaw = Math.toRadians(plane.yaw.toDouble())
        return intersectPlane(point, plane.x, plane.y, plane.depth, sin(yaw).toFloat(), cos(yaw).toFloat())
    }

    private fun intersectPlane(
        point: PointerPosition, centerX: Float, centerY: Float, depth: Float, sinYaw: Float, cosYaw: Float,
    ): Pair<Float, Float>? {
        val m = inverseViewProjection ?: return null
        val x = point.clipX
        val y = point.clipY
        // Intersect the homogeneous view ray with the plane whose normal is (sinYaw, 0, cosYaw).
        val xOffset = m[0] * x + m[4] * y + m[12]
        val wOffset = m[3] * x + m[7] * y + m[15]
        val zOffset = m[2] * x + m[6] * y + m[14]
        val planeOffset = cosYaw * depth - sinYaw * centerX
        val divisor = sinYaw * m[8] + cosYaw * m[10] + planeOffset * m[11]
        if (abs(divisor) < .00001f) return null
        val z = -(sinYaw * xOffset + cosYaw * zOffset + planeOffset * wOffset) / divisor
        if (z !in -1f..1f) return null
        val w = m[11] * z + wOffset
        if (w <= 0f) return null
        val worldX = (xOffset + m[8] * z) / w
        val worldY = (m[1] * x + m[5] * y + m[9] * z + m[13]) / w
        val worldZ = (zOffset + m[10] * z) / w
        return cosYaw * (worldX - centerX) - sinYaw * (worldZ + depth) to worldY - centerY
    }
}
