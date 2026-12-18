// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.InsetDrawable
import android.text.Spannable
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.TypefaceSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.content.edit

internal class ViewerControls(private val context: Context, private var preview: View, private val dialogs: ViewerDialogs) {
    private val style = ViewerStyle(context)
    private fun dp(value: Int) = style.dp(value)
    private val gutter = dp(18)
    val root = FrameLayout(context).apply { setBackgroundColor(Color.BLACK) }

    private val hints = context.getSharedPreferences("viewer_hints", Context.MODE_PRIVATE)
    private val previewHint = style.label(context.getString(R.string.preview_controls_hint), 14f, style.ink, true).apply {
        background = style.shape(style.panel, 12, style.outline)
        setPadding(dp(14), dp(8), dp(14), dp(8))
        gravity = Gravity.CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO // The preview already announces this action.
        visibility = View.GONE
    }
    private val idle = ScrollView(context)
    private val idleTitle = style.label("", 25f, style.ink, true)
    private val idleMessage = style.label("", 15f, style.muted)
    private var idleTarget: Button? = null
    private val idleAction = style.action("", true).apply {
        visibility = View.GONE
        setOnClickListener { idleTarget?.takeIf { it.isEnabled }?.performClick() }
    }
    private val reveal = style.action("Controls").apply { icon(R.drawable.qv_controls) }
    private val controls = style.column()
    private val topWorkspace = group().apply { visibility = View.GONE }
    private val workspaceActions = group()
    private val tabs = style.row()
    private val tabScroller = HorizontalScrollView(context)
    private var dialog: AlertDialog? = null
    private var prior = emptyList<Int>()
    private var priorSelected = -1

    val add = style.flatAction("Add display", R.drawable.qv_plus).apply {
        setPaddingRelative(dp(8), dp(4), dp(4), dp(4))
        compoundDrawablePadding = dp(4)
    }
    val connect = style.action("Select input", true).apply { icon(R.drawable.qv_input) }
    val stop = style.action("Stop").apply { icon(R.drawable.qv_stop) }
    val modes = menuAction(context.getString(R.string.capture_format_resolution), R.drawable.qv_modes)
    val layout = menuAction(context.getString(R.string.display_settings), R.drawable.qv_settings)
    val audio = menuAction("Audio source · Display 1", R.drawable.qv_audio)
    val tile = menuAction("Tile feeds", R.drawable.qv_tiles, opensPanel = false)
    val workspace = menuAction("Open external workspace", R.drawable.qv_workspace)
    val settings = menuAction(context.getString(R.string.settings), R.drawable.qv_settings)
    val setups = menuAction("Setups", R.drawable.qv_settings)
    val viewerLaunchers = style.column()
    val enlarge = menuAction("Enlarge", R.drawable.qv_display, opensPanel = false)
    val status = style.label("", 14f, style.muted)

