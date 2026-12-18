// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.render

import io.github.informaltechcode.quietview.geometry.Plane
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

class PanelHandleTest {
    private fun identity() = FloatArray(16).apply {
        this[0] = 1f
        this[5] = 1f
        this[10] = 1f
        this[15] = 1f
    }

    private fun pointer(clipX: Float, clipY: Float) = PointerPosition((clipX + 1f) / 2f, (1f - clipY) / 2f)

    @Test fun transformedAndOccludedHandlesFollowTheVisiblePicture() {
        val clip = identity().apply {
            this[0] = .65f
            this[3] = .28f
            this[5] = .65f
            this[12] = -.05f
        }
        fun project(x: Float, y: Float) = pointer((.65f * x - .05f) / (1f + .28f * x), .65f * y / (1f + .28f * x))
        val rear = PointerHits.Panel(3, clip)
        val rearOnly = PointerHits(panels = listOf(rear))
        val movePoint = project(0f, .91f)
        val resizePoint = project(.9f, -.89f)
        assertEquals(PanelHandle.MOVE, rearOnly.handleAt(movePoint))
        assertEquals(PanelHandle.RESIZE, rearOnly.handleAt(resizePoint))
        assertNull(rearOnly.handleAt(project(.4f, .91f)))

        val front = identity().apply {
            this[0] = .2f
            this[5] = .2f
            this[12] = movePoint.clipX
            this[13] = movePoint.clipY
            this[14] = -.5f
        }
        for (order in listOf(listOf(rear, PointerHits.Panel(1, front)), listOf(PointerHits.Panel(1, front), rear))) {
            val hits = PointerHits(panels = order)
            assertEquals(1, hits.slotAt(movePoint))
            assertNull(hits.handleAt(movePoint))
            assertEquals(3, hits.slotAt(resizePoint))
            assertEquals(PanelHandle.RESIZE, hits.handleAt(resizePoint))
        }
        val tiles = PointerHits(tiles = listOf(PointerHits.Tile(0, 0f, 0f, 1f, 1f)))
        assertEquals(0, tiles.slotAt(movePoint))
        assertNull(tiles.handleAt(movePoint))
    }

    @Test fun resizeRayIntersectsTheYawedPlaneOutsideItsOriginalBorder() {
        // Perspective ray (clipX, clipY, -1) with near and far along negative Z.
        val inverse = FloatArray(16).apply {
            this[0] = 1f
            this[5] = 1f
            this[11] = -.4f
            this[14] = -1f
            this[15] = .5f
        }
        val hits = PointerHits(inverseViewProjection = inverse)
        val plane = Plane(0, x = .2f, y = .3f, depth = 2f, yaw = 45f)
        val angle = Math.toRadians(45.0)
        val localX = 1.4f
        val localY = .8f
        val distance = plane.depth + localX * sin(angle).toFloat()
        val x = (plane.x + localX * cos(angle).toFloat()) / distance
        val y = (plane.y + localY) / distance
        val point = pointer(x, y)
        val local = checkNotNull(hits.positionOnPlane(point, plane))
        assertEquals(localX, local.first, .0001f)
        assertEquals(localY, local.second, .0001f)
        val around = checkNotNull(hits.aroundViewer(point, plane.depth))
        assertEquals(Math.toDegrees(atan2(x.toDouble(), 1.0)).toFloat(), around.first, .001f)
        assertEquals(plane.depth * y / hypot(x, 1f), around.second, .0001f)
        assertNull(hits.positionOnPlane(pointer(0f, 0f), plane.copy(yaw = 90f)))
    }

    @Test fun moveRayFollowsTheHeadAroundTheViewer() {
        // A camera turned 90 degrees to the right sees the center of view at the viewer's right side.
        val turned = FloatArray(16).apply {
            // The perspective ray above, with view forward (-Z) carried to world +X.
            this[2] = 1f
            this[5] = 1f
            this[11] = -.4f
            this[12] = 1f
            this[15] = .5f
        }
        val hits = PointerHits(inverseViewProjection = turned)
        val around = checkNotNull(hits.aroundViewer(pointer(0f, 0f), 2f))
        assertEquals(90f, around.first, .001f)
        assertEquals(0f, around.second, .0001f)
        assertNull(PointerHits().aroundViewer(pointer(0f, 0f), 2f))

        val original = Plane(0, depth = 2f, yaw = 15f)
        val held = PanelMove(0, 0f to 0f, pointer(0f, 0f))
        val dropped = held.position(original, hits)
        assertEquals(90f, dropped.azimuth, .001f)
        assertEquals(-75f, dropped.yaw, .001f)
        assertEquals(original.distance, dropped.distance, .001f)
        assertEquals(dropped, held.position(original, hits))
        assertEquals(original, held.position(original, PointerHits()))
    }
}
