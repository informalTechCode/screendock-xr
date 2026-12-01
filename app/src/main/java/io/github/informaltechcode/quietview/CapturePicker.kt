// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import android.content.Context
import android.widget.LinearLayout
import android.widget.RadioButton

/** Rows are bound to a connection, so an incoming or departing card cannot shift a click to another card. */
internal class CapturePicker(context: Context, private val choose: (String) -> Unit) : LinearLayout(context) {
    data class Choice(val key: String, val label: String, val selected: Boolean, val available: Boolean = true)

    private val style = ViewerStyle(context)
    private val hint = style.label("", 15f, style.muted).apply { accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
    private var previous = emptyList<Choice>()

    init {
        orientation = VERTICAL
        val inset = style.dp(16)
        setPadding(inset, inset, inset, inset)
        addView(hint)
    }

    fun update(choices: List<Choice>, unavailableMessage: String) {
        hint.visibility = if (choices.none { it.available }) VISIBLE else GONE
        if (hint.text != unavailableMessage) hint.text = unavailableMessage
        if (choices == previous) return
        previous = choices
        removeViews(1, childCount - 1)
        for (choice in choices) {
            addView(RadioButton(context).apply {
                text = choice.label
                minHeight = style.dp(48)
                isChecked = choice.selected
                isEnabled = choice.available
                setOnClickListener { choose(choice.key) }
            })
        }
    }
}
