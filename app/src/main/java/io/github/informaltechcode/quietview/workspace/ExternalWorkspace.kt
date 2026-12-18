// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.workspace

import android.app.KeyguardManager
import android.app.Presentation
import android.content.Context
import android.hardware.display.DisplayManager
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.Display
import android.view.WindowManager
import io.github.informaltechcode.quietview.render.CameraView
import io.github.informaltechcode.quietview.render.FrameAccess
import io.github.informaltechcode.quietview.render.RenderScene
import io.github.informaltechcode.quietview.render.SceneView
import io.github.informaltechcode.quietview.render.ScenePointer
import io.github.informaltechcode.quietview.setScreenRecordingAllowed
import io.github.informaltechcode.quietview.tracking.AuraInputControl
import io.github.informaltechcode.quietview.tracking.GlassesDisplayMode
import io.github.informaltechcode.quietview.tracking.GlassesTracking
import java.io.IOException

class ExternalWorkspace(
    private val context: Context,
    private val frames: FrameAccess,
    private val tracker: GlassesTracking,
    private val onChanged: () -> Unit,
) : AutoCloseable {
    private val displays = context.getSystemService(DisplayManager::class.java)
    private var lease: LocalSocket? = null
    private var presentation: ContentPresentation? = null
    private var sleepingDisplay: Bundle? = null
    private var waitingForDisplay = false
    private data class InputSwitch(val control: AuraInputControl, val displayId: Int, val name: String, val pointer: ScenePointer)
    private val main = Handler(Looper.getMainLooper())
    private var inputSwitch: InputSwitch? = null
    private val endSwitch = Runnable {
        inputSwitch = null
        if (presentation == null) stop("Glasses display unavailable after the input change")
    }
    val isPresenting get() = presentation != null
    val hasSleepTarget get() = sleepingDisplay != null
    internal val awaitingModeDisplay get() = presentation == null && inputSwitch != null
    var allowScreenRecording = false
        set(value) {
            if (field == value) return
            field = value
            val previous = presentation ?: return
            // Protect the outgoing window immediately when recording is switched off.
            if (!value) previous.window?.setScreenRecordingAllowed(false)
            presentation = null
            previous.dismiss()
            showPresentation(previous.display, previous.requestedRefresh, previous.pointer)
        }
    internal var brightness = 100
    internal val pointer get() = presentation?.pointer
    var status = "No external workspace open"
        private set
    @Volatile var warning: String? = null
        private set
    val targets get() = displays?.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).orEmpty()
        .filter { it.isValid && it.displayId != Display.DEFAULT_DISPLAY }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {
            restoreModeDisplay()
            reopenDisplay()
            onChanged()
        }
        override fun onDisplayChanged(displayId: Int) {
            // The phone's own variable refresh rate doesn't affect a presentation.
            if (displayId == Display.DEFAULT_DISPLAY) return
            restoreModeDisplay()
            reopenDisplay()
            val panel = presentation
            if (panel != null && panel.display.displayId == displayId) {
                if (panel.display.flags and Display.FLAG_SECURE == 0) {
                    stop("External display no longer supports secure surfaces")
                    return
                }
                val requested = panel.requestedRefresh
                if (requested != null && panel.refreshRates()?.modes?.contains(requested) != true) {
                    panel.applyRefresh(null)
                }
            }
            onChanged()
        }
        override fun onDisplayRemoved(displayId: Int) {
            if (presentation?.display?.displayId == displayId) displayClosed("External display disconnected")
            else onChanged()
        }
    }

    init {
        if (Build.VERSION.SDK_INT >= 36) {
            val events = DisplayManager.EVENT_TYPE_DISPLAY_ADDED or DisplayManager.EVENT_TYPE_DISPLAY_REMOVED or
                DisplayManager.EVENT_TYPE_DISPLAY_CHANGED or DisplayManager.EVENT_TYPE_DISPLAY_REFRESH_RATE
            displays?.registerDisplayListener(context.mainExecutor, events, displayListener)
        } else displays?.registerDisplayListener(displayListener, Handler(Looper.getMainLooper()))
    }

    fun show(display: Display) {
        stop()
        openDisplay(display, null)
    }

    fun sleepState(): Bundle? {
        val panel = presentation ?: return sleepingDisplay
        return Bundle().apply {
            putInt("display", panel.display.displayId)
            putString("name", panel.targetName)
            putInt("brightness", brightness)
            putString("tracking", tracker.selectedAttachment)
            panel.requestedRefresh?.let {
                putInt("mode", it.id)
                putInt("width", it.width)
                putInt("height", it.height)
                putFloat("hz", it.hz)
            }
        }
    }

    fun suspendForSleep() {
        waitingForDisplay = false
        sleepingDisplay = sleepState()
        if (presentation != null || inputSwitch != null) release("External workspace paused")
        else tracker.stop()
    }

    fun restoreAfterSleep(state: Bundle) {
        if (presentation != null) return
        sleepingDisplay = state
        waitingForDisplay = true
        reopenDisplay()
    }

    private fun screenUnlocked() = context.getSystemService(PowerManager::class.java)?.isInteractive == true &&
        context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false

    private fun displayClosed(reason: String) {
        if (!screenUnlocked()) {
            suspendForSleep()
            return
        }
        val change = inputSwitch
        if (change == null || !change.control.canRestoreDisplay()) {
            stop(reason)
            return
        }
        val old = presentation
        presentation = null
        old?.dismiss()
        warning = null
        status = "Waiting for the glasses display after the input change"
        restoreModeDisplay()
        onChanged()
    }

    private fun restoreModeDisplay() {
        val change = inputSwitch ?: return
        if (presentation != null) return
        val output = targets.singleOrNull { it.displayId == change.displayId && it.name == change.name } ?: return
        resumeModeDisplay(change.control, output)
    }

    internal val waitingModeSession get() = inputSwitch?.control?.takeIf { awaitingModeDisplay }

    internal fun resumeModeDisplay(control: AuraInputControl, display: Display): Boolean {
        val change = inputSwitch ?: return false
        if (presentation != null || change.control !== control || !screenUnlocked() || !control.canRestoreDisplay()) return false
        val current = targets.singleOrNull { it.displayId == display.displayId && it.name == display.name } ?: return false
        if (current.flags and Display.FLAG_SECURE == 0 || current.state == Display.STATE_OFF) return false
        inputSwitch = change.copy(displayId = current.displayId, name = current.name)
        return showPresentation(current, null, change.pointer)
    }

    internal fun requestAuraInput(pointer: ScenePointer, control: AuraInputControl, mode: GlassesDisplayMode): Boolean {
        val panel = presentation ?: return false
        if (panel.pointer !== pointer || !screenUnlocked() || !control.canRestoreDisplay() || !control.request(mode)) return false
        // Android may dismiss Presentation when its resolution changes or publish a new logical display.
        inputSwitch = InputSwitch(control, panel.display.displayId, panel.targetName, pointer)
        main.removeCallbacks(endSwitch)
        main.postDelayed(endSwitch, 15_000L)
        return true
    }

    private fun reopenDisplay() {
        val state = sleepingDisplay ?: return
        if (!waitingForDisplay || !screenUnlocked()) return
        // Display IDs identify the selected logical display for this attachment.
        // A different presentation output always needs a new choice.
        val target = targets.firstOrNull {
            it.displayId == state.getInt("display", -1) && it.name == state.getString("name") &&
                it.flags and Display.FLAG_SECURE != 0 && it.state != Display.STATE_OFF
        } ?: return
        waitingForDisplay = false
        sleepingDisplay = null
        openDisplay(target, state)
    }

    private fun openDisplay(display: Display, state: Bundle?) {
        if (display.flags and Display.FLAG_SECURE == 0) {
            status = "This display does not advertise secure surfaces"
            onChanged()
            return
        }
        val socket = LocalSocket()
        try {
            socket.bind(LocalSocketAddress("io.github.informaltechcode.quietview.external_display"))
        } catch (_: IOException) {
            socket.close()
            status = "External display is busy. Close the other viewer's workspace."
            onChanged()
            return
        }
        lease = socket
        brightness = state?.getInt("brightness", 100)?.coerceIn(0, 100) ?: 100
        val requested = state?.takeIf { it.containsKey("mode") }?.let {
            ExternalDisplayMode(it.getInt("mode"), it.getInt("width"), it.getInt("height"), it.getFloat("hz"))
        }
        if (showPresentation(display, requested, ScenePointer())) tracker.resumeAfterSleep(state?.getString("tracking"))
    }

    private fun showPresentation(display: Display, requested: ExternalDisplayMode?, pointer: ScenePointer): Boolean {
        if (!display.isValid || display.flags and Display.FLAG_SECURE == 0) {
            stop("External display no longer supports secure surfaces")
            return false
        }
        val panel = ContentPresentation(context, display, pointer)
        presentation = panel
        panel.setOnDismissListener {
            if (presentation === panel) displayClosed("External display closed")
        }
        try {
            panel.show()
            requested?.takeIf { it in panel.refreshRates()?.modes.orEmpty() }?.let(panel::applyRefresh)
            status = display.name
            onChanged()
            return true
        } catch (_: WindowManager.InvalidDisplayException) {
            if (inputSwitch == null) stop("External display unavailable") else {
                presentation = null
                panel.dismiss()
                status = "Waiting for the glasses display after the input change"
                onChanged()
            }
            return false
        }
    }

    fun update(scene: RenderScene, tracked: Boolean) {
        presentation?.let {
            it.useHeadPose = tracked && scene.spatial
            it.scene.update(scene)
        }
    }

    internal fun refreshRates(): ExternalRefreshRates? = presentation?.refreshRates()

    internal fun requestRefreshRate(shown: ExternalRefreshRates, modeId: Int): Boolean {
        val panel = presentation ?: return false
        val current = panel.refreshRates() ?: return false
        if (!current.acceptsChoice(shown, modeId)) return false
        val applied = panel.applyRefresh(current.modes.firstOrNull { it.id == modeId })
        if (applied) onChanged()
        return applied
    }

    fun stop(reason: String = "No external workspace open") {
        sleepingDisplay = null
        waitingForDisplay = false
        release(reason)
    }

    private fun release(reason: String) {
        main.removeCallbacks(endSwitch)
        inputSwitch = null
        val previous = presentation
        presentation = null
        previous?.dismiss()
        if (lease != null) {
            try {
                lease?.close()
            } catch (_: IOException) {
                // Closing the presentation also stops all uses of the surface.
            }
            lease = null
        }
        tracker.stop()
        brightness = 100
        warning = null
        status = reason
        onChanged()
    }

    override fun close() {
        displays?.unregisterDisplayListener(displayListener)
        stop()
    }

    private inner class ContentPresentation(context: Context, display: Display, val pointer: ScenePointer) : Presentation(context, display) {
        val targetName = display.name
        private val initialMode = display.mode
        @Volatile var useHeadPose = false
        private val refreshSession = Any()
        var requestedRefresh: ExternalDisplayMode? = null
            private set
        lateinit var scene: SceneView
            private set

        fun refreshRates(): ExternalRefreshRates? {
            if (!isShowing || !display.isValid || display.flags and Display.FLAG_SECURE == 0) return null
            fun Display.Mode.describe() = ExternalDisplayMode(modeId, physicalWidth, physicalHeight, refreshRate)
            return ExternalRefreshRates(refreshSession, display.mode.describe(),
                display.supportedModes.map { it.describe() }, requestedRefresh?.id ?: 0)
        }

        fun applyRefresh(mode: ExternalDisplayMode?): Boolean {
            val output = window ?: return false
            val attrs = output.attributes
            attrs.preferredDisplayModeId = mode?.id ?: 0
            try {
                output.attributes = attrs
            } catch (_: WindowManager.InvalidDisplayException) {
                return false
            }
            requestedRefresh = mode
            return true
        }

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            window?.setScreenRecordingAllowed(allowScreenRecording)
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
            var lastWarning: String? = null
            scene = SceneView(context, frames, camera = { now, width, height ->
                val pose = if (useHeadPose) (tracker.latest(now) ?: tracker.lastStable())?.orientation else null
                val mode = tracker.modeForSurface(width, height)
                val message = if (mode == null) tracker.auraInputStatus(width, height)
                    ?: "Unconfirmed stereo geometry. Return the glasses to 2D." else null
                if (lastWarning != message) {
                    lastWarning = message
                    scene.post {
                        if (presentation === this) {
                            warning = message
                            onChanged()
                        }
                    }
                }
                CameraView(
                    pose?.x ?: 0f, pose?.y ?: 0f, pose?.z ?: 0f, pose?.w ?: 1f,
                    tracker.verticalFovDegrees() ?: 32f, mode == GlassesDisplayMode.SIDE_BY_SIDE, mode == null,
                )
            }, queryCameraForFlat = true, secure = !allowScreenRecording, onFailure = {
                if (presentation === this) {
                    if (inputSwitch != null && (!display.isValid || display.mode.physicalWidth != initialMode.physicalWidth ||
                            display.mode.physicalHeight != initialMode.physicalHeight)) displayClosed("External display reconfigured")
                    else stop("External display renderer unavailable")
                }
            })
            scene.pointer = pointer
            setContentView(scene)
        }
    }
}
