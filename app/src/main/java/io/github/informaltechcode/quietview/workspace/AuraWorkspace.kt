// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.workspace

import android.app.KeyguardManager
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.xr.runtime.Session
import androidx.xr.runtime.SessionCreateSuccess
import androidx.xr.runtime.math.FloatSize2d
import androidx.xr.runtime.math.FloatSize3d
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Ray
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.EntityMoveListener
import androidx.xr.scenecore.MovableComponent
import androidx.xr.scenecore.PanelEntity
import androidx.xr.scenecore.ResizableComponent
import androidx.xr.scenecore.ResizeEvent
import androidx.xr.scenecore.Space
import androidx.xr.scenecore.SpatialCapability
import androidx.xr.scenecore.SpatialWindow
import androidx.xr.scenecore.scene
import io.github.informaltechcode.quietview.geometry.CENTERED_ROW_DEPTH
import io.github.informaltechcode.quietview.geometry.MAX_PANEL_SIZE
import io.github.informaltechcode.quietview.geometry.MIN_PANEL_SIZE
import io.github.informaltechcode.quietview.geometry.Plane
import io.github.informaltechcode.quietview.geometry.Size
import io.github.informaltechcode.quietview.geometry.centeredRow
import io.github.informaltechcode.quietview.render.FrameAccess
import io.github.informaltechcode.quietview.render.PictureClarity
import io.github.informaltechcode.quietview.render.RenderScene
import io.github.informaltechcode.quietview.render.SceneView
import java.util.function.Consumer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.abs

private const val MIN_QUICK_SETTINGS_WIDTH_METERS = .72f
private const val ENTRY_RECOMMENDATION_GRACE_MS = 1_000L
private const val RECENTER_ORIGIN_SETTLE_MS = 700L
private const val FULL_SPACE_STATUS = "Android XR · Full Space"
private const val SYSTEM_CENTER_STATUS = "$FULL_SPACE_STATUS · head tracking unavailable, using system center"

interface NativeWorkspace : AutoCloseable {
    val available: Boolean
    val active: Boolean
    val fullSpaceBeforeSleep: Boolean
    val status: String
    var allowScreenRecording: Boolean
    var headTrackingForRecenter: Boolean
    fun suspendForSleep()
    fun restoreAfterSleep(fullSpace: Boolean)
    fun toggle()
    fun recenter(): Boolean
    val quickSettingsOpen: Boolean
    fun placeSettingsAt(slot: Int, point: PanelPoint, quick: Boolean)
    fun sizeQuickSettings(widthPx: Int, heightPx: Int)
    fun restoreSettingsPosition()
    fun update(planes: List<Plane>, pictureClarity: PictureClarity?)
    fun preferHomeAspectRatio(ratio: Float?)
}

