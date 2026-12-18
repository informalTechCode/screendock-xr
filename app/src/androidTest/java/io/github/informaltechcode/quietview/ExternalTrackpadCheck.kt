// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import android.app.Presentation
import android.content.BroadcastReceiver
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.view.Display
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.inspector.WindowInspector
import android.widget.Button
import android.widget.SeekBar
import io.github.informaltechcode.quietview.capture.InputController
import io.github.informaltechcode.quietview.geometry.LayoutStore
import io.github.informaltechcode.quietview.geometry.PictureRotation
import io.github.informaltechcode.quietview.geometry.Plane
import io.github.informaltechcode.quietview.geometry.Size
import io.github.informaltechcode.quietview.geometry.curvedRow
import io.github.informaltechcode.quietview.render.PanelHandle
import io.github.informaltechcode.quietview.render.PointerHits
import io.github.informaltechcode.quietview.render.PointerPosition
import io.github.informaltechcode.quietview.render.RenderFrame
import io.github.informaltechcode.quietview.render.RenderSource
import io.github.informaltechcode.quietview.tracking.AuraFrames
import io.github.informaltechcode.quietview.tracking.AuraInputControl
import io.github.informaltechcode.quietview.tracking.GlassesDisplayMode
import io.github.informaltechcode.quietview.workspace.ExternalWorkspace
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.math.abs

internal fun ViewerInstrumentation.secureOverlayDisplay(): Display? =
    targetContext.getSystemService(DisplayManager::class.java)
        ?.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).orEmpty()
        .firstOrNull { it.isValid && it.flags and Display.FLAG_SECURE != 0 }

/** Pick an interior point in the geometry published by the compositor for this actual display. */
internal fun PointerHits.target(slot: Int, handle: PanelHandle? = null): PointerPosition? {
    val points = mutableListOf<PointerPosition>()
    for (y in 1 until 128) for (x in 1 until 128) {
        val point = PointerPosition(x / 128f, y / 128f)
        val hit = hitAt(point)
        if (hit?.slot == slot && hit.handle == handle) points.add(point)
    }
    if (points.isEmpty()) return null
    val centerX = (points.minOf { it.x } + points.maxOf { it.x }) / 2
    val centerY = (points.minOf { it.y } + points.maxOf { it.y }) / 2
    return points.minBy { abs(it.x - centerX) + abs(it.y - centerY) }
}

