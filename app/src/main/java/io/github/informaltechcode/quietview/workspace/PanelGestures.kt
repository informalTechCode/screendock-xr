// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.workspace

import android.os.Build
import android.os.SystemClock
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat

enum class PanelGesture { TAP, DOUBLE_TAP, LONG_PRESS }

/** Position in fractions of the hosted panel's width and height, from its center, with Y up. */
data class PanelPoint(val x: Float, val y: Float) {
    companion object {
        val CENTER = PanelPoint(0f, 0f)

        internal fun fromTouch(x: Float, y: Float, width: Int, height: Int): PanelPoint {
            if (width <= 0 || height <= 0 || !x.isFinite() || !y.isFinite()) return CENTER
            return PanelPoint((x / width).coerceIn(0f, 1f) - .5f, .5f - (y / height).coerceIn(0f, 1f))
        }
    }
}

/** PanelEntity delivers a targeted pinch to its hosted Android view as a touch sequence. */
internal class PanelGestures(
    private val view: View,
    private val enabled: () -> Boolean,
    private val onBack: () -> Unit,
    private val action: (PanelGesture, PanelPoint) -> Unit,
) : View.OnTouchListener, View.OnAttachStateChangeListener {
    private val slop = ViewConfiguration.get(view.context).scaledTouchSlop.toFloat()
    private var downX = 0f
    private var downY = 0f
    private var downPoint = PanelPoint.CENTER
    private var clickPoint = PanelPoint.CENTER
    private var pressed = false
    private var pending = false
    private var unregisterBack: (() -> Unit)? = null
    private val enlargeAction: Int
    // A PanelEntity has its own window. Legacy Back keys can arrive here instead of at ViewerActivity.
    private val backKeys = View.OnUnhandledKeyEventListener { _, event ->
        if (event.keyCode != KeyEvent.KEYCODE_BACK) false else {
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) onBack()
            true
        }
    }
    private val detector = GestureDetector(view.context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            pending = false
            return performTouchClick(longPress = false)
        }

        override fun onLongPress(e: MotionEvent) {
            pending = false
            performTouchClick(longPress = true)
        }

        override fun onDoubleTapEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_UP && pending) {
                pending = false
                if (e.eventTime - e.downTime >= ViewConfiguration.getLongPressTimeout()) performTouchClick(longPress = true)
                else dispatch(PanelGesture.DOUBLE_TAP)
            }
            return true
        }
    })

    init {
        view.isFocusable = true
        view.setOnClickListener { dispatch(PanelGesture.TAP, clickPoint) }
        view.setOnLongClickListener { dispatch(PanelGesture.LONG_PRESS, clickPoint) }
        view.setOnTouchListener(this)
        view.addOnUnhandledKeyEventListener(backKeys)
        view.addOnAttachStateChangeListener(this)
        if (view.isAttachedToWindow) onViewAttachedToWindow(view)
        ViewCompat.replaceAccessibilityAction(view, AccessibilityActionCompat.ACTION_CLICK, "Display settings") { v, _ -> v.performClick() }
        ViewCompat.replaceAccessibilityAction(view, AccessibilityActionCompat.ACTION_LONG_CLICK, "Quick settings") { v, _ -> v.performLongClick() }
        enlargeAction = ViewCompat.addAccessibilityAction(view, "Enlarge or restore") { _, _ -> dispatch(PanelGesture.DOUBLE_TAP) }
    }

    private fun performTouchClick(longPress: Boolean): Boolean {
        clickPoint = downPoint
        try {
            return if (longPress) view.performLongClick() else view.performClick()
        } finally {
            // A keyboard or accessibility invocation has no pointer location.
            clickPoint = PanelPoint.CENTER
        }
    }

    private fun dispatch(gesture: PanelGesture, point: PanelPoint = PanelPoint.CENTER): Boolean {
        if (!enabled()) return false
        action(gesture, point)
        return true
    }

    override fun onTouch(v: View, event: MotionEvent): Boolean {
        if (!enabled()) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                downPoint = PanelPoint.fromTouch(downX, downY, view.width, view.height)
                pressed = true
                pending = true
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                if (!pressed) return true
                // GestureDetector delegates the second press of a double tap to the listener,
                // including a second press that becomes a drag.
                if (moved(event.x, event.y) || (0 until event.historySize).any {
                        moved(event.getHistoricalX(it), event.getHistoricalY(it))
                    }) {
                    cancel()
                    return true
                }
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_OUTSIDE -> {
                cancel()
                return true
            }
            else -> return true
        }
        detector.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP) pressed = false
        return true
    }

    private fun moved(x: Float, y: Float): Boolean {
        val dx = x - downX
        val dy = y - downY
        return dx * dx + dy * dy > slop * slop
    }

    override fun onViewAttachedToWindow(v: View) {
        if (Build.VERSION.SDK_INT >= 33) {
            val dispatcher = v.findOnBackInvokedDispatcher() ?: return
            val callback = OnBackInvokedCallback { onBack() }
            dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
            unregisterBack = { dispatcher.unregisterOnBackInvokedCallback(callback) }
        }
    }

    override fun onViewDetachedFromWindow(v: View) {
        cancel()
        unregisterBack?.invoke()
        unregisterBack = null
    }

    fun close() {
        onViewDetachedFromWindow(view)
        view.removeOnAttachStateChangeListener(this)
        view.removeOnUnhandledKeyEventListener(backKeys)
        view.setOnTouchListener(null)
        view.setOnClickListener(null)
        view.setOnLongClickListener(null)
        ViewCompat.removeAccessibilityAction(view, AccessibilityActionCompat.ACTION_CLICK.id)
        ViewCompat.removeAccessibilityAction(view, AccessibilityActionCompat.ACTION_LONG_CLICK.id)
        ViewCompat.removeAccessibilityAction(view, enlargeAction)
    }

    fun cancel() {
        if (!pressed && !pending) return
        pressed = false
        pending = false
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        detector.onTouchEvent(event)
        event.recycle()
    }
}
