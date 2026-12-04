// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.widget.CompoundButton
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.PanelEntity
import androidx.xr.scenecore.Space
import androidx.xr.scenecore.SpaceChangeEvent
import androidx.xr.scenecore.scene
import io.github.informaltechcode.quietview.geometry.LayoutStore
import io.github.informaltechcode.quietview.render.RenderSource
import io.github.informaltechcode.quietview.workspace.AuraWorkspace
import io.github.informaltechcode.quietview.workspace.HEAD_TRACKING_PERMISSION
import io.github.informaltechcode.quietview.workspace.RecenterHeadTracking
import io.github.informaltechcode.quietview.workspace.rowTargetFromHead
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReferenceArray
import java.util.function.Consumer
import kotlin.math.abs

/** Run explicitly on a stationary, disposable XR emulator with the stated Android permission. */
internal fun ViewerInstrumentation.checkHeadRecenter(mode: String) {
    check(mode in setOf("granted", "denied", "unavailable"))
    check(Build.HARDWARE in setOf("ranchu", "goldfish") &&
        targetContext.packageManager.hasSystemFeature("android.software.xr.api.spatial"))
    val granted = targetContext.checkSelfPermission(HEAD_TRACKING_PERMISSION) == PackageManager.PERMISSION_GRANTED
    check(granted == (mode != "denied")) { "Set the emulator HEAD_TRACKING permission before running $mode" }
    val activity = startActivitySync(Intent(targetContext, ViewerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    val workspace = field(activity, "xr") as AuraWorkspace
    val setEnabled = activity.javaClass.getDeclaredMethod("setHeadTrackingEnabled", Boolean::class.javaPrimitiveType)
        .apply { isAccessible = true }
    val preferences = activity.getPreferences(android.content.Context.MODE_PRIVATE)
    val previousSetting = preferences.getBoolean("head_tracking_recenter", false)
    val store = field(activity, "layout") as LayoutStore
    val previous = store[0]
    @Suppress("UNCHECKED_CAST")
    val feeds = field(checkNotNull(field(activity, "inputs")), "sources") as AtomicReferenceArray<RenderSource?>
    val previousSource = feeds.get(0)
    try {
        await { workspace.available }
        val scene = (field(workspace, "session") as Session).scene
        if (granted) {
            mainCall { setEnabled.invoke(activity, false) }
            fun tap(label: String) {
                mainCall {
                    val action = checkNotNull(find(actionWindow(activity, label), label))
                    check(action.isEnabled)
                    action.performClick()
                }
                waitForIdleSync()
            }
            tap("Controls")
            tap("Application settings")
            val label = activity.getString(R.string.recenter_head_direction)
            mainCall { check(!(find(actionWindow(activity, label), label) as CompoundButton).isChecked) }
            tap(label)
            mainCall { check((find(actionWindow(activity, label), label) as CompoundButton).isChecked) }
            tap("Done")
        }
        mainCall {
            // A stored opt-in can outlive Android's permission grant.
            if (!granted) setEnabled.invoke(activity, true)
            check(workspace.headTrackingForRecenter == granted)
            feeds.set(0, RenderSource { null })
            store.update(previous.copy(x = -.27f, y = .31f))
            workspace.toggle()
        }
        await { workspace.active && scene.keyEntity !== scene.mainPanelEntity }
        val tracker = field(workspace, "headTracking") as RecenterHeadTracking
        fun sample(): Pose? {
            val result = CompletableFuture<Pose?>()
            mainCall { tracker.sample { result.complete(it) } }
            return result.get(5, TimeUnit.SECONDS)
        }
        var observed = sample()
        val deadline = SystemClock.uptimeMillis() + 4_000
        while (granted && observed == null && SystemClock.uptimeMillis() < deadline) {
            SystemClock.sleep(100)
            observed = sample()
        }
        check((observed != null) == (mode == "granted")) {
            if (observed == null) "The emulator gave no tracked VIEW pose in Android unbounded space"
            else "Received a tracked VIEW pose in the $mode fallback fixture"
        }
        val systemCenter = Pose(Vector3(-3f, -2f, -1f))
        val expected = mainCall {
            observed?.let { scene.perceptionSpace.transformPoseTo(rowTargetFromHead(it), scene.activitySpace) } ?: systemCenter
        }
        if (observed != null) check((expected.translation - systemCenter.translation).length > .25f)
        @Suppress("UNCHECKED_CAST")
        val listener = field(scene, "spaceChangedListener") as Consumer<SpaceChangeEvent>
        val panels = field(workspace, "panels") as Map<*, *>
        val panel = field(checkNotNull(panels[0]), "entity") as PanelEntity
        fun centered(target: Pose): Boolean {
            val actual = checkNotNull(scene.keyEntity).getPose(Space.ACTIVITY)
            return (actual.translation - target.translation).length < .08f && abs(actual.rotation.dot(target.rotation)) > .997f
        }
        mainCall {
            check(store[0].x == -.27f && store[0].y == .31f) { "Entry must preserve the custom placement" }
            listener.accept(SpaceChangeEvent(systemCenter, 1f))
        }
        await { centered(expected) && store[0].x == -.27f && store[0].y == .31f }
        check(("head tracking unavailable" in workspace.status) == (mode == "unavailable"))
        mainCall { setEnabled.invoke(activity, false) }
        check(sample() == null)
        val disabledCenter = Pose(Vector3(.4f, -.36f, -1.2f))
        mainCall { listener.accept(SpaceChangeEvent(disabledCenter, 1f)) }
        await { centered(disabledCenter) }
        mainCall { check(workspace.recenter()) }
        await {
            store[0].x == 0f && store[0].y == 0f &&
                (panel.getPose(Space.ACTIVITY).translation - disabledCenter.translation).length < .08f
        }
    } finally {
        mainCall {
            setEnabled.invoke(activity, previousSetting)
            feeds.set(0, previousSource)
            store.update(previous)
            activity.finish()
        }
    }
}
