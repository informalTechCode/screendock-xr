// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import android.content.Context
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.TextView

/** Rows are bound to a connection, so an incoming or departing card cannot shift a click to another card. */
internal class CapturePicker(context: Context, private val choose: (String) -> Unit) : LinearLayout(context) {
    data class Choice(val key: String, val label: String, val selected: Boolean, val available: Boolean = true)

    private val hint = TextView(context).apply { accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
    private var previous = emptyList<Choice>()

    init {
        orientation = VERTICAL
        val inset = (16 * resources.displayMetrics.density).toInt()
        setPadding(inset, inset, inset, inset)
        addView(hint)
    }

    fun update(choices: List<Choice>, emptyMessage: String) {
        hint.visibility = if (choices.isEmpty()) VISIBLE else GONE
        if (hint.text != emptyMessage) hint.text = emptyMessage
        if (choices == previous) return
        previous = choices
        removeViews(1, childCount - 1)
        for (choice in choices) {
            addView(RadioButton(context).apply {
                text = choice.label
                isChecked = choice.selected
                isEnabled = choice.available
                setOnClickListener { choose(choice.key) }
            })
        }
    }
}
