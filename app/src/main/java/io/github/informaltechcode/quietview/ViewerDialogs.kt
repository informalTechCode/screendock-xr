// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnDetach

internal class ViewerDialogs(
    private val context: Context,
    private val inFullSpace: () -> Boolean = { false },
    private val workspaceBack: OnBackPressedCallback? = null,
    private val isQuickSettings: () -> Boolean = { false },
    private val onQuickSettingsMeasured: (Int, Int) -> Unit = { _, _ -> },
    private val onPanelsClosed: () -> Unit = {},
) {
    private val style = ViewerStyle(context)
    private var current: AlertDialog? = null
    private val windows = mutableSetOf<Window>()
    var allowScreenRecording = false
        set(value) {
            field = value
            windows.forEach { it.setScreenRecordingAllowed(value) }
        }

    fun dismissCurrent() {
        current?.dismiss()
    }

    private fun Button.sizeForQuickSettings(labelSp: Float = 24f) {
        textSize = labelSp
        minHeight = style.dp(72)
        minimumHeight = style.dp(72)
    }

    fun action(parent: LinearLayout, title: String, click: () -> Unit) = style.action(title).also { button ->
        if (isQuickSettings()) button.sizeForQuickSettings()
        parent.addView(button, MATCH_PARENT, WRAP_CONTENT)
        button.setOnClickListener { click() }
    }

    fun name(title: String, initial: String, save: (String) -> Unit) {
        val content = body()
        val field = android.widget.EditText(context).apply {
            setSingleLine()
            hint = "Name"
            filters = arrayOf(android.text.InputFilter.LengthFilter(60))
            setText(initial)
            selectAll()
        }
        content.addView(field)
        lateinit var dialog: AlertDialog
        action(content, "Save") {
            val name = io.github.informaltechcode.quietview.setups.cleanName(field.text.toString())
            if (name.isEmpty()) field.error = "Enter a name"
            else { dialog.dismiss(); save(name) }
        }
        dialog = panel(title, content, "Cancel")
    }

    fun panel(title: String, content: View, closeLabel: String = "Done", onDone: (() -> Unit)? = null,
        onBack: (() -> Unit)? = onDone): AlertDialog {
        val quick = isQuickSettings()
        val close = style.action(closeLabel).apply { if (quick) sizeForQuickSettings(22f) }
        val brand = style.row().apply {
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_viewer)
                background = style.shape(style.surface, 4)
                clipToOutline = true
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, style.dp(20), style.dp(20))
            addView(style.label(context.getString(R.string.app_name), if (quick) 16f else 12f, style.muted, true),
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = style.dp(7) })
        }
        val header = style.row().apply {
            setPadding(style.dp(20), style.dp(16), style.dp(16), style.dp(13))
            addView(style.column().apply {
                addView(brand)
                addView(style.label(title, if (quick) 30f else 23f, style.ink, true).apply { isAccessibilityHeading = true },
                    LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = style.dp(4) })
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(close, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = style.dp(8) })
        }
        val divider = View(context).apply { setBackgroundColor(style.outline) }
        val shell = style.column().apply {
            background = style.shape(style.panel, 20, style.outline)
            clipToOutline = true
            setPadding(style.dp(1), style.dp(1), style.dp(1), style.dp(1))
            if (quick) {
                // Let the title and close button scroll with the actions on a short XR host.
                val top = style.column().apply {
                    addView(header)
                    addView(divider, MATCH_PARENT, style.dp(1))
                }
                if (content is ListView) {
                    content.addHeaderView(top, null, false)
                    addView(content, MATCH_PARENT, WRAP_CONTENT)
                } else {
                    top.addView(content)
                    addView(ScrollView(context).apply { addView(top) }, MATCH_PARENT, WRAP_CONTENT)
                }
            } else {
                addView(header)
                addView(divider, MATCH_PARENT, style.dp(1))
                val scrollingBody = if (content is ListView) content else ScrollView(context).apply { addView(content) }
                addView(scrollingBody, MATCH_PARENT, WRAP_CONTENT)
            }
        }
        val dialog = AlertDialog.Builder(context).setView(shell).create()
        close.setOnClickListener {
            dialog.dismiss()
            onDone?.invoke()
        }
        val window = requireNotNull(dialog.window)
        window.setScreenRecordingAllowed(allowScreenRecording)
        window.setBackgroundDrawable(InsetDrawable(ColorDrawable(Color.TRANSPARENT), 0, style.dp(10), 0, style.dp(10)))
        window.setDimAmount(.62f)
        window.setTitle(title)
        // A viewer can move between a phone, split-screen and a resizable XR window
        // without recreating the activity. Size against its current usable bounds.
        val host = (context as? Activity)?.window?.decorView
        fun reportQuickSize() {
            if (quick && current === dialog && dialog.isShowing && isQuickSettings() && shell.width > 0 && shell.height > 0) {
                onQuickSettingsMeasured(shell.width, shell.height)
            }
        }
        if (quick) shell.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> reportQuickSize() }
        fun sizeWindow() {
            val bars = host?.let(ViewCompat::getRootWindowInsets)
                ?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val width = (host?.width?.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels) -
                (bars?.left ?: 0) - (bars?.right ?: 0) - style.dp(24)
            val maxWidth = style.dp(when {
                quick -> 480
                inFullSpace() -> 720
                else -> 500
            })
            window.setLayout(width.coerceIn(1, maxWidth), WRAP_CONTENT)
            if (quick) shell.post { reportQuickSize() }
        }
        val resize = View.OnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) sizeWindow()
        }
        host?.addOnLayoutChangeListener(resize)
        shell.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) {
                windows.remove(window)
                host?.removeOnLayoutChangeListener(resize)
                if (current === dialog) {
                    current = null
                    // A picker dismisses itself before opening the selected control.
                    host?.post { if (current == null) onPanelsClosed() }
                }
            }
        })
        dialog.show()
        windows.add(window)
        current = dialog
        bindBack(dialog, shell, onBack)
        sizeWindow()
        return dialog
    }

    private fun bindBack(dialog: AlertDialog, shell: View, onBack: (() -> Unit)?) {
        if (workspaceBack?.isEnabled != true && onBack == null) return
        fun goBack() {
            dialog.dismiss()
            if (workspaceBack?.isEnabled == true) workspaceBack.handleOnBackPressed()
            else onBack?.invoke()
        }
        dialog.setOnKeyListener { _, key, event ->
            if (key != KeyEvent.KEYCODE_BACK) false else {
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) goBack()
                true
            }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            val dispatcher = dialog.onBackInvokedDispatcher
            val callback = OnBackInvokedCallback { goBack() }
            dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
            shell.doOnDetach { dispatcher.unregisterOnBackInvokedCallback(callback) }
        }
    }

    fun body() = style.column().apply {
        setPadding(style.dp(16), style.dp(14), style.dp(16), style.dp(16))
    }

    fun section(parent: LinearLayout, title: String) {
        parent.addView(style.section(title.uppercase(java.util.Locale.ROOT)), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            if (parent.childCount > 0) topMargin = style.dp(18)
            bottomMargin = style.dp(7)
        })
    }

    fun note(parent: LinearLayout, message: String): TextView =
        style.label(message, if (isQuickSettings()) 22f else 14f, style.muted).apply {
            setLineSpacing(style.dp(2).toFloat(), 1f)
            setPadding(0, style.dp(6), 0, style.dp(6))
            parent.addView(this)
        }

    fun help(returnToSettings: () -> Unit) {
        val content = body()
        section(content, context.getString(R.string.help_viewing_title))
        note(content, context.getString(R.string.help_viewing))
        note(content, context.getString(R.string.help_audio_mix))
        section(content, context.getString(R.string.help_shortcuts_title))
        for (text in listOf(R.string.help_tap, R.string.help_hold, R.string.help_double_tap,
            R.string.help_move, R.string.help_back)) {
            note(content, context.getString(text))
        }
        section(content, context.getString(R.string.help_trackpad_title))
        note(content, context.getString(R.string.help_trackpad))
        note(content, context.getString(R.string.help_trackpad_shortcuts))
        note(content, context.getString(R.string.help_glasses_display))
        panel(context.getString(R.string.help), content, context.getString(R.string.back_to_settings), returnToSettings)
    }

    fun group(parent: LinearLayout) = style.column().apply {
        background = style.shape(style.surface, 12)
        clipToOutline = true
        parent.addView(this, MATCH_PARENT, WRAP_CONTENT)
    }

    fun metric(parent: LinearLayout, name: String, value: String) {
        if (parent.childCount > 0) {
            parent.addView(View(context).apply { setBackgroundColor(style.outline) },
                LinearLayout.LayoutParams(MATCH_PARENT, style.dp(1)).apply {
                    marginStart = style.dp(12)
                    marginEnd = style.dp(12)
                })
        }
        parent.addView(style.row().apply {
            setPadding(style.dp(12), style.dp(9), style.dp(12), style.dp(9))
            addView(style.label(name, 14f, style.muted), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(style.label(value, 14f, style.ink, true).apply { gravity = Gravity.END },
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = style.dp(8) })
        }, MATCH_PARENT, WRAP_CONTENT)
    }

    fun toggle(parent: LinearLayout, title: String, checked: Boolean, change: (Boolean) -> Unit) {
        parent.addView(Switch(context).apply {
            text = title
            textSize = 15f
            setTextColor(style.ink)
            gravity = Gravity.CENTER_VERTICAL
            minHeight = style.dp(52)
            setPadding(style.dp(12), style.dp(8), style.dp(12), style.dp(8))
            switchPadding = style.dp(10)
            isChecked = checked
            setOnCheckedChangeListener { _, value -> change(value) }
        }, MATCH_PARENT, WRAP_CONTENT)
    }

    fun stepper(parent: LinearLayout, title: String, less: String, more: String, step: (Int) -> Unit) {
        val row = style.row()
        parent.addView(style.label(title, 14f, style.ink, true),
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = style.dp(5) })
        listOf(less to -1, more to 1).forEach { (text, delta) ->
            row.addView(style.action(text).apply {
                contentDescription = "$title $text"
                setOnClickListener { step(delta) }
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                if (delta > 0) marginStart = style.dp(6)
            })
        }
        parent.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = style.dp(12) })
    }

    fun picker(title: String, choices: List<String>, selected: Int? = null, footer: View? = null,
        choose: (Int) -> Unit): AlertDialog {
        val quick = isQuickSettings()
        lateinit var dialog: AlertDialog
        fun select(index: Int) {
            dialog.dismiss()
            choose(index)
        }
        val list = ListView(context).apply {
            if (quick) {
                setPadding(0, 0, 0, style.dp(8))
            } else setPadding(style.dp(12), style.dp(6), style.dp(12), style.dp(10))
            itemsCanFocus = quick || footer != null
            clipToPadding = false
            divider = ColorDrawable(style.outline)
            dividerHeight = style.dp(1)
            if (footer != null) addFooterView(footer, null, false)
            adapter = object : BaseAdapter() {
                override fun getCount() = choices.size
                override fun getItem(position: Int) = choices[position]
                override fun getItemId(position: Int) = position.toLong()
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val button = convertView as? Button ?: if (selected == null) {
                        style.flatAction("", 0, R.drawable.qv_next)
                    } else {
                        RadioButton(context).apply {
                            minHeight = style.dp(50)
                            textSize = 15f
                            setTextColor(style.ink)
                            setPaddingRelative(style.dp(8), style.dp(8), style.dp(12), style.dp(8))
                        }
                    }
                    button.text = getItem(position)
                    if (quick) {
                        button.sizeForQuickSettings()
                        button.setPaddingRelative(style.dp(20), style.dp(10), style.dp(20), style.dp(10))
                    }
                    if (button is RadioButton) button.isChecked = position == selected
                    button.setOnClickListener { select(position) }
                    button.isFocusable = false
                    return button
                }
            }
            setOnItemClickListener { _, _, position, _ ->
                val index = position - headerViewsCount
                if (index in choices.indices) select(index)
            }
            if (!quick && selected != null && selected in choices.indices) setSelection(selected)
        }
        dialog = panel(title, list, "Cancel")
        return dialog
    }

    fun brightness(initial: Int, change: (Int) -> Unit) {
        val content = body()
        brightnessSlider(content, "Picture brightness", initial, change)
        panel("Picture brightness", content)
    }

    fun brightnessSlider(content: LinearLayout, title: String, initial: Int, change: (Int) -> Unit) {
        val slider = percentageSlider(content, title, initial, minimum = 10, showTitle = false, change = change)
        action(content, "Reset to 100%") { slider.progress = 100 }
    }

    fun percentageSlider(
        content: LinearLayout, title: String, initial: Int, minimum: Int = 0, showTitle: Boolean = true,
        large: Boolean = false, change: (Int) -> Unit,
    ): SeekBar {
        val quick = isQuickSettings()
        fun valueText(value: Int) = if (showTitle) "$title · $value%" else "$value%"
        val label = TextView(context).apply {
            if (quick) {
                textSize = 24f
                setTextColor(style.ink)
            } else if (large) {
                textSize = 16f
                setTextColor(style.ink)
            }
        }
        content.addView(label)
        val slider = SeekBar(context).apply {
            contentDescription = title
            min = minimum
            max = 100
            progress = initial
            if (large) enlargeSlider()
        }
        label.text = valueText(slider.progress)
        content.addView(slider, MATCH_PARENT, when {
            large -> style.dp(88)
            quick -> style.dp(72)
            else -> WRAP_CONTENT
        })
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) = Unit
            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                label.text = valueText(value)
                change(value)
            }
        })
        return slider
    }

    private fun SeekBar.enlargeSlider() {
        val activeTint = ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()), intArrayOf(style.muted, style.accent),
        )
        progressDrawable = LayerDrawable(arrayOf(
            style.shape(style.outline, 5),
            ClipDrawable(style.shape(style.accent, 5), Gravity.START, ClipDrawable.HORIZONTAL),
        )).apply {
            setId(0, android.R.id.background)
            setId(1, android.R.id.progress)
            for (layer in 0..1) {
                setLayerHeight(layer, style.dp(10))
                setLayerGravity(layer, Gravity.FILL_HORIZONTAL or Gravity.CENTER_VERTICAL)
            }
        }
        progressTintList = activeTint
        thumb = style.shape(style.accent, 16).apply { setSize(style.dp(32), style.dp(32)) }
        thumbTintList = activeTint
    }

    fun message(title: String, message: String, continueAction: (() -> Unit)? = null) {
        if (continueAction == null) {
            val body = body()
            note(body, message)
            panel(title, body)
            return
        }
        confirm(title, message, "Continue", continueAction)
    }

    fun confirm(title: String, message: String, action: String, onConfirm: () -> Unit): AlertDialog {
        val body = body()
        note(body, message)
        val proceed = style.action(action, true)
        body.addView(proceed, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = style.dp(10) })
        val dialog = panel(title, body, "Cancel")
        proceed.setOnClickListener { dialog.dismiss(); onConfirm() }
        return dialog
    }
}
