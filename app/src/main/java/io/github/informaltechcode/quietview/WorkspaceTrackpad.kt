// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import android.content.Context
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import androidx.core.view.isVisible
import io.github.informaltechcode.quietview.workspace.PanelGesture
import kotlin.math.hypot

internal class WorkspaceTrackpad(
    context: Context,
    controls: () -> Unit,
    exit: () -> Unit,
    toggleMove: () -> Unit,
    changeDepth: (Int) -> Unit,
    private val slide: (Float, Float) -> Unit,
    private val gesture: (PanelGesture) -> Unit,
    private val grab: (handleOnly: Boolean) -> Boolean,
    private val release: (Boolean) -> Unit,
) {
    private val style = ViewerStyle(context)
    private val status = style.label("", 14f, style.muted)
    private val pad = Pad(context)
    private val moveButton = style.action("Move screen", primary = true).apply { setOnClickListener { toggleMove() } }
    private val depthControls = style.row().apply {
        for ((label, direction) in listOf("Closer" to -1, "Farther" to 1)) {
            addView(style.action(label).apply { setOnClickListener { changeDepth(direction) } },
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
    }
    private var moveMode = false
    val view = style.column().apply {
        val gutter = style.dp(12)
        setPadding(gutter, gutter, gutter, gutter)
        setBackgroundColor(style.background)
        addView(style.label("Workspace trackpad", 19f, style.ink, true).apply { isAccessibilityHeading = true })
        addView(status)
        addView(pad, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply {
            topMargin = gutter
            bottomMargin = gutter
        })
        addView(depthControls)
        addView(moveButton, MATCH_PARENT, WRAP_CONTENT)
        addView(style.row().apply {
            addView(style.action("Controls").apply { setOnClickListener { controls() } }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(style.action("Exit workspace").apply { setOnClickListener { exit() } },
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = gutter })
        })
        visibility = View.GONE
    }

    fun show(active: Boolean, description: String, spatial: Boolean, canMove: Boolean, moving: Boolean) {
        if (active && status.text != description) status.text = description
        if (moving != moveMode) pad.cancel()
        moveMode = moving
        moveButton.isVisible = spatial
        moveButton.isEnabled = canMove
        moveButton.text = if (moving) "Done moving" else "Move screen"
        depthControls.isVisible = moving
        pad.describe(when {
            moving -> "Slide to move the selected screen. Lift to place it."
            spatial -> "Slide to point. Drag the top grip to move a screen or its lower corner to resize."
            else -> "Slide to point. Tap a screen for settings."
        })
        if (active == view.isVisible) return
        view.isVisible = active
        if (!active) pad.cancel()
    }

    private inner class Pad(context: Context) : LinearLayout(context) {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var lastX = 0f
        private var lastY = 0f
        private var downX = 0f
        private var downY = 0f
        private var down = false
        private var moved = false
        private var held = false
        private var grabbed = false
        private var freeStroke = false
        private var double = false
        private val hint = style.label("", 14f, style.muted).apply {
            gravity = Gravity.CENTER
            setPadding(style.dp(12), 0, style.dp(12), 0)
        }
        private val detector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean =
                view.isVisible && !moveMode && performClick()

            override fun onDoubleTap(e: MotionEvent): Boolean {
                double = true
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (!down || moved || double || moveMode) return
                held = true
                downX = lastX
                downY = lastY
                if (!grabbed) grabbed = grab(false)
            }
        })

        init {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            background = style.shape(style.surface, 14, style.outline)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
            isFocusable = true
            isClickable = true
            setOnLongClickListener { gesture(PanelGesture.LONG_PRESS); true }
            addView(hint)
        }

        fun describe(message: String) {
            if (hint.text == message) return
            hint.text = message
            contentDescription = "Workspace trackpad. $message"
        }

        override fun performClick(): Boolean {
            super.performClick()
            if (!moveMode) gesture(PanelGesture.TAP)
            return true
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    down = true
                    moved = false
                    held = false
                    double = false
                    lastX = event.x
                    lastY = event.y
                    downX = lastX
                    downY = lastY
                    grabbed = (moveMode || !freeStroke) && grab(true)
                    freeStroke = false
                }
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                    if (!down) return true
                    val wasMoving = moved
                    if (hypot(event.x - downX, event.y - downY) > slop) moved = true
                    if (moved && width > 0 && height > 0) {
                        val dx = event.x - if (wasMoving) lastX else downX
                        val dy = event.y - if (wasMoving) lastY else downY
                        if (dx != 0f || dy != 0f) slide(dx / width, dy / height)
                    }
                    lastX = event.x
                    lastY = event.y
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        down = false
                        if (grabbed) {
                            release(moved || moveMode)
                            freeStroke = moved && !held && !moveMode
                            grabbed = false
                        }
                        when {
                            moveMode -> Unit
                            held && !moved -> performLongClick()
                            double && !moved -> gesture(PanelGesture.DOUBLE_TAP)
                        }
                    }
                }
                MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                    cancel()
                    return true
                }
            }
            if (!moveMode) detector.onTouchEvent(event)
            return true
        }

        fun cancel() {
            val now = android.os.SystemClock.uptimeMillis()
            val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
            detector.onTouchEvent(cancel)
            cancel.recycle()
            val hadGrab = down && grabbed
            down = false
            grabbed = false
            freeStroke = false
            if (hadGrab) release(false)
        }
    }
}
