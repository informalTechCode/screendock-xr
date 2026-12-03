// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Intent
import android.os.SystemClock
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.PanelEntity
import androidx.xr.scenecore.Space
import androidx.xr.scenecore.SpaceChangeEvent
import androidx.xr.scenecore.scene
import io.github.informaltechcode.quietview.capture.InputController
import io.github.informaltechcode.quietview.geometry.CENTERED_ROW_DEPTH
import io.github.informaltechcode.quietview.geometry.LayoutStore
import io.github.informaltechcode.quietview.geometry.PictureFraming
import io.github.informaltechcode.quietview.geometry.Plane
import io.github.informaltechcode.quietview.geometry.Size
import io.github.informaltechcode.quietview.render.RenderSource
import io.github.informaltechcode.quietview.workspace.AuraWorkspace
import java.util.concurrent.atomic.AtomicReferenceArray
import java.util.function.Consumer
import kotlin.math.abs

/** Exercises the registered headset recenter callback against the native panels and persisted layout. */
internal fun ViewerInstrumentation.checkWorkspaceRecenter(activity: Activity, workspace: AuraWorkspace, original: List<Plane>) {
    val scene = (field(workspace, "session") as Session).scene
    @Suppress("UNCHECKED_CAST")
    val onSpaceChange = field(scene, "spaceChangedListener") as Consumer<SpaceChangeEvent>
    val realPose = field(scene, "lastRecommendedPose") as? Pose ?: Pose(Vector3(0f, 0f, -2f))
    val realScale = (field(scene, "lastRecommendedScale") as? Vector3)?.x ?: 1f
    val store = field(activity, "layout") as LayoutStore
    val previousLayout = store.visible
    val previousHidden = original.map { store[it.slot] }.filter { p -> previousLayout.none { it.slot == p.slot } }
    @Suppress("UNCHECKED_CAST")
    val feeds = field(field(activity, "inputs") as InputController, "sources") as AtomicReferenceArray<RenderSource?>
    val allSources = original.associate { it.slot to checkNotNull(feeds[it.slot]) }
    val controller = scene.mainPanelEntity
    val priorScale = controller.getScale(Space.ACTIVITY)
    val controllerScale = 1.6f
    val tilt = Quaternion.fromAxisAngle(Vector3.Right, -19f) * Quaternion.fromAxisAngle(Vector3(0f, 0f, 1f), 13f)

    val widths = listOf(.75f, 1.8f, .45f, .62f, 1.35f)
    val scattered = original.map { plane ->
        val i = plane.slot
        plane.copy(x = 1.8f - i * .49f, y = -.45f + i * .16f, depth = 2.65f + i * .12f, yaw = -39f + i * 18f,
            size = Size(widths[i], .62f), label = "Camera ${i + 1}", locked = i % 2 == 0,
            brightness = 40 + i * 10, framing = if (i % 2 == 1) PictureFraming.PORTRAIT else PictureFraming.FULL)
    }
    // A different discovery order, asymmetric widths, and gaps in the live slot IDs
    // distinguish the middle display/boundaries from discovery order and the row's outer bounds.
    val cases = listOf(listOf(3, 0, 4, 1, 2), listOf(4, 1, 3, 0), listOf(4, 0, 1), listOf(4, 1), listOf(4))
    try {
        controller.setScale(controllerScale, Space.ACTIVITY)
        for (live in cases) {
            val recommendation = if (live.size % 2 == 1) Pose(Vector3(0f, 0f, 0f), tilt) else
                Pose(Vector3(.36f, .29f, -1.87f), Quaternion.fromAxisAngle(Vector3.Up, 34f) * tilt)
            store.replace(scattered)
            allSources.forEach { (slot, source) -> feeds.set(slot, if (slot in live) source else null) }
            workspace.update(live.map { scattered[it] })
            val panels = field(workspace, "panels") as Map<*, *>
            val slots = live.sorted()
            val entities = slots.map { field(checkNotNull(panels[it]), "entity") as PanelEntity }
            val sizes = entities.map { it.size }
            val scales = entities.map { it.getScale(Space.ACTIVITY) }
            check(abs(entities.first().getPose().translation.y - scattered[slots.first()].y) < .004f)
            onSpaceChange.accept(SpaceChangeEvent(recommendation, .82f))

            fun checkRow(): List<Float> {
                check(panels.keys == live.toSet())
                val saved = LayoutStore(activity).visible
                check(saved == store.visible && saved.size == scattered.size)
                for (offline in scattered.filter { it.slot !in live }) check(saved[offline.slot] == offline)
                val centers = entities.mapIndexed { index, entity ->
                    val plane = saved[slots[index]]
                    val initial = scattered[slots[index]]
                    check(plane.copy(x = initial.x, y = initial.y, depth = initial.depth, yaw = initial.yaw) == initial)
                    check(abs(plane.y) < .001f && abs(plane.yaw) < .001f && abs(plane.depth - saved[slots.first()].depth) < .001f)
                    val local = entity.getPose().translation
                    check((local - Vector3(plane.x, plane.y, -plane.depth)).length < .004f)
                    val actual = recommendation.inverse.compose(entity.getPose(Space.ACTIVITY))
                    check(abs(actual.rotation.dot(Quaternion.Identity)) > .9999f &&
                        abs(actual.translation.y) < .004f && abs(actual.translation.z) < .004f) {
                        "Display ${plane.slot + 1} should lie in the recommended plane, got $actual"
                    }
                    check(entity.size == sizes[index] && abs(entity.getScale(Space.ACTIVITY) - scales[index]) < .001f)
                    actual.translation.x
                }
                val halfWidths = sizes.mapIndexed { i, size -> size.width * scales[i] / 2f }
                for (i in 1 until centers.size) {
                    check(centers[i - 1] + halfWidths[i - 1] <= centers[i] - halfWidths[i] + .004f) { "Overlapping or unsorted row: $centers" }
                }
                val middle = centers.size / 2
                val visualCenter = if (centers.size % 2 == 1) entities[middle].getPose(Space.ACTIVITY).translation else {
                    // Measure the facing edges in activity space, including each panel's scale and tilt.
                    val left = entities[middle - 1]
                    val right = entities[middle]
                    val leftEdge = left.transformPoseTo(Pose(Vector3(left.size.width / 2f, 0f, 0f)), scene.activitySpace)
                    val rightEdge = right.transformPoseTo(Pose(Vector3(-right.size.width / 2f, 0f, 0f)), scene.activitySpace)
                    (leftEdge.translation + rightEdge.translation) * .5f
                }
                check((visualCenter - recommendation.translation).length < .004f) {
                    "Live slots $slots are centered at $visualCenter, expected ${recommendation.translation}"
                }
                val key = checkNotNull(scene.keyEntity).getPose(Space.ACTIVITY)
                check((key.translation - recommendation.translation).length < .004f)
                val controls = recommendation.inverse.compose(controller.getPose(Space.ACTIVITY))
                check((controls.translation - Vector3(0f, -.42f, .45f)).length < .004f)
                check(abs(controller.getScale(Space.ACTIVITY) - controllerScale) < .001f)
                return centers
            }
            val centers = checkRow()
            val persisted = store.visible
            repeat(2) {
                check(workspace.recenter())
                val again = checkRow()
                check(centers.indices.all { abs(centers[it] - again[it]) < .001f } && store.visible == persisted)
            }
        }
    } finally {
        onSpaceChange.accept(SpaceChangeEvent(realPose, realScale))
        allSources.forEach { (slot, source) -> feeds.set(slot, source) }
        store.replace(previousLayout)
        previousHidden.forEach(store::update)
        controller.setScale(priorScale, Space.ACTIVITY)
        workspace.update(original)
    }
}

