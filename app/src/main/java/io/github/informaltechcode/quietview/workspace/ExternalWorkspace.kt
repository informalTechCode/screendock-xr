// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.workspace

import android.app.Presentation
import android.content.Context
import android.hardware.display.DisplayManager
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.WindowManager
import io.github.informaltechcode.quietview.geometry.Plane
import io.github.informaltechcode.quietview.render.CameraView
import io.github.informaltechcode.quietview.render.FrameAccess
import io.github.informaltechcode.quietview.render.RenderScene
import io.github.informaltechcode.quietview.render.SceneView
import io.github.informaltechcode.quietview.render.ScenePointer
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
    val isPresenting get() = presentation != null
    internal val pointer get() = presentation?.pointer
    var status = "No external workspace open"
        private set
    @Volatile var warning: String? = null
        private set
    val targets get() = displays?.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).orEmpty()
        .filter { it.isValid && it.displayId != Display.DEFAULT_DISPLAY }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = onChanged()
        override fun onDisplayChanged(displayId: Int) {
            // The phone's own variable refresh rate doesn't affect a presentation.
            if (displayId == Display.DEFAULT_DISPLAY) return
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
            if (presentation?.display?.displayId == displayId) stop("External display disconnected")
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
        val panel = ContentPresentation(context, display)
        presentation = panel
        panel.setOnDismissListener {
            if (presentation === panel) stop("External display closed")
        }
        try {
            panel.show()
            status = display.name
            onChanged()
        } catch (_: WindowManager.InvalidDisplayException) {
            stop("External display unavailable")
        }
    }

    fun update(planes: List<Plane>, spatial: Boolean, tracked: Boolean, brightness: Int = 100) {
        presentation?.let {
            it.useHeadPose = tracked && spatial
            it.scene.update(RenderScene(planes, spatial, brightness))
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
        warning = null
        status = reason
        onChanged()
    }

    override fun close() {
        displays?.unregisterDisplayListener(displayListener)
        stop()
    }

    private inner class ContentPresentation(context: Context, display: Display) : Presentation(context, display) {
        @Volatile var useHeadPose = false
        private val refreshSession = Any()
        var requestedRefresh: ExternalDisplayMode? = null
            private set
        val pointer = ScenePointer()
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
            window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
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
            }, queryCameraForFlat = true, onFailure = {
                if (presentation === this) stop("External display renderer unavailable")
            })
            scene.pointer = pointer
            setContentView(scene)
        }
    }
}
