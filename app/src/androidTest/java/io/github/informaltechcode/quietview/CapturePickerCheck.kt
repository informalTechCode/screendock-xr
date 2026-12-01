// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import android.app.AlertDialog
import android.content.Intent
import android.hardware.usb.UsbManager
import android.os.Build
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.RadioButton
import android.widget.TextView
import io.github.informaltechcode.quietview.capture.InputController
import io.github.informaltechcode.quietview.geometry.INPUT_LIMIT
import io.github.informaltechcode.quietview.geometry.LayoutStore

internal fun ViewerInstrumentation.capturePickerTracksAttachedCards() {
    mainCall {
        val selections = mutableListOf<String>()
        val picker = CapturePicker(ContextThemeWrapper(targetContext, R.style.ScreenDockXrTheme)) { selections.add(it) }
        val noUsb = "Android lists no USB devices. Waiting for a capture card."
        val otherUsb = "Android sees USB devices. Waiting for a USB video input."
        fun rows() = (0 until picker.childCount).map(picker::getChildAt).filterIsInstance<RadioButton>()
        fun hint() = (0 until picker.childCount).map(picker::getChildAt)
            .filterIsInstance<TextView>().single { it !is RadioButton }

        picker.update(emptyList(), noUsb)
        check(rows().isEmpty() && hint().visibility == View.VISIBLE && hint().text == noUsb)
        picker.update(emptyList(), otherUsb)
        check(hint().visibility == View.VISIBLE && hint().text == otherUsb)

        val first = CapturePicker.Choice("port/7", "USB 1 · Video", false)
        val second = CapturePicker.Choice("port/9", "USB 2 · Video", true)
        picker.update(listOf(first), otherUsb)
        check(rows().single().text == first.label && hint().visibility == View.GONE)
        picker.update(listOf(first, second), otherUsb)
        check(rows().map { it.text.toString() } == listOf(first.label, second.label))

        picker.update(listOf(second, first), otherUsb)
        check(rows().map { it.text.toString() } == listOf(second.label, first.label))
        check(rows().map { it.isChecked } == listOf(true, false))
        check(selections.isEmpty())
        check(rows().first().performClick())
        check(selections == listOf(second.key))

        val busy = first.copy(label = "USB 1 · Video · In use by Display 2", available = false)
        val occupied = "Stop this card on its current display."
        picker.update(listOf(busy), occupied)
        check(rows().single().let { !it.isEnabled && it.text == busy.label })
        check(hint().visibility == View.VISIBLE && hint().text == occupied)
        picker.update(listOf(busy, second), occupied)
        check(rows().map { it.isEnabled } == listOf(false, true) && hint().visibility == View.GONE)

        picker.update(listOf(first), otherUsb)
        check(rows().single().text == first.label)
        picker.update(emptyList(), noUsb)
        check(rows().isEmpty() && hint().visibility == View.VISIBLE && hint().text == noUsb)
        check(selections == listOf(second.key))
    }
    if (Build.HARDWARE in setOf("ranchu", "goldfish")) emptyDisplayActions()
}

private fun ViewerInstrumentation.emptyDisplayActions() {
    val activity = startActivitySync(Intent(targetContext, ViewerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    try {
        mainCall {
            val inputs = field(activity, "inputs") as InputController
            if (inputs.devices.isNotEmpty()) return@mainCall
            val chrome = field(activity, "chrome") as ViewerControls
            val store = field(activity, "layout") as LayoutStore
            val visible = store.visible
            val original = (0 until INPUT_LIMIT).map(store::get)
            val host = inputs.hostAvailable
            val hostField = InputController::class.java.getDeclaredField("hostAvailable").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val redraw = field(inputs, "changed") as () -> Unit
            fun action(label: String) = find(chrome.root, label)?.takeIf { it.isShown }
            try {
                // Exercise both reported host capabilities without opening a physical USB device.
                hostField.setBoolean(inputs, false)
                redraw()
                check(action("Select input") == null && !chrome.connect.isEnabled && action("Controls") != null)
                if (activity.getSystemService(UsbManager::class.java) == null) return@mainCall
                hostField.setBoolean(inputs, true)
                store.replace(emptyList())
                redraw()
                check(checkNotNull(action("Add display")).performClick())
                check(store.visible.single().slot == 0)
                check(checkNotNull(action("Select input")).performClick())
                val picker = checkNotNull(field(activity, "captureDialog") as? AlertDialog)
                check(picker.isShowing && field(chrome, "dialog") == null)
                check(checkNotNull(find(checkNotNull(picker.window).decorView, "Cancel")).performClick())
                check(!picker.isShowing && action("Select input") != null)
            } finally {
                hostField.setBoolean(inputs, host)
                store.replace(visible)
                store.update(original)
            }
        }
    } finally {
        runOnMainSync { activity.finish() }
    }
}