/** Leave and return with one display at default depth and another placed farther away. */
internal fun ViewerInstrumentation.checkWorkspaceReentryDistance(activity: Activity, workspace: AuraWorkspace) {
    val scene = (field(workspace, "session") as Session).scene
    val store = field(activity, "layout") as LayoutStore
    val previous = listOf(store[0], store[1])
    val near = previous[0].copy(depth = CENTERED_ROW_DEPTH)
    val far = previous[1].copy(x = .49f, y = -.18f, depth = CENTERED_ROW_DEPTH + .37f, yaw = 19f)
    fun checkPlacement() {
        val key = checkNotNull(scene.keyEntity)
        check(key !== scene.mainPanelEntity)
        val origin = key.getPose(Space.ACTIVITY).inverse
        val panels = field(workspace, "panels") as Map<*, *>
        val persisted = LayoutStore(activity)
        for ((plane, distance) in listOf(near to 0f, far to .37f)) {
            check(persisted[plane.slot] == plane && store[plane.slot] == plane) {
                "Expected saved Display ${plane.slot + 1} placement $plane, got ${persisted[plane.slot]}"
            }
            val entity = field(checkNotNull(panels[plane.slot]), "entity") as PanelEntity
            val actual = origin.compose(entity.getPose(Space.ACTIVITY))
            val expected = Vector3(plane.x, plane.y, -distance)
            check((actual.translation - expected).length < .004f &&
                abs(actual.rotation.dot(Quaternion.fromAxisAngle(Vector3.Up, plane.yaw))) > .9999f) {
                "Expected Display ${plane.slot + 1} at $expected relative to the workspace reference, got $actual"
            }
        }
    }
    try {
        runOnMainSync {
            store.update(listOf(near, far))
            workspace.update(store.visible)
            checkPlacement()
            workspace.toggle()
        }
        await { !workspace.active }
        runOnMainSync { workspace.toggle() }
        await { workspace.active && field(workspace, "enteringFullSpace") == false && scene.keyEntity !== scene.mainPanelEntity &&
            (field(workspace, "panels") as Map<*, *>).keys.containsAll(listOf(0, 1)) }
        waitForIdleSync()
        runOnMainSync { checkPlacement() }

        val lockEvents = field(activity, "lockEvents") as BroadcastReceiver
        runOnMainSync {
            lockEvents.onReceive(activity, Intent(Intent.ACTION_SCREEN_OFF))
            check((field(workspace, "panels") as Map<*, *>).isEmpty())
            // XR can leave Full Space while the viewer is sleeping.
            scene.requestHomeSpace()
        }
        await { !workspace.active }
        runOnMainSync { lockEvents.onReceive(activity, Intent(Intent.ACTION_USER_PRESENT)) }
        await { workspace.active && field(workspace, "enteringFullSpace") == false &&
            (field(workspace, "panels") as Map<*, *>).keys.containsAll(listOf(0, 1)) }
        runOnMainSync { checkPlacement() }

        // The runtime can also retain Full Space, and USB can take multiple wake cycles to return.
        @Suppress("UNCHECKED_CAST")
        val sources = field(field(activity, "inputs") as InputController, "sources") as AtomicReferenceArray<RenderSource?>
        @Suppress("UNCHECKED_CAST")
        val onSpaceChange = field(scene, "spaceChangedListener") as Consumer<SpaceChangeEvent>
        runOnMainSync {
            val previousSources = List(sources.length()) { sources.getAndSet(it, null) }
            try {
                repeat(2) {
                    lockEvents.onReceive(activity, Intent(Intent.ACTION_SCREEN_OFF))
                    onSpaceChange.accept(SpaceChangeEvent(Pose.Identity, 1f))
                    lockEvents.onReceive(activity, Intent(Intent.ACTION_USER_PRESENT))
                    check(workspace.active && (field(workspace, "panels") as Map<*, *>).isEmpty())
                    check(store[near.slot] == near && store[far.slot] == far)
                }
            } finally {
                previousSources.forEachIndexed(sources::set)
            }
            workspace.update(listOf(near, far))
            checkPlacement()
        }
        await { field(workspace, "enteringFullSpace") == false }
        runOnMainSync {
            onSpaceChange.accept(SpaceChangeEvent(Pose(Vector3(0f, 0f, -2f)), 1f))
            check(store[far.slot].yaw == 0f && store[far.slot].depth == store[near.slot].depth)
        }

        // A runtime can enter Full Space without sending a recommended pose. A later headset
        // recenter must still arrange the row in that session.
        mainCall {
            store.update(listOf(near, far))
            workspace.update(store.visible)
            workspace.toggle()
        }
        await { !workspace.active }
        try {
            mainCall { scene.setSpaceChangedListener {}; workspace.toggle() }
            await {
                workspace.active && scene.keyEntity !== scene.mainPanelEntity &&
                    SystemClock.uptimeMillis() >= (field(workspace, "entryRecommendationDeadline") as Long)
            }
            mainCall {
                checkPlacement()
                onSpaceChange.accept(SpaceChangeEvent(Pose(Vector3(0f, 0f, -2f)), 1f))
                check(store[far.slot].yaw == 0f && store[far.slot].depth == store[near.slot].depth)
            }
        } finally {
            mainCall { scene.setSpaceChangedListener(onSpaceChange) }
        }
    } finally {
        runOnMainSync {
            store.update(previous)
            workspace.update(store.visible)
        }
    }
}
