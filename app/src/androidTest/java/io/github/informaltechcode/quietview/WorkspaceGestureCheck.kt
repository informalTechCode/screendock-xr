// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import android.app.Activity
import android.app.AlertDialog
import android.os.SystemClock
import android.util.TypedValue
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.SeekBar
import android.widget.TextView
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Ray
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.EntityMoveListener
import androidx.xr.scenecore.MovableComponent
import androidx.xr.scenecore.PanelEntity
import androidx.xr.scenecore.ResizableComponent
import androidx.xr.scenecore.Space
import androidx.xr.scenecore.scene
import io.github.informaltechcode.quietview.capture.InputController
import io.github.informaltechcode.quietview.capture.VideoFormat
import io.github.informaltechcode.quietview.capture.VideoMode
import io.github.informaltechcode.quietview.geometry.LayoutStore
import io.github.informaltechcode.quietview.geometry.PictureFraming
import io.github.informaltechcode.quietview.geometry.PictureRotation
import io.github.informaltechcode.quietview.geometry.Size
import io.github.informaltechcode.quietview.workspace.AuraWorkspace
import kotlin.math.abs

internal fun ViewerInstrumentation.checkWorkspacePanelGestures(activity: Activity, workspace: AuraWorkspace, inputs: InputController) {
    val store = field(activity, "layout") as LayoutStore
    val previousMatchCapture = store.matchFullSpaceCapture
    val first = store[0]
    val second = store[1]
    val choices = inputs.slots[1].choices
    val mode = VideoMode(VideoFormat.MJPEG, 1280, 720, 333_333, 1, 0, true,
        1, 1, 4096, 0x110, 48_000_000, emptyList(), 1f, true)
    val chrome = field(activity, "chrome") as ViewerControls
    val dialogs = field(chrome, "dialogs") as ViewerDialogs
    @Suppress("UNCHECKED_CAST")
    val redraw = field(inputs, "changed") as () -> Unit
    val panels = field(workspace, "panels") as Map<*, *>
    fun panel(index: Int) = checkNotNull(panels[index])
    fun view(index: Int) = field(panel(index), "view") as View
    fun entity(index: Int) = field(panel(index), "entity") as PanelEntity
    val controller = (field(workspace, "session") as Session).scene.mainPanelEntity
    lateinit var originalPose: Pose
    lateinit var parked: Pose
    var originalScale = 1f
    var parkedScale = 1f
    var feedPoses = emptyMap<Int, Pose>()
    fun snapshotFeeds() = panels.keys.filterIsInstance<Int>().associateWith { entity(it).getPose(Space.ACTIVITY) }
    fun near(first: Pose, second: Pose): Boolean {
        val difference = first.inverse.compose(second)
        return difference.translation.length < .006f && abs(difference.rotation.w) > .9999f
    }
    fun checkAnchor(index: Int, x: Float, y: Float) {
        val feed = entity(index)
        val local = feed.getPose(Space.ACTIVITY).inverse.compose(controller.getPose(Space.ACTIVITY))
        val scale = feed.getScale(Space.ACTIVITY)
        val expectedX = (x - .5f) * feed.size.width * scale
        val expectedY = (.5f - y) * feed.size.height * scale
        check(abs(local.translation.x - expectedX) < .006f && abs(local.translation.y - expectedY) < .006f &&
            local.translation.z in 0.02f..0.10f && abs(local.rotation.w) > .9999f) {
            "Expected settings on Display ${index + 1} at feed-local ($expectedX, $expectedY) after pressing ($x, $y), got $local"
        }
        for ((slot, pose) in feedPoses) check(near(pose, entity(slot).getPose(Space.ACTIVITY)))
    }
    fun current() = (field(dialogs, "current") as? AlertDialog)?.takeIf { it.isShowing }?.window?.decorView as? ViewGroup
    fun shell() = current()?.findViewById<ViewGroup>(android.R.id.custom)?.getChildAt(0)
    fun awaitShell() {
        await { shell()?.let { it.width > 0 && it.height > 0 && !it.isLayoutRequested } == true }
        waitForIdleSync()
    }
    fun widthInMeters(view: View): Float {
        val panelWidth = controller.size.width * controller.getScale(Space.ACTIVITY)
        return view.width * panelWidth / controller.sizeInPixels.width
    }
    fun checkSubmenuWidth(expected: Float) {
        awaitShell()
        runOnMainSync {
            val actual = widthInMeters(checkNotNull(shell()))
            check(abs(actual - expected) < .025f) { "Quick settings was ${expected}m wide and its submenu is ${actual}m wide" }
        }
    }
    fun awaitRestored() = await { current() == null && near(parked, controller.getPose(Space.ACTIVITY)) &&
        abs(parkedScale - controller.getScale(Space.ACTIVITY)) < .005f }
    fun hasTitle(title: String) = current()?.let { views(it).filterIsInstance<TextView>().any { row -> row.text.toString() == title } } == true
    fun click(label: String) {
        await { current()?.let { find(it, label) } != null }
        runOnMainSync { check(checkNotNull(find(checkNotNull(current()), label)).performClick()) }
    }
    fun send(index: Int, action: Int, down: Long, offset: Float = 0f, at: Long = SystemClock.uptimeMillis(),
             x: Float = .5f, y: Float = .5f) {
        val target = view(index)
        val event = MotionEvent.obtain(down, at, action, target.width * x + offset, target.height * y, 0)
        try {
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            target.dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }
    fun tap(index: Int, at: Long = SystemClock.uptimeMillis(), x: Float = .5f, y: Float = .5f) {
        send(index, MotionEvent.ACTION_DOWN, at, at = at, x = x, y = y)
        send(index, MotionEvent.ACTION_UP, at, at = at, x = x, y = y)
    }
    val tapTimeout = ViewConfiguration.getDoubleTapTimeout().toLong() + 80L
    fun doubleTap(index: Int) {
        runOnMainSync {
            // Keep the event times within the system double-tap window even on a busy emulator.
            val now = SystemClock.uptimeMillis()
            tap(index, now - 80L)
            tap(index, now)
        }
        SystemClock.sleep(tapTimeout)
    }
    fun quick(index: Int, x: Float, y: Float, accessibility: Boolean = false): Float {
        val down = SystemClock.uptimeMillis()
        runOnMainSync {
            if (accessibility) check(view(index).performLongClick())
            else send(index, MotionEvent.ACTION_DOWN, down, x = x, y = y)
        }
        try {
            await { hasTitle("Display ${index + 1} quick settings") }
        } finally {
            if (!accessibility) runOnMainSync { send(index, MotionEvent.ACTION_UP, down, x = x, y = y) }
        }
        awaitShell()
        return mainCall {
            val menu = checkNotNull(current())
            checkAnchor(index, x, y)
            val card = checkNotNull(shell())
            val feed = entity(index)
            val scale = feed.getScale(Space.ACTIVITY)
            val actual = widthInMeters(card)
            val cardHeight = card.height * controller.size.height * controller.getScale(Space.ACTIVITY) / controller.sizeInPixels.height
            val expected = maxOf(.72f, minOf(.9f * feed.size.width * scale, 1.1f * feed.size.height * scale * actual / cardHeight))
            check(abs(actual - expected) < .035f) { "Display ${index + 1} expected ${expected}m Quick Settings, got ${actual}m" }
            val metrics = menu.resources.displayMetrics
            val minText = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 22f, metrics)
            for (label in listOf("Brightness", "Aspect ratio", "Rotate picture", "Capture format & resolution")) {
                val button = checkNotNull(find(menu, label))
                check(button.textSize >= minText - 1f && button.height >= 68f * metrics.density - 1f) {
                    "$label was ${button.textSize}px type in a ${button.height}px row"
                }
                val layout = checkNotNull(button.layout)
                check((0 until layout.lineCount).all { layout.getEllipsisCount(it) == 0 })
            }
            actual
        }
    }

    try {
        runOnMainSync {
            dialogs.dismissCurrent()
            store.matchFullSpaceCapture = true
            val historical = first.copy(size = Size(1.25f, .78f), framing = PictureFraming.FULL, pictureRotation = PictureRotation.NONE)
            store.update(historical)
            redraw()
            val fitted = entity(0)
            val move = fitted.getComponentsOfType(MovableComponent::class.java).single()
            val resize = fitted.getComponentsOfType(ResizableComponent::class.java).single()
            // The fixture sends 16:9. Its historical 1.25-by-.78 m panel would have black bars.
            check(abs(fitted.size.height - .703125f) < .004f && abs(fitted.size.width - 1.25f) < .004f)
            check(abs(move.size.height - fitted.size.height) < .004f &&
                abs(resize.affordanceSize.width - fitted.size.width) < .004f && resize.isFixedAspectRatioEnabled)
            check(store[0] == historical)
            store.update(historical.copy(pictureRotation = PictureRotation.RIGHT))
            redraw()
            check(abs(fitted.size.width - .78f * 9f / 16f) < .004f && abs(fitted.size.height - .78f) < .004f)
            check(abs(move.size.width - fitted.size.width) < .004f && abs(resize.affordanceSize.height - fitted.size.height) < .004f)
            store.update(first.copy(size = Size(.8f, .45f)))
            store.update(second.copy(size = Size(1.6f, .9f), brightness = 87, framing = PictureFraming.FULL))
            inputs.slots[1].choices = listOf(mode, mode.copy(interval100ns = 166_833),
                mode.copy(interval100ns = 333_667), mode.copy(interval100ns = 400_000))
            redraw()
            originalPose = controller.getPose(Space.ACTIVITY)
            originalScale = controller.getScale(Space.ACTIVITY)
            // Preserve an actual user-positioned, scaled controller through every submenu.
            parked = originalPose.compose(Pose(Vector3(.11f, .07f, -.09f), Quaternion.fromAxisAngle(Vector3.Up, -15f)))
            parkedScale = originalScale * 1.12f
            controller.setPose(parked, Space.ACTIVITY)
            controller.setScale(parkedScale, Space.ACTIVITY)
            feedPoses = snapshotFeeds()
        }
        await { view(0).width > 0 && view(1).width > 0 }
        runOnMainSync {
            val down = SystemClock.uptimeMillis()
            send(1, MotionEvent.ACTION_DOWN, down)
            val drag = ViewConfiguration.get(activity).scaledTouchSlop * 3f
            send(1, MotionEvent.ACTION_MOVE, down, drag)
            send(1, MotionEvent.ACTION_UP, down, drag)
            val cancel = SystemClock.uptimeMillis()
            send(0, MotionEvent.ACTION_DOWN, cancel)
            send(0, MotionEvent.ACTION_CANCEL, cancel)
            // The runtime can start a native panel move while a confirmed single tap is pending.
            tap(0)
            val target = entity(0)
            val move = panel(0) as EntityMoveListener
            val ray = Ray(Vector3(0f, 0f, 0f), Vector3(0f, 0f, -1f))
            move.onMoveStart(target, ray, target.getPose(), 1f, checkNotNull(target.parent))
            move.onMoveEnd(target, ray, target.getPose(), 1f, null)
        }
        SystemClock.sleep(tapTimeout)
        runOnMainSync {
            check(current() == null && field(activity, "enlarged") == null)
            tap(1, x = .27f, y = .38f)
            check(current() == null) { "Single tap opened settings before a double tap could finish" }
        }
        await { hasTitle("Display settings") && current()?.let { find(it, "Picture framing") } != null }
        runOnMainSync {
            check(field(activity, "selected") == 1)
            checkAnchor(1, .27f, .38f)
            check(abs(controller.getScale(Space.ACTIVITY) - parkedScale) < .005f)
        }
        click("Done")
        awaitRestored()

        doubleTap(0)
        runOnMainSync {
            check(current() == null && abs(entity(0).size.width - 1.2f) < .02f)
            check(abs(entity(1).size.width - 1.6f) < .02f && store[0].size == Size(.8f, .45f))
            check(near(parked, controller.getPose(Space.ACTIVITY)))
            check(abs(controller.getScale(Space.ACTIVITY) - parkedScale) < .005f)
        }
        doubleTap(0)
        runOnMainSync { check(current() == null && abs(entity(0).size.width - .8f) < .02f) }

        runOnMainSync {
            val target = entity(1)
            val move = panel(1) as EntityMoveListener
            val ray = Ray(Vector3(0f, 0f, 0f), Vector3(0f, 0f, -1f))
            val moved = Pose(Vector3(.49f, .31f, -2.7f), Quaternion.fromAxisAngle(Vector3.Up, 36f))
            move.onMoveStart(target, ray, target.getPose(), 1f, checkNotNull(target.parent))
            move.onMoveUpdate(target, ray, moved, 1f)
            move.onMoveEnd(target, ray, moved, 1f, null)
            check(near(moved, target.getPose()))
            feedPoses = snapshotFeeds()
        }
        val wideMenu = quick(1, .23f, .71f)
        SystemClock.sleep(tapTimeout)
        click("Brightness")
        await { hasTitle("Picture brightness") }
        checkSubmenuWidth(wideMenu)
        runOnMainSync {
            checkAnchor(1, .23f, .71f)
            val slider = views(checkNotNull(current())).filterIsInstance<SeekBar>().single()
            check(slider.progress == 87)
            slider.progress = 53
            check(store[1].brightness == 53 && store[0].brightness == first.brightness)
        }
        click("Done")
        awaitRestored()
        quick(1, .81f, .24f)
        click("Aspect ratio")
        await { hasTitle("Picture framing") }
        checkSubmenuWidth(wideMenu)
        runOnMainSync { checkAnchor(1, .81f, .24f) }
        click("Tall phone crop · 9:20")
        runOnMainSync { check(store[1].framing == PictureFraming.TALL_PHONE && store[0].framing == first.framing) }
        awaitRestored()
        val portraitMenu = quick(1, .31f, .78f)
        click("Capture format & resolution")
        await { hasTitle("Capture format & resolution") && current()?.let { find(it, "MJPEG") } != null }
        checkSubmenuWidth(portraitMenu)
        runOnMainSync {
            val menu = checkNotNull(current())
            check(views(menu).filterIsInstance<android.widget.RadioButton>().count() == 2)
            check(find(menu, "Automatic") != null && find(menu, "YUY2") == null)
        }
        click("MJPEG")
        val resolution = "1280 × 720 · 16:9"
        await { hasTitle("MJPEG resolution") && current()?.let { find(it, resolution) } != null }
        click(resolution)
        await { hasTitle("MJPEG · $resolution") && current()?.let { find(it, "59.94 fps") } != null }
        checkSubmenuWidth(portraitMenu)
        runOnMainSync { checkAnchor(1, .31f, .78f) }
        click("59.94 fps")
        awaitRestored()
        quick(1, .5f, .5f, accessibility = true)
        // Replace an open menu on another feed. Its pending dismissal must preserve the new anchor.
        val smallerMenu = quick(0, .5f, .5f, accessibility = true)
        check(smallerMenu < wideMenu * .8f) { "Quick Settings kept the larger display's size" }
        runOnMainSync {
            val popup = field(dialogs, "current") as AlertDialog
            val now = SystemClock.uptimeMillis()
            val outside = MotionEvent.obtain(now, now, MotionEvent.ACTION_OUTSIDE, -1f, -1f, 0)
            try { popup.dispatchTouchEvent(outside) } finally { outside.recycle() }
        }
        awaitRestored()

        // A narrow portrait window still needs readable controls. A very wide feed is constrained by its height.
        runOnMainSync {
            store.update(first.copy(size = Size(.24f, .55f)))
            store.update(second.copy(size = Size(2.4f, .55f)))
            redraw()
            feedPoses = snapshotFeeds()
        }
        quick(0, .5f, .5f, accessibility = true)
        quick(1, .5f, .5f, accessibility = true)
        runOnMainSync { check(view(0).performClick()) }
        await { hasTitle("Display settings") }
        runOnMainSync {
            checkAnchor(0, .5f, .5f)
            check(abs(controller.getScale(Space.ACTIVITY) - parkedScale) < .005f) {
                "Single-click display settings retained Quick Settings scale"
            }
        }
        click("Done")
        awaitRestored()
    } finally {
        runOnMainSync {
            dialogs.dismissCurrent()
            store.matchFullSpaceCapture = previousMatchCapture
            store.update(first)
            store.update(second)
            inputs.slots[1].choices = choices
            redraw()
            controller.setPose(originalPose, Space.ACTIVITY)
            controller.setScale(originalScale, Space.ACTIVITY)
        }
    }
}