class AuraWorkspace(
    private val activity: ComponentActivity,
    private val frames: FrameAccess,
    private val onRowCentered: (List<Plane>) -> Unit,
    private val onMoveFinished: (Plane) -> Unit,
    private val onResizeFinished: (Int, Size) -> Unit,
    private val onPanelGesture: (Int, PanelGesture, PanelPoint) -> Unit,
    private val changed: () -> Unit,
) : NativeWorkspace {
    private val panels = mutableMapOf<Int, SpatialPanel>()
    private var pictureClarity: PictureClarity? = null
    override var allowScreenRecording = false
        set(value) {
            if (field == value) return
            field = value
            if (panels.isEmpty()) return
            // SceneCore hosts the SurfaceView in its own window. Set security before creating each host.
            val current = panels.values.map { it.plane }
            disposePanels()
            update(current)
        }
    private var root: Entity? = null
    private var rowReference: Entity? = null
    private var session: Session? = null
    private val headTracking = RecenterHeadTracking(activity)
    override var headTrackingForRecenter = false
        set(value) {
            field = value
            if (!value) cancelHeadPlacement()
            syncHeadTracking()
            if (!value && status == SYSTEM_CENTER_STATUS) {
                status = FULL_SPACE_STATUS
                changed()
            }
        }
    private var placement = 0L
    private val main = Handler(Looper.getMainLooper())
    private var settlingTarget: SettlingHeadTarget? = null
    private val finishSettling = Runnable { cancelHeadPlacement() }
    private val originChanged = Runnable {
        val scene = session?.scene ?: return@Runnable
        settlingTarget?.project(SystemClock.uptimeMillis()) {
            scene.perceptionSpace.transformPoseTo(it, scene.activitySpace)
        }?.let(::applyWorkspacePosition)
    }
    private var recommended: Pose? = null
    private var home = Pose.Identity
    private var homeScale = 1f
    private class SettingsAnchor(val returnPose: Pose, val returnScale: Float) {
        var quickSlot: Int? = null
        var cardWidthMeters: Float? = null
    }
    private var settingsAnchor: SettingsAnchor? = null
    override val quickSettingsOpen get() = settingsAnchor?.quickSlot != null
    private var controllerHandles: ControllerHandles? = null
    private var enteringFullSpace = false
    private var sleeping = false
    private var lostFullSpaceAtLock = false
    private var entryRecommendationDeadline = 0L
    override val fullSpaceBeforeSleep get() = active || lostFullSpaceAtLock
    private var homeAspectRatio = SpatialWindow.NO_PREFERRED_ASPECT_RATIO
    private var homeAspectAvailable = true
    override var available = false
        private set
    override var active = false
        private set
    override var status = "Connecting to the Android XR runtime"
        private set

    private val capabilities = Consumer<Set<SpatialCapability>> { values ->
        val next = SpatialCapability.SPATIAL_UI in values
        if (next != active) {
            cancelHeadPlacement()
            active = next
            syncHeadTracking()
            if (next) {
                if (sleeping || entryRecommendationDeadline != 0L) expectEntryRecommendation()
                enteringFullSpace = true
                val scene = session?.scene
                scene?.mainPanelEntity?.let {
                    home = it.getPose(Space.ACTIVITY)
                    homeScale = it.getScale(Space.ACTIVITY)
                }
                scene?.mainPanelEntity?.setScale(1.25f, Space.ACTIVITY)
                positionWorkspace()
                activity.window.decorView.postOnAnimation { enteringFullSpace = false }
                session?.let { controllerHandles = ControllerHandles(it, ::cancelHeadPlacement) }
                status = FULL_SPACE_STATUS
            } else {
                entryRecommendationDeadline = 0L
                if (sleeping || !screenUnlocked()) lostFullSpaceAtLock = true
                settingsAnchor = null
                controllerHandles?.close()
                controllerHandles = null
                enteringFullSpace = false
                session?.scene?.let { it.keyEntity = it.mainPanelEntity }
                disposePanels()
                session?.scene?.mainPanelEntity?.let {
                    it.setPose(home, Space.ACTIVITY)
                    it.setScale(homeScale, Space.ACTIVITY)
                }
                status = "Android XR · Home Space"
            }
            changed()
        }
    }

    init {
        activity.lifecycleScope.launch {
            try {
                // The spatial service can post its first state before a background constructor finishes.
                val result = Session.create(context = activity)
                if (result !is SessionCreateSuccess) {
                    status = "Android XR runtime unavailable"
                } else {
                    val current = result.session
                    session = current
                    val scene = current.scene
                    val workspaceRoot = Entity.create(current, "ScreenDock XR workspace", Pose.Identity, scene.activitySpace)
                    root = workspaceRoot
                    // Android XR centers the key entity. Place it at the middle of the visible row.
                    val referencePose = Pose(Vector3(0f, 0f, -CENTERED_ROW_DEPTH))
                    rowReference = Entity.create(current, "Display row reference", referencePose, workspaceRoot)
                    scene.setSpaceChangedListener { event ->
                        recommended = event.recommendedPose
                        // The entry recommendation and capabilities arrive on separate callbacks.
                        // Its delivery may trail the first rendered frame on any Full Space entry.
                        val entry = SystemClock.uptimeMillis() < entryRecommendationDeadline
                        entryRecommendationDeadline = 0L
                        if (sleeping || !screenUnlocked()) return@setSpaceChangedListener
                        if (active) {
                            // A mode transition also supplies a pose. Restore the user's placed
                            // panels when entering; a recenter in Full Space arranges the live row.
                            if (!entry && !enteringFullSpace && scene.keyEntity === rowReference) recenter()
                            else positionWorkspace()
                        }
                        else if (!entry) {
                            home = event.recommendedPose
                            homeScale = event.recommendedScale
                            scene.mainPanelEntity.setPose(home, Space.ACTIVITY)
                            scene.mainPanelEntity.setScale(homeScale, Space.ACTIVITY)
                        }
                    }
                    scene.addSpatialCapabilitiesChangedListener(capabilities)
                    available = true
                    status = "Android XR · Home Space"
                    capabilities.accept(scene.spatialCapabilities)
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                diagnose(failure)
                status = "Android XR runtime unavailable"
            } catch (failure: LinkageError) {
                diagnose(failure)
                status = "Android XR runtime unavailable"
            }
            changed()
        }
    }

    private fun diagnose(failure: Throwable) {
        if (activity.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            Log.w("ScreenDockXR", "XR session initialization failed", failure)
        }
    }

    private fun screenUnlocked() = activity.getSystemService(PowerManager::class.java)?.isInteractive == true &&
        activity.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false

    private fun syncHeadTracking() {
        headTracking.setEnabled(headTrackingForRecenter && active && !sleeping && screenUnlocked())
    }

    private fun expectEntryRecommendation() {
        // A runtime that omits its entry callback must still honor later headset recenter events.
        entryRecommendationDeadline = SystemClock.uptimeMillis() + ENTRY_RECOMMENDATION_GRACE_MS
    }

    override fun suspendForSleep() {
        cancelHeadPlacement()
        sleeping = true
        syncHeadTracking()
        if (active) {
            lostFullSpaceAtLock = true
            update(emptyList())
        }
    }

    override fun restoreAfterSleep(fullSpace: Boolean) {
        sleeping = false
        syncHeadTracking()
        lostFullSpaceAtLock = false
        if (!fullSpace) {
            entryRecommendationDeadline = 0L
            return
        }
        if (!active) {
            expectEntryRecommendation()
            session?.scene?.requestFullSpace()
        } else {
            enteringFullSpace = true
            positionWorkspace()
            activity.window.decorView.postOnAnimation { enteringFullSpace = false }
        }
    }

    override fun toggle() {
        val scene = session?.scene ?: return
        cancelHeadPlacement()
        if (active) {
            entryRecommendationDeadline = 0L
            settingsAnchor = null
            scene.keyEntity = scene.mainPanelEntity
            scene.mainPanelEntity.setPose(home, Space.ACTIVITY)
            scene.mainPanelEntity.setScale(homeScale, Space.ACTIVITY)
            scene.requestHomeSpace()
        } else {
            expectEntryRecommendation()
            scene.requestFullSpace()
        }
    }

    override fun recenter(): Boolean {
        if (!active || sleeping || session == null) return false
        cancelHeadPlacement()
        val row = centeredRow(panels.values.map { it.plane })
        if (row.isNotEmpty()) {
            update(row)
            onRowCentered(row)
        }
        val current = placement
        headTracking.sample { head ->
            if (current != placement || !active || sleeping || !screenUnlocked()) return@sample
            val scene = session?.scene ?: return@sample
            // OpenXR reports VIEW in Android's unbounded perception space. Convert the pose
            // using the current SceneCore transform, which can change during a hardware recenter.
            val now = SystemClock.uptimeMillis()
            val projection = head?.let { SettlingHeadTarget(it, now + RECENTER_ORIGIN_SETTLE_MS) }
            if (projection != null) {
                // Register before reading the transform so an origin update between the two
                // callbacks cannot slip through. Both projections run on the UI thread.
                scene.activitySpace.addOriginChangedListener(activity.mainExecutor, originChanged)
                settlingTarget = projection
            }
            val target = projection?.project(now) { scene.perceptionSpace.transformPoseTo(it, scene.activitySpace) }
            if (target == null) positionWorkspace() else {
                // SceneCore's origin notification follows its transform update, and can arrive
                // after its space-change event. Keep this same world target through that transition.
                main.postDelayed(finishSettling, RECENTER_ORIGIN_SETTLE_MS)
                applyWorkspacePosition(target)
            }
            if (headTrackingForRecenter && (status == FULL_SPACE_STATUS || status == SYSTEM_CENTER_STATUS)) {
                val next = if (target == null) SYSTEM_CENTER_STATUS else FULL_SPACE_STATUS
                if (status != next) {
                    status = next
                    changed()
                }
            }
        }
        return true
    }

    private fun cancelHeadPlacement() {
        placement++
        if (settlingTarget == null) return
        settlingTarget = null
        main.removeCallbacks(finishSettling)
        if (activity.lifecycle.currentState != Lifecycle.State.DESTROYED) {
            session?.scene?.activitySpace?.removeOriginChangedListener(originChanged)
        }
    }

    private fun positionWorkspace() {
        cancelHeadPlacement()
        applyWorkspacePosition(recommended ?: Pose(Vector3(0f, 0f, -CENTERED_ROW_DEPTH)))
    }

    private fun applyWorkspacePosition(target: Pose) {
        val scene = session?.scene ?: return
        settingsAnchor?.takeIf { it.quickSlot != null }?.let { setControllerScale(it.returnScale) }
        settingsAnchor = null
        if (panels.isEmpty()) {
            scene.mainPanelEntity.setPose(target, Space.ACTIVITY)
        } else {
            val reference = rowReference ?: return
            root?.setPose(target.compose(reference.getPose().inverse), Space.ACTIVITY)
            scene.mainPanelEntity.setPose(target.compose(Pose(Vector3(0f, -.42f, .45f))), Space.ACTIVITY)
        }
    }

    override fun placeSettingsAt(slot: Int, point: PanelPoint, quick: Boolean) {
        if (!active || sleeping) return
        val scene = session?.scene ?: return
        val feed = panels[slot]?.entity ?: return
        cancelHeadPlacement()
        val size = feed.size
        // Offset along the feed's own normal so the controls sit just in front of the picture.
        val hit = Pose(Vector3(point.x * size.width, point.y * size.height, .06f))
        val target = feed.transformPoseTo(hit, scene.activitySpace)
        val controller = scene.mainPanelEntity
        val anchor = settingsAnchor ?: SettingsAnchor(controller.getPose(Space.ACTIVITY), controller.getScale(Space.ACTIVITY))
            .also { settingsAnchor = it }
        if (!quick && anchor.quickSlot != null) setControllerScale(anchor.returnScale)
        anchor.quickSlot = if (quick) slot else null
        anchor.cardWidthMeters = null
        controller.setPose(target, Space.ACTIVITY)
    }

    override fun sizeQuickSettings(widthPx: Int, heightPx: Int) {
        val anchor = settingsAnchor ?: return
        val feed = panels[anchor.quickSlot]?.entity ?: return
        val controller = session?.scene?.mainPanelEntity ?: return
        val pixels = controller.sizeInPixels
        if (widthPx <= 0 || heightPx <= 0 || pixels.width <= 0 || pixels.height <= 0) return
        val panelSize = controller.size
        val cardWidth = panelSize.width * widthPx / pixels.width
        val cardHeight = panelSize.height * heightPx / pixels.height
        if (cardWidth <= 0f || cardHeight <= 0f) return

        // Measure the visible Android card inside the panel. Keep its width through the
        // brightness, aspect and resolution screens so changing controls preserves text size.
        val targetWidth = anchor.cardWidthMeters ?: run {
            val feedScale = feed.getScale(Space.ACTIVITY)
            val size = feed.size
            val width = .90f * size.width * feedScale
            val height = 1.10f * size.height * feedScale
            minOf(width, height * cardWidth / cardHeight).coerceAtLeast(MIN_QUICK_SETTINGS_WIDTH_METERS)
                .also { anchor.cardWidthMeters = it }
        }
        setControllerScale(targetWidth / cardWidth)
    }

    private fun setControllerScale(scale: Float) {
        val controller = session?.scene?.mainPanelEntity ?: return
        if (scale.isFinite() && scale > 0f && abs(controller.getScale(Space.ACTIVITY) - scale) > .001f) {
            controller.setScale(scale, Space.ACTIVITY)
            controllerHandles?.syncBounds()
        }
    }

    override fun restoreSettingsPosition() {
        val anchor = settingsAnchor ?: return
        settingsAnchor = null
        if (active) {
            if (anchor.quickSlot != null) setControllerScale(anchor.returnScale)
            session?.scene?.mainPanelEntity?.setPose(anchor.returnPose, Space.ACTIVITY)
        }
    }

    override fun preferHomeAspectRatio(ratio: Float?) {
        val xr = session ?: return
        if (active || !available || !homeAspectAvailable) return
        val preferred = ratio?.takeIf { it in 1f / 12f..12f } ?: SpatialWindow.NO_PREFERRED_ASPECT_RATIO
        if (abs(preferred - homeAspectRatio) < .001f) return
        try {
            SpatialWindow.setPreferredAspectRatio(xr, activity, preferred)
            homeAspectRatio = preferred
        } catch (failure: RuntimeException) {
            homeAspectAvailable = false
            diagnose(failure)
        } catch (failure: LinkageError) {
            homeAspectAvailable = false
            diagnose(failure)
        }
    }

    internal fun update(planes: List<Plane>) = update(planes, pictureClarity)

    override fun update(planes: List<Plane>, pictureClarity: PictureClarity?) {
        if (!active || (sleeping && planes.isNotEmpty())) return
        val xr = session ?: return
        val parent = root ?: return
        val clarityChanged = this.pictureClarity != pictureClarity
        this.pictureClarity = pictureClarity
        val wanted = planes.mapTo(mutableSetOf()) { it.slot }
        for (slot in panels.keys.toList()) if (slot !in wanted) panels.remove(slot)?.detach()
        for (plane in planes) {
            val existing = panels[plane.slot]
            if (existing?.plane == plane) {
                if (clarityChanged) existing.updateContent(plane)
            } else if (existing == null) {
                val view = SceneView(activity, frames, secure = !allowScreenRecording, onFailure = {
                    status = "Android XR · live panel renderer unavailable"
                    changed()
                })
                view.update(RenderScene(listOf(plane), pictureClarity = pictureClarity))
                val entity = PanelEntity.create(xr, view, FloatSize2d(plane.size.width, plane.size.height),
                    "Display ${plane.slot + 1}", plane.pose(), parent)
                entity.cornerRadius = 0f
                val panel = SpatialPanel(xr, entity, view, plane)
                panels[plane.slot] = panel
                if (!panel.attachHandles()) status = "Android XR · some grab handles unavailable"
            } else {
                if (existing.plane.size != plane.size) existing.setSize(plane.size)
                existing.resizable.isFixedAspectRatioEnabled = plane.locked
                if (existing.plane.x != plane.x || existing.plane.y != plane.y ||
                    existing.plane.depth != plane.depth || existing.plane.yaw != plane.yaw
                ) existing.entity.setPose(plane.pose())
                existing.updateContent(plane)
            }
        }
        val key = if (panels.isEmpty()) xr.scene.mainPanelEntity else rowReference
        if (xr.scene.keyEntity !== key) {
            xr.scene.keyEntity = key
            positionWorkspace()
        }
    }

    private fun disposePanels() {
        panels.values.forEach(SpatialPanel::detach)
        panels.clear()
    }

    override fun close() {
        cancelHeadPlacement()
        headTracking.close()
        settingsAnchor = null
        if (activity.lifecycle.currentState == Lifecycle.State.DESTROYED) {
            // The Session's lifecycle observer has already disposed these entities.
            panels.values.forEach { it.closeInput() }
            panels.clear()
        } else {
            controllerHandles?.close()
            session?.scene?.let {
                it.removeSpatialCapabilitiesChangedListener(capabilities)
                it.clearSpaceChangedListener()
                it.keyEntity = it.mainPanelEntity
            }
            disposePanels()
            root?.parent = null
        }
        controllerHandles = null
        rowReference = null
        root = null
        session = null
    }

    private fun Plane.pose() = Pose(Vector3(x, y, -depth), Quaternion.fromAxisAngle(Vector3.Up, yaw))

    private inner class SpatialPanel(
        xr: Session,
        val entity: PanelEntity,
        val view: SceneView,
        var plane: Plane,
    ) : EntityMoveListener, Consumer<ResizeEvent> {
        private var moving = false
        private var resizing = false
        private val gestures = PanelGestures(view, {
            active && panels[plane.slot] === this && !moving && !resizing
        }, onBack = {
            if (active && panels[plane.slot] === this) toggle()
        }) { gesture, point ->
            cancelHeadPlacement()
            onPanelGesture(plane.slot, gesture, point)
        }
        private val movable = MovableComponent.createCustomMovable(xr, false, activity.mainExecutor, this)
        val resizable = ResizableComponent.create(xr,
            FloatSize3d(MIN_PANEL_SIZE, MIN_PANEL_SIZE, 0f), FloatSize3d(MAX_PANEL_SIZE, MAX_PANEL_SIZE, 0f),
            activity.mainExecutor, this)

        fun attachHandles(): Boolean {
            view.contentDescription = plane.label.ifBlank { "Display ${plane.slot + 1}" }
            val canMove = entity.addComponent(movable)
            val canResize = entity.addComponent(resizable)
            resizable.isAutoHideContentWhileResizingEnabled = false
            syncHandles(plane.size)
            resizable.isFixedAspectRatioEnabled = plane.locked
            return canMove && canResize
        }

        private fun syncHandles(size: Size) {
            val bounds = FloatSize3d(size.width, size.height, 0f)
            movable.size = bounds
            resizable.affordanceSize = bounds
        }

        fun setSize(size: Size) {
            entity.size = FloatSize2d(size.width, size.height)
            syncHandles(size)
        }

        fun updateContent(next: Plane) {
            plane = next
            view.contentDescription = next.label.ifBlank { "Display ${next.slot + 1}" }
            view.update(RenderScene(listOf(next), pictureClarity = pictureClarity))
        }

        private fun move(proposed: Pose, finished: Boolean) {
            if (panels[plane.slot] !== this) return
            val position = proposed.translation
            val yaw = proposed.rotation.eulerAngles.y
            if (!position.x.isFinite() || !position.y.isFinite() || !position.z.isFinite() || !yaw.isFinite()) {
                if (finished) entity.setPose(plane.pose())
                return
            }
            val moved = plane.copy(x = position.x, y = position.y, depth = -position.z, yaw = yaw).bounded()
            entity.setPose(moved.pose())
            if (finished) {
                updateContent(moved)
                onMoveFinished(moved)
            }
        }

        override fun onMoveStart(entity: Entity, initialInputRay: Ray, initialPose: Pose, initialScale: Float, initialParent: Entity) {
            cancelHeadPlacement()
            moving = true
            gestures.cancel()
        }

        override fun onMoveUpdate(entity: Entity, currentInputRay: Ray, currentPose: Pose, currentScale: Float) {
            cancelHeadPlacement()
            moving = true
            gestures.cancel()
            move(currentPose, false)
        }

        override fun onMoveEnd(entity: Entity, finalInputRay: Ray, finalPose: Pose, finalScale: Float, updatedParent: Entity?) {
            moving = false
            gestures.cancel()
            move(finalPose, true)
        }

        override fun accept(event: ResizeEvent) {
            if (event.entity !== entity || panels[plane.slot] !== this) return
            cancelHeadPlacement()
            resizing = event.resizeState == ResizeEvent.ResizeState.START || event.resizeState == ResizeEvent.ResizeState.ONGOING
            gestures.cancel()
            if (event.resizeState != ResizeEvent.ResizeState.END) return
            val width = event.newSize.width
            val height = event.newSize.height
            if (!width.isFinite() || !height.isFinite() || width <= 0f || height <= 0f) {
                syncHandles(plane.size)
                return
            }
            val size = if (plane.locked) {
                val current = plane.size
                val scale = minOf(width / current.width, height / current.height).coerceIn(
                    MIN_PANEL_SIZE / minOf(current.width, current.height), MAX_PANEL_SIZE / maxOf(current.width, current.height))
                Size(current.width * scale, current.height * scale)
            } else Size(width.coerceIn(MIN_PANEL_SIZE, MAX_PANEL_SIZE), height.coerceIn(MIN_PANEL_SIZE, MAX_PANEL_SIZE))
            // SceneCore rounds a panel's meter dimensions through its pixel backing surface.
            // Releasing a handle without a size change should preserve temporary Enlarge.
            if (abs(size.width - plane.size.width) < .001f && abs(size.height - plane.size.height) < .001f) {
                syncHandles(plane.size)
                return
            }
            // The native outline follows the drag. Resize the live video surface once, on release.
            setSize(size)
            updateContent(plane.copy(size = size))
            onResizeFinished(plane.slot, size)
        }

        fun closeInput() = gestures.close()

        fun detach() {
            closeInput()
            entity.removeComponent(resizable)
            entity.removeComponent(movable)
            view.visibility = android.view.View.GONE
            entity.parent = null
        }
    }

    companion object {
        fun supported(activity: ComponentActivity): Boolean =
            Build.VERSION.SDK_INT >= 34 && activity.packageManager.hasSystemFeature("android.software.xr.api.spatial")
    }
}
