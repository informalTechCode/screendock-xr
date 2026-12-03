// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import android.view.inspector.WindowInspector
import android.widget.CompoundButton
import io.github.informaltechcode.quietview.capture.InputController
import io.github.informaltechcode.quietview.geometry.Plane
import io.github.informaltechcode.quietview.render.RenderFrame
import io.github.informaltechcode.quietview.render.RenderScene
import io.github.informaltechcode.quietview.render.RenderSource
import io.github.informaltechcode.quietview.render.SceneView
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.math.abs

internal fun checkCaptureProtection(activity: Activity, flags: Int) {
    val prefs = activity.getPreferences(0)
    val allowed = prefs.getBoolean("developer_tools", false) && prefs.getBoolean("allow_screen_recording", false)
    val secure = flags and WindowManager.LayoutParams.FLAG_SECURE != 0
    check(secure == !allowed) { "Recording allowed = $allowed, window secure = $secure" }
}

/** Exercise the developer option using the phone emulator's system compositor and an in-memory video fixture. */
internal fun ViewerInstrumentation.checkScreenRecording() {
    fun launch() = startActivitySync(Intent(targetContext, ViewerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    var activity = launch()
    val prefs = activity.getPreferences(0)
    val previous = prefs.all.filterKeys { it == "developer_tools" || it == "allow_screen_recording" }
    val developer = "Developer tools"
    val recording = "Allow screen recording"
    fun visibleWindowFor(label: String) =
        WindowInspector.getGlobalWindowViews().lastOrNull { it.isShown && find(it, label) != null }
    fun windowFor(label: String) = checkNotNull(visibleWindowFor(label)) { "No visible window contains $label" }
    fun tap(label: String) {
        await { visibleWindowFor(label) != null }
        mainCall {
            val action = checkNotNull(find(windowFor(label), label))
            check(action.isEnabled && action.isShown) { "$label is unavailable" }
            action.performClick()
        }
        waitForIdleSync()
    }
    fun settings() { tap("Controls"); tap("Application settings") }
    fun verify(expected: Boolean, developerEnabled: Boolean) = mainCall {
        check(prefs.getBoolean("allow_screen_recording", false) == expected) { "Unexpected saved recording choice" }
        checkCaptureProtection(activity, activity.window.attributes.flags)
        val panel = windowFor(developer)
        checkCaptureProtection(activity, (panel.layoutParams as WindowManager.LayoutParams).flags)
        val toggle = find(panel, recording) as? CompoundButton
        check(if (developerEnabled) toggle?.isChecked == expected else toggle == null) { "Incorrect recording switch state" }
    }
    fun restart() {
        mainCall { activity.finish() }
        waitForIdleSync()
        activity = launch()
    }
    try {
        check(prefs.edit().remove("allow_screen_recording").remove("developer_tools").commit())
        restart()
        settings()
        verify(false, false)
        tap(developer)
        verify(false, true)
        tap(recording)
        verify(true, true)
        tap("Done")
        checkCapturedFeed(activity, true)
        restart()
        settings()
        verify(true, true)
        tap(recording)
        verify(false, true)
        tap("Done")
        checkCapturedFeed(activity, false)
        settings()
        tap(recording)
        tap(developer)
        verify(false, false)
        tap(developer)
        verify(false, true)
    } finally {
        mainCall { activity.finish() }
        val edit = prefs.edit().remove("developer_tools").remove("allow_screen_recording")
        previous.forEach { (key, value) -> edit.putBoolean(key, value as Boolean) }
        edit.commit()
    }
}

private fun ViewerInstrumentation.checkCapturedFeed(activity: Activity, allowed: Boolean) {
    await { activity.hasWindowFocus() }
    val inputs = field(activity, "inputs") as InputController
    check(inputs.devices.isEmpty() && inputs.slots.none { it.device != null }) { "Screen capture check requires an emulator without USB inputs" }
    @Suppress("UNCHECKED_CAST")
    val feeds = field(inputs, "sources") as AtomicReferenceArray<RenderSource?>
    val chrome = field(activity, "chrome") as ViewerControls
    val idle = field(chrome, "idle") as View
    val preview = field(activity, "preview") as SceneView
    val updates = field(activity, "updates") as Handler
    val refresh = field(activity, "refresh") as Runnable
    val colors = listOf(Color.rgb(24, 221, 52), Color.rgb(219, 36, 199))
    val images = colors.map { color -> Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888).apply { eraseColor(color) } }
    val index = AtomicInteger()
    val drawn = AtomicInteger(-1)
    val source = RenderSource {
        val frame = index.get()
        object : RenderFrame {
            override val width = 64
            override val height = 36
            override val bitmap = images[frame]
            override val yuy2: ByteBuffer? = null
            override val sequence = frame.toLong() + 1
            override val receivedNanos = System.nanoTime()
            override fun close() { drawn.set(frame) }
        }
    }
    val center = mainCall {
        updates.removeCallbacks(refresh)
        check(feeds.compareAndSet(0, null, source))
        idle.visibility = View.GONE
        preview.update(RenderScene(listOf(Plane(0))))
        IntArray(2).also { preview.getLocationOnScreen(it); it[0] += preview.width / 2; it[1] += preview.height / 2 }
    }
    try {
        for ((frame, expected) in colors.withIndex()) {
            index.set(frame)
            await { drawn.get() == frame }
            val deadline = SystemClock.uptimeMillis() + 10_000
            var hiddenFrames = 0
            var lastPixel: Int? = null
            var verified = false
            while (SystemClock.uptimeMillis() < deadline) {
                val screen = uiAutomation.takeScreenshot()
                if (screen == null) {
                    SystemClock.sleep(50)
                    continue
                }
                val readable = if (screen.config == Bitmap.Config.HARDWARE) screen.copy(Bitmap.Config.ARGB_8888, false) else screen
                val pixel = try {
                    readable.getPixel(center[0], center[1])
                } finally {
                    if (readable !== screen) readable.recycle()
                    screen.recycle()
                }
                val matches = abs(Color.red(pixel) - Color.red(expected)) < 20 &&
                    abs(Color.green(pixel) - Color.green(expected)) < 20 && abs(Color.blue(pixel) - Color.blue(expected)) < 20
                lastPixel = pixel
                check(allowed || !matches) { "Protected synthetic frame $frame was visible in system capture." }
                verified = if (allowed) matches else ++hiddenFrames >= 4
                if (verified) break
                SystemClock.sleep(50)
            }
            check(verified) {
                val captured = lastPixel?.let(Integer::toHexString)
                when {
                    captured == null -> "System compositor returned no screenshot for frame $frame (recording allowed: $allowed)"
                    allowed -> "Synthetic frame $frame expected ${Integer.toHexString(expected)}, captured $captured"
                    else -> "Only $hiddenFrames of 4 screenshots showed protected frame $frame redacted"
                }
            }
            if (allowed && recordingFixture) {
                // Keep each verified frame visible for an external adb screenrecord session.
                if (frame == 0) sendStatus(2, Bundle().apply { putString("recording_fixture", "ready") })
                SystemClock.sleep(3_000)
            }
        }
    } finally {
        mainCall {
            feeds.compareAndSet(0, source, null)
            idle.visibility = View.VISIBLE
            updates.post(refresh)
        }
    }
}
