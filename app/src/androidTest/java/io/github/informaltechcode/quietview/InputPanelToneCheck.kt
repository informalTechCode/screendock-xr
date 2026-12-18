// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import android.content.Intent
import android.media.AudioTrack
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.Button
import android.widget.CompoundButton
import io.github.informaltechcode.quietview.audio.AudioPlayback
import java.util.concurrent.FutureTask

/** Exercises the actual controls and output track on an emulator with no capture inputs. */
internal fun ViewerInstrumentation.inputPanelToneLifecycle() {
    val activity = startActivitySync(Intent(targetContext, ViewerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    val audioField = ViewerActivity::class.java.getDeclaredField("audio").apply { isAccessible = true }
    val audio = audioField.get(activity) as AudioPlayback
    val toneTrack = audio.testTone.javaClass.getDeclaredField("track").apply { isAccessible = true }
    val preferences = activity.getPreferences(0)
    val previous = preferences.all["developer_tools"] as? Boolean
    fun <T> onUi(block: () -> T): T {
        val task = FutureTask(block)
        runOnMainSync(task)
        return task.get()
    }
    fun awaitState(message: String, condition: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + 15_000
        while (!onUi(condition)) {
            check(SystemClock.elapsedRealtime() < until) { message }
            SystemClock.sleep(40)
        }
    }
    fun find(view: View, label: String): Button? {
        if (view is Button && view.text.toString() == label) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i), label)?.let { return it }
        return null
    }
    fun tap(label: String) {
        awaitState("Missing action: $label") {
            WindowInspector.getGlobalWindowViews().asReversed()
                .filter { it.isShown }.firstNotNullOfOrNull { find(it, label) }?.performClick() == true
        }
        waitForIdleSync()
    }
    try {
        repeat(2) { attempt ->
            tap("Controls")
            tap("Application settings")
            onUi {
                val toggle = WindowInspector.getGlobalWindowViews().asReversed().filter { it.isShown }
                    .firstNotNullOf { find(it, "Developer tools") } as CompoundButton
                if (!toggle.isChecked) toggle.performClick()
                check(toggle.isChecked)
            }
            tap("Check input")
            awaitState("The input diagnostics window never received focus") {
                WindowInspector.getGlobalWindowViews().any { it.hasWindowFocus() && find(it, "Play test tone") != null }
            }
            onUi {
                val play = WindowInspector.getGlobalWindowViews().asReversed()
                    .firstNotNullOf { find(it, "Play test tone") }
                // Exercise both a requested focus lease and the default mixed output path.
                audio.mixWithOtherApps = attempt == 1
                check(audio.selected == null && play.performClick())
            }
            awaitState("The test tone did not start") {
                (toneTrack.get(audio.testTone) as? AudioTrack)?.playState == AudioTrack.PLAYSTATE_PLAYING
            }
            if (attempt == 1) {
                awaitState("Completed tone retained its track") { !audio.testTone.playing }
                check(onUi { audio.testTone.status.startsWith("Test tone sent") || audio.testTone.status == "Test tone finished" })
            }
            tap("Done")
            awaitState("Closing diagnostics retained tone or changed input selection") {
                !audio.testTone.playing && audio.testTone.status.isEmpty() && audio.selected == null
            }
        }
    } finally {
        onUi { activity.finish() }
        val editor = preferences.edit()
        if (previous == null) editor.remove("developer_tools") else editor.putBoolean("developer_tools", previous)
        editor.commit()
    }
}