    init {
        attachPreview()
        root.addView(previewHint, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            setMargins(gutter, 0, gutter, gutter)
        })
        reveal.setOnClickListener { showMenu() }
        buildIdleScreen()
        buildControls()
    }

    private fun attachPreview() {
        preview.contentDescription = "Video preview. Tap to open controls."
        preview.setOnClickListener { showMenu() }
        root.addView(preview, 0, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    fun replacePreview(next: View) {
        val hadFocus = preview.hasFocus()
        next.visibility = preview.visibility
        root.removeView(preview)
        preview = next
        attachPreview()
        if (hadFocus) preview.requestFocus()
    }

    private fun buildIdleScreen() {
        val hero = style.column().apply {
            gravity = Gravity.CENTER
            setPadding(gutter, dp(12), gutter, dp(12))
            setOnClickListener { showMenu() }
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val illustration = ImageView(context).apply {
            setImageResource(R.drawable.qv_idle)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        hero.addView(illustration, LinearLayout.LayoutParams(dp(232), dp(112)))
        val brand = style.section(context.getString(R.string.app_name)).apply {
            setAllCaps(true)
            setTextColor(style.accent)
            isAccessibilityHeading = false
        }
        hero.addView(brand, spaced(WRAP_CONTENT, 18))
        hero.addView(idleTitle.apply {
            gravity = Gravity.CENTER
            isAccessibilityHeading = true
        }, spaced(MATCH_PARENT, 4))
        hero.addView(idleMessage.apply { gravity = Gravity.CENTER }, spaced(MATCH_PARENT, 5))
        hero.addView(idleAction, spaced(WRAP_CONTENT, 16))
        hero.addView(reveal, spaced(WRAP_CONTENT, 8))
        idle.apply {
            setBackgroundColor(style.background)
            isFillViewport = true
            addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
                illustration.visibility = if (bottom - top >= dp(360)) View.VISIBLE else View.GONE
            }
            addView(hero, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        root.addView(idle, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    private fun buildControls() {
        controls.setPadding(gutter, 0, gutter, dp(18))
        controls.addView(topWorkspace, spaced(MATCH_PARENT, 0).apply { bottomMargin = dp(12) })
        controls.addView(style.row().apply {
            addView(style.section("DISPLAYS"), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(add)
        })
        tabScroller.apply {
            isFillViewport = false
            addView(tabs, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        controls.addView(tabScroller)
        val capture = style.column().apply {
            setPadding(dp(14), dp(13), dp(14), dp(14))
            background = style.shape(style.surface, 12, style.outline)
            addView(style.label("Capture input", 16f, style.ink, true).apply { isAccessibilityHeading = true })
            addView(status, spaced(MATCH_PARENT, 3))
            addView(style.row().apply {
                connect.gravity = Gravity.START or Gravity.CENTER_VERTICAL
                addView(connect, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(stop, spaced(WRAP_CONTENT, 0).apply { marginStart = dp(8) })
            }, spaced(MATCH_PARENT, 12))
        }
        controls.addView(capture, spaced(MATCH_PARENT, 12))
        controls.addView(style.section("PICTURE"), spaced(MATCH_PARENT, 18))
        controls.addView(group().apply {
            addView(modes)
            addView(layout)
            addView(enlarge)
        }, spaced(MATCH_PARENT, 7))
        controls.addView(style.section("WORKSPACE"), spaced(MATCH_PARENT, 18))
        controls.addView(workspaceActions.apply {
            addView(audio)
            addView(tile)
            addView(workspace)
            addView(viewerLaunchers)
            addView(setups)
        }, spaced(MATCH_PARENT, 7))
        controls.addView(group().apply { addView(settings) }, spaced(MATCH_PARENT, 12))
    }

    private fun menuAction(text: String, icon: Int, opensPanel: Boolean = true) =
        style.flatAction(text, icon, if (opensPanel) R.drawable.qv_next else 0)

    fun addViewerLauncher(label: String, launch: () -> Unit) {
        viewerLaunchers.addView(menuAction(label, R.drawable.qv_workspace).apply {
            setOnClickListener { closeMenu(); launch() }
        })
    }

    private fun group() = style.column().apply {
        background = style.shape(style.surface, 12)
        clipToOutline = true
        val rule = style.shape(style.outline, 0).apply { setSize(1, dp(1)) }
        dividerDrawable = InsetDrawable(rule, dp(12), 0, dp(12), 0)
        showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
    }

    fun output(audioSource: String, audioStatus: String, workspaceAction: String, workspaceStatus: String, workspaceFirst: Boolean) {
        describe(audio, audioSource, audioStatus)
        describe(workspace, workspaceAction, workspaceStatus)
        val destination = if (workspaceFirst) topWorkspace else workspaceActions
        if (workspace.parent !== destination) {
            val hadFocus = workspace.hasFocus()
            (workspace.parent as ViewGroup).removeView(workspace)
            topWorkspace.visibility = if (workspaceFirst) View.VISIBLE else View.GONE
            destination.addView(workspace, if (workspaceFirst) 0 else workspaceActions.indexOfChild(viewerLaunchers))
            if (hadFocus) workspace.requestFocus()
        }
    }

    private fun describe(button: Button, title: String, detail: String) {
        val text = if (detail.isBlank()) title else "$title\n$detail"
        if (button.text.toString() == text) return
        button.text = SpannableString(text).apply {
            if (length > title.length) {
                val start = title.length + 1
                val flag = Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                setSpan(RelativeSizeSpan(.92f), start, length, flag)
                setSpan(ForegroundColorSpan(style.muted), start, length, flag)
                setSpan(TypefaceSpan(Typeface.DEFAULT), start, length, flag)
            }
        }
        button.setPaddingRelative(dp(12), dp(12), dp(12), dp(12))
    }

    private fun spaced(width: Int, top: Int) =
        LinearLayout.LayoutParams(width, WRAP_CONTENT).apply { topMargin = dp(top) }

    private fun Button.icon(res: Int) = setCompoundDrawablesRelativeWithIntrinsicBounds(res, 0, 0, 0)

    fun showMenu() {
        if (dialog?.isShowing == true) return
        closeMenu()
        val next = dialogs.panel("Controls", controls)
        next.setOnDismissListener {
            if (dialog === next) {
                (controls.parent as? ViewGroup)?.removeView(controls)
                dialog = null
            }
        }
        dialog = next
        revealSelectedTab()
    }

    fun closeMenu() {
        val previous = dialog ?: return
        dialog = null
        previous.dismiss()
        (controls.parent as? ViewGroup)?.removeView(controls)
    }

    fun updateLivePreview(live: Boolean) {
        preview.isFocusable = live
        preview.importantForAccessibility = if (live) View.IMPORTANT_FOR_ACCESSIBILITY_YES else View.IMPORTANT_FOR_ACCESSIBILITY_NO
        if (!live || !root.hasWindowFocus()) {
            previewHint.visibility = View.GONE
        } else if (!hints.getBoolean("seen_preview_controls", false)) {
            hints.edit { putBoolean("seen_preview_controls", true) }
            previewHint.visibility = View.VISIBLE
            val accessibility = context.getSystemService(AccessibilityManager::class.java)
            val duration = accessibility?.getRecommendedTimeoutMillis(5_000, AccessibilityManager.FLAG_CONTENT_TEXT) ?: 5_000
            previewHint.postDelayed({ previewHint.visibility = View.GONE }, duration.toLong())
        }
    }

    fun showIdle(show: Boolean, title: String, message: String, action: Button?) {
        idle.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            if (idleTitle.text != title) idleTitle.text = title
            if (idleMessage.text != message) idleMessage.text = message
            if (idleTarget !== action) {
                idleTarget = action
                idleAction.visibility = if (action == null) View.GONE else View.VISIBLE
                if (action != null) {
                    idleAction.text = action.text
                    idleAction.icon(if (action === add) R.drawable.qv_plus else R.drawable.qv_input)
                }
            }
        }
    }

    private var priorLabels = emptyList<String>()
    fun screens(slots: List<Int>, selected: Int, labels: List<String>, pick: (Int) -> Unit) {
        if (slots == prior && selected == priorSelected && labels == priorLabels) return
        if (slots != prior || labels != priorLabels) {
            tabs.removeAllViews()
            for ((index, slot) in slots.withIndex()) {
                val choice = style.tab(labels[index].ifBlank { "Display ${slot + 1}" }).apply {
                    setOnClickListener { pick(slot) }
                }
                tabs.addView(choice, spaced(WRAP_CONTENT, 0).apply { marginEnd = dp(6) })
            }
        }
        prior = slots
        priorLabels = labels
        priorSelected = selected
        for (index in slots.indices) tabs.getChildAt(index).isSelected = slots[index] == selected
        tabScroller.visibility = if (slots.isEmpty()) View.GONE else View.VISIBLE
        if (dialog?.isShowing == true) revealSelectedTab()
    }

    private fun revealSelectedTab() {
        val choice = tabs.getChildAt(prior.indexOf(priorSelected)) ?: return
        tabScroller.post {
            if (choice.parent === tabs) {
                val rect = Rect(0, 0, choice.width, choice.height)
                tabScroller.offsetDescendantRectToMyCoords(choice, rect)
                val x = if (rect.left < tabScroller.scrollX) rect.left else maxOf(tabScroller.scrollX, rect.right - tabScroller.width)
                tabScroller.scrollTo(x, 0)
            }
        }
    }
}