/** Uses the emulator's secure simulated secondary display and synthetic feeds. */
internal fun ViewerInstrumentation.checkExternalTrackpad() {
    val display = checkNotNull(secureOverlayDisplay())
    val activity = startActivitySync(Intent(targetContext, ViewerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    val external = field(activity, "external") as ExternalWorkspace
    val controller = field(activity, "inputs") as InputController
    @Suppress("UNCHECKED_CAST")
    val feeds = field(controller, "sources") as AtomicReferenceArray<RenderSource?>
    val view = (field(activity, "trackpad") as WorkspaceTrackpad).view
    val pad by lazy { views(view).first { it.contentDescription?.startsWith("Workspace trackpad.") == true } }
    val preview = field(activity, "preview") as View
    val layout = field(activity, "layout") as LayoutStore
    val previous = mainCall { layout.visible }
    val left = Plane(0, x = -.40f, size = Size(.55f, .44f))
    val right = Plane(1, x = .40f, size = Size(.55f, .44f))
    val pixels = Bitmap.createBitmap(32, 18, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
    val source = RenderSource {
        object : RenderFrame {
            override val width = pixels.width
            override val height = pixels.height
            override val sequence = 1L
            override val receivedNanos = System.nanoTime()
            override val bitmap = pixels
            override val yuy2: ByteBuffer? = null
            override fun close() = Unit
        }
    }
    fun button(label: String) = WindowInspector.getGlobalWindowViews().asSequence().filter { it.isShown }
        .flatMap(::views).filterIsInstance<Button>().lastOrNull { it.isShown && it.text.toString().substringBefore('\n') == label }
    fun tap(label: String) = await { button(label)?.performClick() == true }
    fun dispatchTouch(action: Int, start: Long, eventTime: Long, x: Float, y: Float) {
        val event = MotionEvent.obtain(start, eventTime, action, pad.width * x, pad.height * y, 0)
        try { check(pad.dispatchTouchEvent(event)) } finally { event.recycle() }
    }
    fun touch(action: Int, start: Long, x: Float, y: Float) =
        mainCall { dispatchTouch(action, start, SystemClock.uptimeMillis(), x, y) }
    fun stroke(dx: Float = 0f, dy: Float = 0f, hold: Boolean = false, cancel: Boolean = false, afterMove: () -> Unit = {}) {
        val start = SystemClock.uptimeMillis()
        touch(MotionEvent.ACTION_DOWN, start, .45f, .45f)
        if (hold) await { field(pad, "held") == true }
        if (dx != 0f || dy != 0f) {
            touch(MotionEvent.ACTION_MOVE, start, .45f + dx, .45f + dy)
            afterMove()
        }
        touch(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, start, .45f + dx, .45f + dy)
    }
    fun doubleTap() = mainCall {
        // Dispatch one gesture in a single UI turn so a busy emulator cannot split its taps.
        val end = SystemClock.uptimeMillis()
        for (start in listOf(end - 90, end - 10)) {
            dispatchTouch(MotionEvent.ACTION_DOWN, start, start, .45f, .45f)
            dispatchTouch(MotionEvent.ACTION_UP, start, start + 10, .45f, .45f)
        }
    }
    try {
        tap("Controls")
        tap("Open external workspace")
        tap(display.name)
        tap("Cancel")
        mainCall { check(!external.isPresenting && view.visibility != View.VISIBLE) }
        tap("Controls")
        tap("Open external workspace")
        tap(display.name)
        mainCall {
            layout.replace(listOf(left, right))
            feeds.set(0, source)
            feeds.set(1, source)
        }
        tap("Enter Workspace")
        await { external.isPresenting }
        val pointer = mainCall {
            check(view.visibility == View.VISIBLE && preview.visibility == View.GONE)
            checkNotNull(external.pointer)
        }
        await { pad.width > 0 && pad.height > 0 && pointer.hits.target(1, PanelHandle.MOVE) != null }
        fun aim(handle: PanelHandle? = null) {
            mainCall { pointer.position = checkNotNull(pointer.hits.target(1, handle)) { "Missing Display 2 target: $handle" } }
        }
        stroke(.35f)
        check(pointer.position.x > .8f)
        aim()
        stroke()
        await { field(activity, "selected") == 1 && button("Move, resize and angle") != null }
        tap("Done")
        stroke(hold = true)
        await { button("Brightness") != null && button("Aspect ratio") != null }
        tap("Rotate picture")
        tap("180°")
        await { layout[1] == right.copy(pictureRotation = PictureRotation.HALF_TURN) && layout[0] == left }
        stroke(hold = true)
        tap("Rotate picture")
        tap("0° · Original")
        await { layout[1] == right }
        val originalGrip = checkNotNull(pointer.hits.target(1, PanelHandle.MOVE))
        doubleTap()
        await { field(activity, "enlarged") == 1 }
        SystemClock.sleep(ViewConfiguration.getDoubleTapTimeout().toLong() + 50)
        doubleTap()
        // The display worker may still be drawing the enlarged grip when the activity restores the size.
        await { field(activity, "enlarged") == null && pointer.hits.target(1, PanelHandle.MOVE) == originalGrip }

        val before = checkNotNull(pointer.hits.target(1))
        aim(PanelHandle.MOVE)
        stroke(dx = -.09f, dy = -.10f)
        await { layout[1].x < right.x - .02f && layout[1].y > right.y + .02f }
        val moved = mainCall { layout[1] }
        check(moved.copy(x = right.x, y = right.y, depth = right.depth, yaw = right.yaw) == right && layout[0] == left)
        // Moving left circles the viewer and turns the screen to keep facing it.
        check(abs(moved.distance - right.distance) < .001f && moved.yaw > right.yaw)
        await { pointer.hits.target(1)?.let { it.x < before.x - .04f && it.y < before.y - .04f } == true }
        val droppedAt = pointer.position
        stroke(-.12f)
        check(pointer.position.x < droppedAt.x - .08f && layout[1] == moved) { "The pointer stayed attached after dropping Display 2" }

        // A cancelled body hold-drag must leave the persisted geometry intact.
        aim()
        val resting = checkNotNull(pointer.hits.target(1))
        stroke(dx = .11f, hold = true, cancel = true) {
            await { pointer.hits.target(1)?.let { it.x > resting.x + .05f } == true }
        }
        await { pointer.hits.target(1)?.let { abs(it.x - resting.x) < .02f } == true }
        check(LayoutStore(targetContext)[1] == moved)
        aim(PanelHandle.RESIZE)
        stroke(.065f, .075f)
        await { layout[1].size.width > moved.size.width && layout[1].size.height > moved.size.height }
        val resized = mainCall { layout[1] }
        check(LayoutStore(targetContext)[1] == resized && layout[0] == left)

        tap("Move screen")
        stroke(.08f)
        await { layout[1].x > resized.x + .02f }
        tap("Closer")
        await { layout[1].distance < resized.distance }
        tap("Farther")
        tap("Done moving")
        val placed = mainCall { layout[1] }
        check(abs(placed.distance - resized.distance) < .001f && LayoutStore(targetContext)[1] == placed)

        tap("Controls")
        tap("Glasses controls")
        tap("Use tiled view")
        await { pointer.hits.target(1) != null && pointer.hits.target(1, PanelHandle.MOVE) == null }
        check(layout[1] == placed)
        tap("Controls")
        tap("Glasses controls")
        tap("Use spatial layout")
        await { pointer.hits.target(1, PanelHandle.MOVE) != null }
        tap("Move screen")
        repeat(3) { stroke(.40f) }
        tap("Done moving")
        await { pointer.hits.target(1) == null }
        tap("Controls")
        tap("Glasses controls")
        tap("Recenter")
        await {
            layout.visible == curvedRow(listOf(left, placed)) &&
                pointer.hits.target(0) != null && pointer.hits.target(1) != null
        }
        check(pointer.position == PointerPosition(.5f, .5f))
        tap("Controls")
        tap("Display settings")
        tap("Glasses display settings")
        fun brightnessSlider() = WindowInspector.getGlobalWindowViews().asSequence().filter { it.isShown }.flatMap(::views)
            .filterIsInstance<SeekBar>().firstOrNull { it.isShown && it.contentDescription == "Workspace brightness" }
        await {
            val slider = brightnessSlider() ?: return@await false
            slider.progress = 55
            button("Glasses brightness") == null && button("Aura input mode") == null
        }
        tap("Refresh rate")
        val advertised = checkNotNull(mainCall { external.refreshRates() }).modes.first()
        tap(advertised.rateLabel)
        await { external.refreshRates()?.preferredModeId == advertised.id && brightnessSlider()?.progress == 55 }
        tap("Refresh rate")
        tap("Automatic")
        await { external.refreshRates()?.preferredModeId == 0 }
        tap("Refresh rate")
        tap(advertised.rateLabel)
        await { external.refreshRates()?.preferredModeId == advertised.id }
        tap("Done")

        val lease = field(external, "lease")
        fun presentation() = field(external, "presentation") as Presentation
        fun secure(panel: Presentation) = checkNotNull(panel.window).attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
        mainCall { check(!external.allowScreenRecording && secure(presentation())) }
        for (allow in listOf(true, false)) {
            mainCall {
                val previousPanel = presentation()
                external.allowScreenRecording = allow
                val current = presentation()
                check(!previousPanel.isShowing && current.isShowing && secure(current) == !allow)
                check(field(current, "scene") !== field(previousPanel, "scene"))
                check(field(external, "lease") === lease && external.pointer === pointer)
                check(external.brightness == 55 && external.refreshRates()?.preferredModeId == advertised.id)
            }
            val previousHits = pointer.hits
            await { (field(presentation(), "scene") as View).isAttachedToWindow && pointer.hits !== previousHits }
        }

        tap("Controls")
        tap("Glasses controls")
        tap("Use tiled view")
        val beforeSleep = mainCall { layout.visible }
        val events = field(activity, "lockEvents") as BroadcastReceiver
        fun screenEvent(action: String) = mainCall { events.onReceive(activity, Intent(action)) }
        screenEvent(Intent.ACTION_SCREEN_OFF)
        screenEvent(Intent.ACTION_SCREEN_OFF)
        mainCall {
            check(!external.isPresenting && field(activity, "screenAvailable") == false)
            // Live USB workers release their sources on sleep and reopen asynchronously on wake.
            feeds.set(0, null)
            feeds.set(1, null)
        }
        screenEvent(Intent.ACTION_SCREEN_ON)
        await { external.isPresenting }
        val resumed = mainCall {
            val panel = field(external, "presentation") as Presentation
            check(panel.display.displayId == display.displayId)
            check(external.brightness == 55 && external.refreshRates()?.preferredModeId == advertised.id)
            check(view.visibility == View.VISIBLE && preview.visibility == View.GONE)
            check(field(activity, "externalTiles") == true && field(activity, "selected") == 1)
            check(layout.visible == beforeSleep)
            feeds.set(0, source)
            feeds.set(1, source)
            controller.rescan()
            checkNotNull(external.pointer)
        }
        screenEvent(Intent.ACTION_USER_PRESENT)
        await { external.pointer === resumed && resumed.hits.target(0) != null && resumed.hits.target(1) != null &&
            resumed.hits.target(1, PanelHandle.MOVE) == null }

        tap("Controls")
        tap("Glasses controls")
        val oldModeButton = mainCall { checkNotNull(button("Use spatial layout")) }
        mainCall {
            external.stop()
            external.show(display)
            check(oldModeButton.performClick())
            check(field(activity, "externalTiles") == false)
            check(external.isPresenting && external.pointer !== resumed)
        }
        await { button("Use spatial layout") == null }
        // A mode change can dismiss a real Presentation while leaving its Android display valid.
        // Supply the same readback as a connected Aura without opening any USB or network session.
        var attached = true
        val input = AuraInputControl({ attached }) {}
        val now = System.nanoTime()
        checkNotNull(input.nextCommand(now))
        val monoReply = ByteBuffer.allocate(12).putShort(0x2821).putInt(6).putInt(1).putShort(0x2200).array()
        val wire = AuraFrames(ByteArrayInputStream(monoReply))
        input.reply(checkNotNull(wire.next()), wire, now)
        val beforeChange = mainCall {
            val panel = presentation()
            check(!external.requestAuraInput(resumed, input, GlassesDisplayMode.SIDE_BY_SIDE))
            check(external.requestAuraInput(checkNotNull(external.pointer), input, GlassesDisplayMode.SIDE_BY_SIDE))
            panel.dismiss()
            panel
        }
        await { external.isPresenting && presentation() !== beforeChange && secure(presentation()) }
        mainCall {
            attached = false
            presentation().dismiss()
        }
        await { !external.isPresenting && !external.awaitingModeDisplay && field(external, "lease") == null }
        screenEvent(Intent.ACTION_SCREEN_OFF)
        screenEvent(Intent.ACTION_USER_PRESENT)
        mainCall {
            check(!external.isPresenting && view.visibility == View.GONE && preview.visibility == View.VISIBLE)
        }
    } finally {
        mainCall {
            external.stop()
            feeds.compareAndSet(0, source, null)
            feeds.compareAndSet(1, source, null)
            layout.replace(previous)
            activity.finish()
        }
    }
}
