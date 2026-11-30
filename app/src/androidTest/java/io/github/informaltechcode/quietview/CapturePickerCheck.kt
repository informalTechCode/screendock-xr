// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import android.view.ContextThemeWrapper
import android.view.View
import android.widget.RadioButton
import android.widget.TextView
import java.util.concurrent.FutureTask

internal fun ViewerInstrumentation.capturePickerTracksAttachedCards() {
    val checkView = FutureTask<Unit> {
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

        picker.update(listOf(first), otherUsb)
        check(rows().single().text == first.label)
        picker.update(emptyList(), noUsb)
        check(rows().isEmpty() && hint().visibility == View.VISIBLE && hint().text == noUsb)
        check(selections == listOf(second.key))
    }
    runOnMainSync(checkView)
    checkView.get()
}
