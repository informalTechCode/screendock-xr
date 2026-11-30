// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import kotlin.math.roundToInt

internal class ViewerStyle(val context: Context) {
    val background = Color.rgb(13, 17, 21)
    val panel = Color.rgb(22, 28, 33)
    val surface = Color.rgb(31, 38, 45)
    val outline = Color.rgb(54, 64, 73)
    val ink = Color.rgb(239, 243, 245)
    val muted = Color.rgb(167, 181, 191)
    val accent = context.getColor(R.color.viewer_accent)
    val onAccent = Color.rgb(18, 28, 31)
    private val faint = Color.rgb(125, 137, 146)
    private val selectedFill = ColorUtils.blendARGB(panel, accent, .16f)
    private val mediumFont = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()

    fun shape(fill: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }

    fun row() = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    fun label(text: String, size: Float, color: Int, medium: Boolean = false) = TextView(context).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        if (medium) typeface = mediumFont
    }

    fun section(text: String) = label(text, 11f, muted, true).apply {
        letterSpacing = .13f
        isAccessibilityHeading = true
    }

    private fun colors(text: Int, selected: Int = text) = ColorStateList(
        arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf(android.R.attr.state_selected), intArrayOf()),
        intArrayOf(faint, selected, text),
    )

    private fun feedback(fill: Int, radius: Int, stroke: Int? = null, selected: Boolean = false): Drawable {
        val states = StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled), shape(if (fill == Color.TRANSPARENT) fill else panel, radius))
            addState(intArrayOf(android.R.attr.state_focused), shape(selectedFill, radius, accent))
            if (selected) addState(intArrayOf(android.R.attr.state_selected), shape(selectedFill, radius, accent))
            addState(intArrayOf(), shape(fill, radius, stroke))
        }
        return RippleDrawable(ColorStateList.valueOf(0x28ffffff), states, shape(Color.WHITE, radius))
    }

    fun action(text: String, primary: Boolean = false): Button = Button(context).apply {
        this.text = text
        textSize = 14f
        typeface = mediumFont
        isAllCaps = false
        letterSpacing = .005f
        setMinWidth(dp(48))
        minimumWidth = dp(48)
        setMinHeight(dp(48))
        minimumHeight = dp(48)
        setPaddingRelative(dp(14), dp(8), dp(14), dp(8))
        stateListAnimator = null
        backgroundTintList = null
        val normal = if (primary) onAccent else ink
        val foreground = if (primary) ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf(android.R.attr.state_focused), intArrayOf()),
            intArrayOf(faint, ink, normal),
        ) else colors(normal)
        setTextColor(foreground)
        compoundDrawableTintList = foreground
        compoundDrawablePadding = dp(8)
        background = feedback(if (primary) accent else surface, 10, if (primary) null else outline)
    }

    fun tab(text: String) = action(text).apply {
        setTextColor(colors(muted, accent))
        compoundDrawableTintList = textColors
        background = feedback(surface, 9, selected = true)
        setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.qv_display, 0, 0, 0)
    }

    fun flatAction(text: String, icon: Int, endIcon: Int = 0) = action(text).apply {
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        setPaddingRelative(dp(12), dp(8), dp(12), dp(8))
        background = feedback(Color.TRANSPARENT, 9)
        setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, endIcon, 0)
        compoundDrawableTintList = colors(muted)
        compoundDrawablePadding = dp(12)
    }
}
