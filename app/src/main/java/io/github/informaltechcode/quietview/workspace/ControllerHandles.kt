// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.workspace

import androidx.xr.runtime.Session
import androidx.xr.runtime.math.FloatSize3d
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Ray
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.EntityMoveListener
import androidx.xr.scenecore.MovableComponent
import androidx.xr.scenecore.ResizableComponent
import androidx.xr.scenecore.ResizeEvent
import androidx.xr.scenecore.Space
import androidx.xr.scenecore.scene
import java.util.function.Consumer

/** Scale the activity and its dialogs together so resizing also changes the size of every target. */
internal class ControllerHandles(session: Session, private val onInteraction: () -> Unit) :
    Consumer<ResizeEvent>, EntityMoveListener, AutoCloseable {
    private val panel = session.scene.mainPanelEntity
    private val move = MovableComponent.createSystemMovable(session, scaleInZ = false)
    private val resize = ResizableComponent.create(session, resizeEventListener = this)
    private var attached = true

    init {
        move.addMoveListener(this)
        panel.addComponent(move)
        panel.addComponent(resize)
        resize.isAutoHideContentWhileResizingEnabled = false
        syncBounds()
        resize.isFixedAspectRatioEnabled = true
    }

    override fun onMoveStart(entity: Entity, initialInputRay: Ray, initialPose: Pose, initialScale: Float, initialParent: Entity) {
        if (attached) onInteraction()
    }

    fun syncBounds() {
        val size = panel.size
        if (size.width <= 0f || size.height <= 0f) return
        val scale = panel.getScale(Space.ACTIVITY)
        val bounds = FloatSize3d(size.width, size.height, 0f)
        fun atScale(target: Float) = FloatSize3d(size.width * target / scale, size.height * target / scale, 0f)
        resize.minimumEntitySize = atScale(minOf(.8f, scale))
        resize.maximumEntitySize = atScale(maxOf(2.5f, scale))
        resize.affordanceSize = bounds
        move.size = bounds
    }

    override fun accept(event: ResizeEvent) {
        if (!attached || event.entity !== panel) return
        onInteraction()
        if (event.resizeState != ResizeEvent.ResizeState.END) return
        val width = panel.size.width
        if (event.newSize.width.isFinite() && event.newSize.height.isFinite() &&
            event.newSize.width > 0f && event.newSize.height > 0f && width > 0f) {
            val current = panel.getScale(Space.ACTIVITY)
            val scale = current * event.newSize.width / width
            panel.setScale(scale.coerceIn(minOf(.8f, current), maxOf(2.5f, current)), Space.ACTIVITY)
            // The runtime has already resized its border. Reflect that proposal before
            // restoring the local bounds of the now-scaled panel.
            resize.affordanceSize = event.newSize
        }
        syncBounds()
    }

    override fun close() {
        attached = false
        move.removeMoveListener(this)
        panel.removeComponent(resize)
        panel.removeComponent(move)
    }
}
