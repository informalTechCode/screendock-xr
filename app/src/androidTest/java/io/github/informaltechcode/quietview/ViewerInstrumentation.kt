// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import android.app.Activity
import android.app.AlertDialog
import android.app.Instrumentation
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.hardware.usb.UsbDevice
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES30
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.SystemClock
import android.view.KeyEvent
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inspector.WindowInspector
import android.widget.Button
import android.widget.CompoundButton
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.FloatSize3d
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Ray
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.EntityMoveListener
import androidx.xr.scenecore.MovableComponent
import androidx.xr.scenecore.PanelEntity
import androidx.xr.scenecore.ResizableComponent
import androidx.xr.scenecore.ResizeEvent
import androidx.xr.scenecore.Space
import androidx.xr.scenecore.scene
import io.github.informaltechcode.quietview.audio.AudioPlayback
import io.github.informaltechcode.quietview.capture.InputController
import io.github.informaltechcode.quietview.capture.InputStatus
import io.github.informaltechcode.quietview.capture.VideoFormat
import io.github.informaltechcode.quietview.geometry.LayoutStore
import io.github.informaltechcode.quietview.geometry.PictureFraming
import io.github.informaltechcode.quietview.geometry.PictureRotation
import io.github.informaltechcode.quietview.geometry.Plane
import io.github.informaltechcode.quietview.geometry.Size
import io.github.informaltechcode.quietview.render.CameraView
import io.github.informaltechcode.quietview.render.FrameAccess
import io.github.informaltechcode.quietview.render.PanelHandle
import io.github.informaltechcode.quietview.render.PanelMove
import io.github.informaltechcode.quietview.render.PictureClarity
import io.github.informaltechcode.quietview.render.RenderFrame
import io.github.informaltechcode.quietview.render.RenderScene
import io.github.informaltechcode.quietview.render.RenderSource
import io.github.informaltechcode.quietview.render.SceneRenderer
import io.github.informaltechcode.quietview.render.ScenePointer
import io.github.informaltechcode.quietview.render.PointerPosition
import io.github.informaltechcode.quietview.workspace.AuraWorkspace
import io.github.informaltechcode.quietview.setups.SavedInput
import io.github.informaltechcode.quietview.setups.ViewerSetup
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicIntegerArray
import java.util.concurrent.atomic.AtomicReferenceArray
import java.util.function.Consumer
import kotlin.math.abs

class ViewerInstrumentation : Instrumentation() {
    private var exportFixture = false
    private var exportUiFixture = false
    internal var recordingFixture = false
        private set
    private var auraAudioOutput = false
    private var auraRetryCard: String? = null
    private var auraRetryMode: String? = null
    private var auraRetrySeconds: String? = null
    private var headRecenter: String? = null
    private var testPrefix: String? = null
    private var peerCase: String? = null

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        exportFixture = arguments?.getString("export_fixture") == "true"
        exportUiFixture = arguments?.getString("export_ui_fixture") == "true"
        recordingFixture = arguments?.getString("recording_fixture") == "true"
        auraAudioOutput = arguments?.getString("auraAudioOutput") == "true"
        auraRetryCard = arguments?.getString("auraRetryCard")
        auraRetryMode = arguments?.getString("auraRetryMode")
        auraRetrySeconds = arguments?.getString("auraRetrySeconds")
        headRecenter = arguments?.getString("headRecenter")
        testPrefix = arguments?.getString("testPrefix")
        peerCase = arguments?.getString("peer_case")
        start()
    }

    override fun onStart() {
        val checks = mutableListOf<Pair<String, () -> Unit>>()
        val selectedCase = peerCase
        val retryCard = auraRetryCard
        val recenterCase = headRecenter
        if (recenterCase != null) {
            checks.add("emulatorHeadRecenter-$recenterCase" to { checkHeadRecenter(recenterCase) })
        } else if (retryCard != null) {
            checks.add("physicalAuraCardRetry" to { checkPhysicalAuraCardRetry(retryCard, auraRetryMode, auraRetrySeconds) })
        } else if (auraAudioOutput) {
            checks.add("physicalAuraAudioOutput" to ::checkPhysicalAuraAudioOutput)
        } else if (recordingFixture) {
            checks.add("systemCaptureOfSyntheticFeed" to {
                check(Build.HARDWARE in setOf("ranchu", "goldfish") &&
                    !targetContext.packageManager.hasSystemFeature("android.software.xr.api.spatial")) {
                    "The recording fixture needs a disposable phone emulator"
                }
                checkScreenRecording()
            })
        } else if (selectedCase == null) {
            checks.add("peerRestoreCancellation" to ::checkPeerRestoreCancellation)
            checks.add("sharedRestoreDecision" to ::checkSharedRestoreDecision)
            checks.add("viewerLaunchAndFiveDisplayControls" to ::controller)
            checks.add("developerToolsAndHelp" to ::developerToolsAndHelp)
            checks.add("fiveTexturesAndStereo" to ::compositor)
            checks.add("capturePickerTracksAttachedCards" to ::capturePickerTracksAttachedCards)
            if (Build.HARDWARE in setOf("ranchu", "goldfish") &&
                !targetContext.packageManager.hasSystemFeature("android.software.xr.api.spatial")) {
                checks.add("setupPreviewRechecksHotplug" to ::checkSetupHotplug)
                checks.add("viewerStateRecovery" to ::checkViewerStateRecovery)
            }
            checks.add("resumeSelectedCaptureAssignments" to ::resumeSelectedCaptureAssignments)
            checks.add("captureDetachKeepsAssignment" to ::checkCaptureDetachKeepsAssignment)
            checks.add("savedDisplayLayoutUpgrade" to ::savedDisplayLayoutUpgrade)
            if (Build.HARDWARE in setOf("ranchu", "goldfish")) {
                if (!targetContext.packageManager.hasSystemFeature("android.software.xr.api.spatial")) {
                    checks.add("systemCaptureOfSyntheticFeed" to ::checkScreenRecording)
                }
                checks.add("mixedPlaybackKeepsExternalAudioFocus" to ::checkMixedAudioFocus)
                checks.add("mediaOutputRecovery" to { checkMediaOutputRecovery() })
                checks.add("stalledCardInputRequestsReopen" to ::checkStalledCardInput)
                if (testPrefix == "scrcpyMediaRoute") {
                    checks.add("scrcpyMediaRoute" to { checkMediaOutputRecovery(holdForScrcpy = true) })
                }
                checks.add("audioSourceHidesRecoveryActions" to ::audioSourceHidesRecoveryActions)
                checks.add("glassesAudioRetryWaitsForReleasedCapture" to ::checkGlassesAudioRetryPause)
                checks.add("glassesAudioRetryReplacesOutput" to ::checkGlassesAudioReplacement)
                checks.add("inputPanelToneLifecycle" to ::inputPanelToneLifecycle)
                if (secureOverlayDisplay() != null) checks.add("externalWorkspaceTrackpad" to ::checkExternalTrackpad)
            }
            if (targetContext.packageManager.hasSystemFeature("android.software.xr.api.spatial")) {
                checks.add("nativeXrFiveSecurePanels" to ::nativeWorkspace)
            }
        } else {
            checks.add("peer-$selectedCase" to { checkPeerConnection(selectedCase) })
        }
        testPrefix?.let { prefix ->
            checks.removeAll { !it.first.startsWith(prefix) }
            check(checks.isNotEmpty()) { "No instrumentation check starts with $prefix" }
        }
        var failed = 0
        for ((index, check) in checks.withIndex()) {
            val (name, run) = check
            val result = Bundle().apply {
                putString("id", "ViewerInstrumentation")
                putString("class", javaClassName)
                putString("test", name)
                putInt("current", index + 1)
                putInt("numtests", checks.size)
            }
            sendStatus(1, result)
            try {
                run()
                sendStatus(0, result)
            } catch (error: Throwable) {
                failed++
                result.putString("stack", error.stackTraceToString())
                sendStatus(-2, result)
            }
        }
        finish(Activity.RESULT_OK, Bundle().apply {
            putString("stream", "\n${checks.size - failed}/${checks.size} checks passed\n")
        })
    }

    private fun audioSourceHidesRecoveryActions() {
        val activity = startActivitySync(Intent(targetContext, ViewerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            val audio = field(activity, "audio") as AudioPlayback
            mainCall { check(checkNotNull(find(actionWindow(activity, "Controls"), "Controls")).performClick()) }
            waitForIdleSync()
            mainCall { check((field(field(activity, "chrome")!!, "audio") as Button).performClick()) }
            waitForIdleSync()
            mainCall {
                val picker = actionWindow(activity, "Muted")
                check(views(picker).filterIsInstance<TextView>().any { it.isShown && it.text == "Audio source" })
                check(views(picker).filterIsInstance<RadioButton>().any { it.isShown && it.isChecked })
                check(find(picker, "Retry glasses audio") == null)
                check(find(picker, "Try screen recording to restore audio") == null)
                check(audio.selected == null && !audio.testTone.playing)
                check(checkNotNull(find(picker, "Cancel")).performClick())
            }
        } finally {
            mainCall { activity.finish() }
        }
    }

    private fun controller() {
        val target = targetContext
        target.getSharedPreferences("workspace", 0).edit().clear().commit()
        val activity = startActivitySync(Intent(target, ViewerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            check(activity.packageName in setOf("io.github.informaltechcode.quietview.debug",
                "io.github.informaltechcode.quietview.companion.debug", "io.github.informaltechcode.quietview.companion2.debug"))
            settingsNavigation(activity)
            runOnMainSync {
                val views = activity.window.decorView
                check(find(views, "Audio source · Display 1") == null)
                check(find(views, "Add display") == null)
                val showMenu = checkNotNull(find(views, "Controls"))
                check(showMenu.performClick())
                val chrome = checkNotNull(field(activity, "chrome"))
                val controls = field(chrome, "controls") as View
                check((field(chrome, "dialog") as AlertDialog).isShowing)
                check(find(controls, "Audio source · Display 1") != null)
                val add = checkNotNull(find(controls, "Add display"))
                repeat(3) { check(add.performClick()) }
                check(find(controls, "Display 5")?.isSelected == true)
                check(!add.isEnabled)
                check(checkNotNull(find(controls, "Display 1")).performClick())
                check(find(controls, "Display 1")?.isSelected == true)
                check(checkNotNull(find(controls, "Tile feeds")).performClick())
                check(controls.parent == null)
                check(showMenu.performClick())
                check(find(controls, "Single feed") != null)
            }
            checkNamedDisplayActions(activity)
        } finally {
            runOnMainSync { activity.finish() }
        }
    }

    private fun checkNamedDisplayActions(activity: Activity) {
        val store = field(activity, "layout") as LayoutStore
        val initial = mainCall { store.visible }
        fun tap(label: String) {
            mainCall { check(checkNotNull(find(actionWindow(activity, label), label)).performClick()) }
            waitForIdleSync()
        }
        try {
            tap("Display settings")
            tap("Name input")
            mainCall {
                views(actionWindow(activity, "Save")).filterIsInstance<android.widget.EditText>().single().setText("Console")
            }
            tap("Save")
            tap("Controls")
            tap("Audio source · Console")
            mainCall {
                val picker = actionWindow(activity, "Console (automatic)")
                check((find(picker, "Console (automatic)") as RadioButton).isChecked)
                check(find(picker, "Console") == null)
            }
            tap("Cancel")
            tap("Controls")
            tap("Display 3")
            tap("Display settings")
            tap("Remove Display 3")
            tap("Cancel")
            check(mainCall { store.visible.any { it.slot == 2 } && field(activity, "selected") == 2 })
            tap("Controls")
            tap("Display settings")
            tap("Remove Display 3")
            tap("Remove display")
            tap("Controls")
            mainCall {
                val controls = actionWindow(activity, "Display 4")
                check(find(controls, "Display 3") == null && find(controls, "Display 4")?.isSelected == true)
            }
            tap("Done")
        } finally {
            mainCall { store.replace(initial) }
        }
    }

    internal fun views(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(views(view.getChildAt(index)))
    }

    private fun buttons(view: View) = views(view).filterIsInstance<Button>()

    internal fun find(view: View, text: String) = buttons(view).firstOrNull { it.text.toString().substringBefore('\n') == text }

    private fun resumeSelectedCaptureAssignments() {
        val controller = mainCall { InputController(targetContext, {}, {}) }
        try {
            mainCall {
                val mode = intArrayOf(VideoFormat.MJPEG.ordinal, 1920, 1080, 333_333)
                val widescreen = mode + (4f / 3f).toBits()
                val state = Bundle()
                for (slot in listOf(1, 3)) state.putBundle(slot.toString(), Bundle().apply {
                    putString("attachment", "missing-test-attachment/$slot")
                    putIntArray("mode", if (slot == 1) mode else widescreen)
                    if (slot == 3) putIntArray("preference", widescreen)
                })
                controller.restoreState(state)
                controller.hide()
                val paused = controller.saveState()
                check(paused.keySet() == setOf("1", "3"))
                for (slot in listOf(1, 3)) {
                    val row = checkNotNull(paused.getBundle(slot.toString()))
                    check(row.getString("attachment") == "missing-test-attachment/$slot")
                    check(row.getIntArray("mode").contentEquals(if (slot == 1) mode else widescreen))
                    check(if (slot == 1) !row.containsKey("preference") else row.getIntArray("preference").contentEquals(widescreen))
                    check(controller.slots[slot].status == InputStatus.PAUSED && controller.source(slot) == null)
                }
                // A stopped slot must stay empty. An absent attachment must not be replaced with another card.
                controller.stop(3)
                controller.show()
                controller.show()
                check(controller.slots[1].status == InputStatus.PAUSED)
                check(controller.slots[3].status == InputStatus.EMPTY)
                check(controller.slots.all { it.play == null && it.permissionIntent == null })
            }
            await {
                controller.rescan()
                controller.slots[1].status == InputStatus.DETACHED && controller.slots[1].device == null &&
                    controller.slots[3].status == InputStatus.EMPTY && controller.saveState().isEmpty
            }
        } finally {
            mainCall { controller.close() }
        }
    }

    private fun savedDisplayLayoutUpgrade() {
        val fixture = object : ContextWrapper(targetContext) {
            override fun getSharedPreferences(name: String, mode: Int) =
                baseContext.getSharedPreferences("test-layout-upgrade-$name", mode)
        }
        val prefs = fixture.getSharedPreferences("workspace", 0)
        prefs.edit().clear().putInt("displayMask", 2)
            .putString("plane1", "-1.25,0.5,2.0,-10.0,1.6,0.9,1").commit()
        try {
            val store = LayoutStore(fixture)
            val original = Plane(1, -1.25f, .5f, 2f, -10f, Size(1.6f, .9f), true)
            check(store.visible == listOf(original))
            val restored = listOf(original.copy(brightness = 42, label = "Desk, left", framing = PictureFraming.PORTRAIT),
                Plane(4, label = "Console", framing = PictureFraming.TALL_PHONE, pictureRotation = PictureRotation.LEFT))
            store.replace(restored)
            check(store.visible == restored && LayoutStore(fixture).visible == restored)
            val setup = ViewerSetup(restored.map { SavedInput(it, null, null) }, null, true)
            val json = setup.encode()
            check(ViewerSetup.decode(json) == setup)
            val rows = json.getJSONArray("inputs")
            rows.getJSONObject(0).remove("framing")
            rows.getJSONObject(0).remove("pictureRotation")
            rows.getJSONObject(1).put("framing", "UNKNOWN_FRAMING")
            rows.getJSONObject(1).put("pictureRotation", 45)
            check(ViewerSetup.decode(json).inputs.map { it.plane } == restored.map {
                it.copy(framing = PictureFraming.FULL, pictureRotation = PictureRotation.NONE)
            })
            check(runCatching { store.replace(listOf(original, original)) }.isFailure)
            check(store.visible == restored && LayoutStore(fixture).visible == restored)
            store.replace(emptyList())
            check(LayoutStore(fixture).visible.isEmpty())
        } finally {
            prefs.edit().clear().commit()
        }
    }

    private fun settingsNavigation(activity: Activity) {
        val chrome = field(activity, "chrome") as ViewerControls
        val inputs = field(activity, "inputs") as InputController
        waitForIdleSync()
        runOnMainSync {
            saveUiFixture("empty", chrome.root, inputs)
            check(checkNotNull(find(chrome.root, "Controls")).performClick())
        }
        val dialogWindow = checkNotNull((field(chrome, "dialog") as AlertDialog).window)
        val decor = dialogWindow.decorView
        await { decor.isLaidOut && decor.width > 0 && decor.height > 0 }
        val density = decor.resources.displayMetrics.density
        val compactWidth = minOf(decor.width, (320 * density).toInt())
        val compactHeight = minOf(decor.height, (340 * density).toInt())
        runOnMainSync {
            checkCaptureProtection(activity, dialogWindow.attributes.flags)
            saveUiFixture("controls", chrome.root, inputs, decor)
            // Exercise the same panel in the space available to a small floating window.
            dialogWindow.setLayout(compactWidth, compactHeight)
        }
        await { decor.width in 1..compactWidth && decor.height in 1..compactHeight }
        checkWorkspaceActionPlacement(activity, chrome, inputs)
        runOnMainSync {
            val root = actionWindow(activity, "Display settings")
            val done = checkNotNull(find(root, "Done"))
            val scroller = generateSequence(chrome.layout.parent as? View) { it.parent as? View }
                .filterIsInstance<ScrollView>().first()
            val headerY = IntArray(2).also(done::getLocationInWindow)[1]
            scroller.scrollTo(0, scroller.getChildAt(0).height)
            check(scroller.scrollY > 0) {
                "Unscrollable compact panel ${root.width}×${root.height}, viewport ${scroller.height}, content ${scroller.getChildAt(0).height}"
            }
            check(IntArray(2).also(done::getLocationInWindow)[1] == headerY)
            val workspaceBounds = Rect(0, 0, chrome.workspace.width, chrome.workspace.height)
            chrome.workspace.requestRectangleOnScreen(workspaceBounds, true)
            val visible = Rect()
            check(chrome.workspace.getLocalVisibleRect(visible) && visible.height() == chrome.workspace.height) {
                "Could not scroll the workspace action fully into view"
            }
            for (action in listOf(chrome.connect, chrome.stop, chrome.modes, chrome.layout, chrome.audio, chrome.workspace)) {
                val left = IntArray(2).also(action::getLocationInWindow)[0]
                check(left >= 0 && action.width > 0 && left + action.width <= root.width) { "Clipped action: ${action.text}" }
            }
            check(find(root, "Check input") == null && find(root, "Capture statistics") == null)
            check(chrome.settings.performClick())
        }
        waitForIdleSync()
        runOnMainSync {
            val panel = actionWindow(activity, "Developer tools")
            saveUiFixture("settings", chrome.root, inputs, panel)
            check(checkNotNull(find(panel, "Done")).performClick())
        }
        waitForIdleSync()
        checkPictureFramingChoices(activity, chrome)
    }

    private fun developerToolsAndHelp() {
        fun launch() = startActivitySync(Intent(targetContext, ViewerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        var activity = launch()
        val preferences = activity.getPreferences(0)
        val previous = preferences.all["developer_tools"] as? Boolean
        val previousMix = preferences.all["mix_with_other_apps"] as? Boolean
        val previousPictureClarity = preferences.all["picture_clarity"] as? Boolean
        val clarityKeys = listOf("picture_sharpness", "picture_shadow_contrast")
        val previousClarityLevels = clarityKeys.associateWith { preferences.all[it] as? Int }
        val mix = "Mix with other apps"
        val pictureClarity = "Picture clarity"
        val advanced = listOf("Check input", "Capture statistics", "Allow a small audio alignment buffer")
        fun tap(label: String) {
            await { WindowInspector.getGlobalWindowViews().any { it.isShown && find(it, label) != null } }
            mainCall {
                val action = checkNotNull(find(actionWindow(activity, label), label))
                check(action.isEnabled) { "Disabled action: $label" }
                action.performClick()
            }
            waitForIdleSync()
        }
        fun openSettings() { tap("Controls"); tap("Application settings") }
        fun backFrom(from: String, to: String) {
            fun focusedWindowContains(label: String) = WindowInspector.getGlobalWindowViews().any {
                it.hasWindowFocus() && it.isShown && find(it, label) != null
            }
            await { focusedWindowContains(from) }
            sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            await { focusedWindowContains(to) }
        }
        fun openPictureClarity() {
            tap("Controls")
            tap("Display settings")
            mainCall {
                val panel = actionWindow(activity, pictureClarity)
                val labels = views(panel).filterIsInstance<TextView>().map { it.text.toString() }
                check(labels.any { it.startsWith("SELECTED DISPLAY · ") } && "ALL FEEDS IN THIS VIEWER" in labels)
                check(find(panel, "Capture format & resolution") != null)
            }
            tap(pictureClarity)
        }
        fun claritySliders() = views(actionWindow(activity, pictureClarity)).filterIsInstance<SeekBar>().associateBy {
            it.contentDescription.toString()
        }
        fun verifyClarity(enabled: Boolean, sharpness: Int, shadowContrast: Int) = mainCall {
            val panel = actionWindow(activity, pictureClarity)
            check((find(panel, pictureClarity) as CompoundButton).isChecked == enabled)
            val sliders = claritySliders()
            check(sliders.values.all { it.isEnabled == enabled })
            check(sliders.values.all { slider ->
                val density = slider.resources.displayMetrics.density
                slider.height >= (88 * density).toInt() && slider.thumb.intrinsicWidth >= (32 * density).toInt()
            })
            check(sliders.getValue("Sharpness").progress == sharpness)
            check(sliders.getValue("Shadow contrast").progress == shadowContrast)
        }
        fun verifyMix(expected: Boolean) = mainCall {
            val toggle = find(actionWindow(activity, mix), mix) as CompoundButton
            check(toggle.isChecked == expected && (field(activity, "audio") as AudioPlayback).mixWithOtherApps == expected) {
                "The mix setting and the active viewer's playback policy must agree"
            }
        }
        fun verify(enabled: Boolean) = mainCall {
            val panel = actionWindow(activity, "Developer tools")
            check((find(panel, "Developer tools") as CompoundButton).isChecked == enabled)
            check(find(panel, "Help") != null)
            check(find(panel, pictureClarity) == null)
            check(advanced.all { (find(panel, it) != null) == enabled }) { "Incorrect developer tools visibility" }
        }
        try {
            runOnMainSync { activity.finish() }
            waitForIdleSync()
            val editor = preferences.edit().remove("developer_tools").remove("mix_with_other_apps").remove("picture_clarity")
            clarityKeys.forEach { editor.remove(it) }
            check(editor.commit())
            activity = launch()
            openPictureClarity()
            verifyClarity(true, 50, 50)
            mainCall {
                claritySliders().getValue("Sharpness").progress = 90
                claritySliders().getValue("Shadow contrast").progress = 25
            }
            tap(pictureClarity)
            verifyClarity(false, 90, 25)
            tap("Done")
            openSettings()
            verify(false)
            verifyMix(true)
            tap(mix)
            verifyMix(false)
            tap("Help")
            mainCall {
                val help = actionWindow(activity, "Back to Application settings")
                check(views(help).filterIsInstance<TextView>().any { it.text.toString() == "FULL SPACE SHORTCUTS" })
            }
            tap("Back to Application settings")
            verify(false)
            tap("Help")
            backFrom("Back to Application settings", "Developer tools")
            verify(false)
            backFrom("Developer tools", "Display settings")
            tap("Application settings")
            tap("Developer tools")
            verify(true)
            tap("Capture statistics")
            tap("Done")
            runOnMainSync { activity.finish() }
            waitForIdleSync()
            activity = launch()
            openPictureClarity()
            verifyClarity(false, 90, 25)
            tap(pictureClarity)
            verifyClarity(true, 90, 25)
            tap("Done")
            openSettings()
            verify(true)
            verifyMix(false)
            tap(mix)
            verifyMix(true)
            tap("Developer tools")
            verify(false)
            tap("Done")
            openSettings()
            verify(false)
            tap("Done")
        } finally {
            runOnMainSync { activity.finish() }
            val editor = preferences.edit()
            if (previous == null) editor.remove("developer_tools") else editor.putBoolean("developer_tools", previous)
            if (previousMix == null) editor.remove("mix_with_other_apps") else editor.putBoolean("mix_with_other_apps", previousMix)
            if (previousPictureClarity == null) editor.remove("picture_clarity") else editor.putBoolean("picture_clarity", previousPictureClarity)
            previousClarityLevels.forEach { (key, previousLevel) ->
                if (previousLevel == null) editor.remove(key) else editor.putInt(key, previousLevel)
            }
            editor.commit()
        }
    }

    private fun checkPictureFramingChoices(activity: Activity, chrome: ViewerControls) {
        val full = "Full frame"
        val portrait = "Portrait crop · flip aspect ratio"
        val tall = "Tall phone crop · 9:20"
        val store = field(activity, "layout") as LayoutStore
        val first = store[0]
        val second = store[1]
        val longEdge = maxOf(first.size.width, first.size.height)

        val original = "0° · Original"
        val right = "90° clockwise"
        val rotationChoices = listOf(original, right, "180°", "90° counterclockwise")

        fun choose(display: Int, current: String, next: String = "Cancel", rotation: Boolean = false) {
            val action = if (rotation) "Rotate picture" else "Picture framing"
            val choices = if (rotation) rotationChoices else listOf(full, portrait, tall)
            runOnMainSync { check(checkNotNull(find(chrome.root, "Controls")).performClick()) }
            waitForIdleSync()
            runOnMainSync {
                val controls = actionWindow(activity, "Display settings")
                check(checkNotNull(find(controls, "Display $display")).performClick())
                check(checkNotNull(find(controls, "Display settings")).performClick())
            }
            waitForIdleSync()
            runOnMainSync {
                val settings = actionWindow(activity, action)
                check(checkNotNull(find(settings, action)).performClick())
            }
            waitForIdleSync()
            runOnMainSync {
                val picker = actionWindow(activity, choices.first())
                val checked = choices.filter { (find(picker, it) as RadioButton).isChecked }
                check(checked == listOf(current)) { "Display $display selected $checked, expected $current" }
                check(checkNotNull(find(picker, next)).performClick())
            }
            waitForIdleSync()
        }

        fun checkSaved(framing: PictureFraming, ratio: Float, rotation: PictureRotation = PictureRotation.NONE) {
            val saved = LayoutStore(activity)
            val plane = saved[0]
            check(plane.framing == framing && plane.pictureRotation == rotation && saved[1] == second)
            check(plane.copy(framing = first.framing, size = first.size, pictureRotation = first.pictureRotation) == first)
            check(abs(plane.size.width / plane.size.height - ratio) < .001f)
            check(abs(maxOf(plane.size.width, plane.size.height) - longEdge) < .001f)
        }

        try {
            choose(1, full, portrait)
            checkSaved(PictureFraming.PORTRAIT, 9f / 16f)
            choose(2, full)
            choose(1, portrait, tall)
            checkSaved(PictureFraming.TALL_PHONE, 9f / 20f)
            choose(1, tall, full)
            checkSaved(PictureFraming.FULL, 16f / 9f)
            choose(1, full)
            choose(1, original, right, rotation = true)
            checkSaved(PictureFraming.FULL, 9f / 16f, PictureRotation.RIGHT)
            choose(2, original, rotation = true)
            choose(1, right, original, rotation = true)
            checkSaved(PictureFraming.FULL, 16f / 9f)
        } finally {
            runOnMainSync { store.update(first) }
        }
    }

    private fun checkWorkspaceActionPlacement(activity: Activity, chrome: ViewerControls, inputs: InputController) {
        val xr = field(activity, "xr") as? AuraWorkspace
        if (xr != null) await { xr.available }
        val dialog = field(chrome, "dialog") as AlertDialog
        val controls = field(chrome, "controls") as ViewGroup
        val scroller = generateSequence(controls.parent as? View) { it.parent as? View }.filterIsInstance<ScrollView>().first()
        val updates = field(activity, "updates") as Handler
        val refresh = field(activity, "refresh") as Runnable
        val devicesField = InputController::class.java.getDeclaredField("devices").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val captureChanged = field(inputs, "changed") as () -> Unit
        val original = inputs.devices
        runOnMainSync { updates.removeCallbacks(refresh) }
        try {
            for (count in listOf(0, 1, 2, 1)) {
                runOnMainSync {
                    // Supply the count after UVC filtering. Rendering Controls needs no device access or permission.
                    devicesField.set(inputs, object : AbstractList<UsbDevice>() {
                        override val size = count
                        override fun get(index: Int): UsbDevice = error("Unexpected USB access from Controls")
                    })
                    captureChanged()
                }
                await { !controls.isLayoutRequested && chrome.workspace.isLaidOut }
                runOnMainSync {
                    val promoted = xr != null && count >= 2
                    val title = if (xr == null) "Open external workspace" else "Enter workspace"
                    val buttons = buttons(controls).filter { it.isShown }.toList()
                    check(buttons.single { it.text.toString().substringBefore('\n') == title } === chrome.workspace)
                    check(dialog.isShowing && field(chrome, "dialog") === dialog)
                    if (promoted) {
                        check(buttons.first() === chrome.workspace && scroller.scrollY == 0)
                        val visible = Rect()
                        check(chrome.workspace.getLocalVisibleRect(visible) &&
                            visible == Rect(0, 0, chrome.workspace.width, chrome.workspace.height)) {
                            "Enter workspace must be fully visible without scrolling"
                        }
                    } else {
                        check(buttons.indexOf(chrome.audio) in 0 until buttons.indexOf(chrome.workspace))
                    }
                }
            }
        } finally {
            runOnMainSync {
                devicesField.set(inputs, original)
                captureChanged()
                updates.post(refresh)
            }
        }
    }

    internal fun actionWindow(activity: Activity, label: String): View =
        WindowInspector.getGlobalWindowViews().last { it.isShown && find(it, label) != null }.also {
            val params = it.layoutParams as WindowManager.LayoutParams
            checkCaptureProtection(activity, params.flags)
        }

    private fun saveUiFixture(name: String, root: ViewGroup, inputs: InputController, dialog: View? = null) {
        if (!exportUiFixture) return
        check(Build.HARDWARE in setOf("ranchu", "goldfish") && inputs.devices.isEmpty() &&
            inputs.slots.all { it.device == null && it.play == null }) { "UI fixtures require an emulator with no USB capture inputs" }
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.BLACK)
            val canvas = Canvas(bitmap)
            root.background?.draw(canvas)
            // Draw only app-owned controls. The secure video surface has its own compositor.
            for (index in 0 until root.childCount) {
                val child = root.getChildAt(index)
                if (child is SurfaceView || child.visibility != View.VISIBLE) continue
                val saved = canvas.save()
                canvas.translate(child.x, child.y)
                child.draw(canvas)
                canvas.restoreToCount(saved)
            }
            if (dialog != null) {
                val params = dialog.layoutParams as WindowManager.LayoutParams
                if (params.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0) {
                    canvas.drawColor(Color.argb((params.dimAmount * 255).toInt(), 0, 0, 0))
                }
                val host = IntArray(2).also(root::getLocationOnScreen)
                val panel = IntArray(2).also(dialog::getLocationOnScreen)
                canvas.translate((panel[0] - host[0]).toFloat(), (panel[1] - host[1]).toFloat())
                dialog.draw(canvas)
            }
            File(targetContext.cacheDir, "ui-$name.png").outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun nativeWorkspace() {
        val activity = startActivitySync(Intent(targetContext, ViewerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val framesAcquired = AtomicIntegerArray(5)
        val controller = field(activity, "inputs") as InputController
        @Suppress("UNCHECKED_CAST")
        val feeds = field(controller, "sources") as AtomicReferenceArray<RenderSource?>
        val fixtureFeeds = List(5) { slot ->
            val image = Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.rgb(35 + slot * 35, 220 - slot * 35, 100 + slot * 20))
            }
            RenderSource {
                object : RenderFrame {
                    override val width = image.width
                    override val height = image.height
                    override val sequence = 1L
                    override val receivedNanos = System.nanoTime()
                    override val bitmap = image
                    override val yuy2: ByteBuffer? = null
                    override fun close() { framesAcquired.incrementAndGet(slot) }
                }
            }
        }
        try {
            val workspace = field(activity, "xr") as AuraWorkspace
            await { workspace.available }
            lateinit var mainPanel: PanelEntity
            runOnMainSync {
                mainPanel = (field(workspace, "session") as Session).scene.mainPanelEntity
                workspace.preferHomeAspectRatio(16f / 9f)
                check(abs((field(workspace, "homeAspectRatio") as Float) - 16f / 9f) < .001f)
                check(controller.slots.all { it.play == null })
                @Suppress("UNCHECKED_CAST")
                (field(controller, "changed") as () -> Unit)()
                check((field(workspace, "homeAspectRatio") as Float) <= 0f)
                workspace.toggle()
            }
            await { workspace.active }
            val planes = List(5) { index -> Plane(index, x = (index - 2) * .38f, depth = 2f + index * .1f) }
            runOnMainSync {
                (field(activity, "updates") as Handler).removeCallbacks(field(activity, "refresh") as Runnable)
                fixtureFeeds.forEachIndexed(feeds::set)
                workspace.update(planes)
                @Suppress("UNCHECKED_CAST")
                val panels = field(workspace, "panels") as Map<Int, Any>
                check(panels.size == 5)
                check(!workspace.allowScreenRecording)
                for (allow in listOf(true, false)) {
                    val previous = panels.toMap()
                    workspace.allowScreenRecording = allow
                    for (plane in planes) {
                        val old = previous.getValue(plane.slot)
                        val next = panels.getValue(plane.slot)
                        check((field(old, "view") as View).visibility == View.GONE)
                        check((field(old, "entity") as PanelEntity).parent == null)
                        check(field(old, "view") !== field(next, "view") && field(next, "plane") == plane)
                    }
                }
                val first = field(panels.getValue(0), "entity") as PanelEntity
                workspace.update(planes.map { if (it.slot == 0) it.copy(x = -.25f, size = Size(.65f, .42f)) else it })
                check(abs(first.getPose().translation.x + .25f) < .01f)
                check(abs(first.size.width - .65f) < .02f)
                val larger = planes.first().enlargedInPlace().copy(brightness = 35)
                workspace.update(listOf(larger) + planes.drop(1))
                check(abs(first.size.width - larger.size.width) < .02f)
                check(abs(first.getPose().translation.x - planes.first().x) < .01f)
                workspace.update(planes)
                check(first === field(panels.getValue(0), "entity"))
                check(abs(first.size.width - planes.first().size.width) < .02f)
                checkPanelGrabs(activity, workspace, panels, planes)
            }
            await { (0..4).all { framesAcquired.get(it) > 0 } }
            runOnMainSync { checkWorkspaceRecenter(activity, workspace, planes) }
            checkWorkspaceReentryDistance(activity, workspace)
            checkWorkspacePanelGestures(activity, workspace, controller)
            checkControllerBack(activity, workspace, mainPanel)
        } finally {
            runOnMainSync {
                // A display worker may still own a frame while the XR surfaces are being removed.
                // Detach these sources and let the last reference release each fixture bitmap.
                fixtureFeeds.forEachIndexed { slot, source -> feeds.compareAndSet(slot, source, null) }
                activity.finish()
            }
            waitForIdleSync()
        }
    }

    private fun checkControllerBack(activity: Activity, workspace: AuraWorkspace, mainPanel: PanelEntity) {
        fun checkHandles(active: Boolean) {
            val expected = if (active) 1 else 0
            check(mainPanel.getComponentsOfType(MovableComponent::class.java).size == expected)
            check(mainPanel.getComponentsOfType(ResizableComponent::class.java).size == expected)
            val scale = mainPanel.getScale(Space.ACTIVITY)
            // Android can supply a new Home Space scale during the transition.
            val homeScale = field(workspace, "homeScale") as Float
            check(if (active) scale >= 1f else abs(scale - homeScale) < .02f) {
                "Controller scale $scale, Home scale $homeScale, Full Space $active"
            }
        }
        fun pressBackToHome() {
            sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            await { !workspace.active }
            runOnMainSync {
                check(!activity.isFinishing && !activity.isDestroyed)
                checkHandles(false)
            }
        }
        fun awaitFocusedFeed() = await {
            val panels = field(workspace, "panels") as Map<*, *>
            workspace.active && panels.values.filterNotNull().any { (field(it, "view") as View).hasWindowFocus() }
        }
        val chrome = field(activity, "chrome") as ViewerControls
        runOnMainSync {
            checkHandles(true)
            val startScale = mainPanel.getScale(Space.ACTIVITY)
            val bounds = mainPanel.size
            @Suppress("UNCHECKED_CAST")
            val handles = field(workspace, "controllerHandles") as Consumer<ResizeEvent>
            repeat(2) {
                val before = mainPanel.getScale(Space.ACTIVITY)
                val larger = FloatSize3d(bounds.width * 1.2f, bounds.height * 1.2f, 0f)
                handles.accept(ResizeEvent(mainPanel, ResizeEvent.ResizeState.END, larger))
                check(abs(mainPanel.getScale(Space.ACTIVITY) - before * 1.2f) < .02f)
                val resize = mainPanel.getComponentsOfType(ResizableComponent::class.java).single()
                check(abs(resize.affordanceSize.width - bounds.width) < .02f)
            }
            check(mainPanel.getScale(Space.ACTIVITY) > startScale)
            chrome.showMenu()
            check(chrome.settings.performClick())
        }
        val settings = "Help"
        await { WindowInspector.getGlobalWindowViews().any { it.isShown && find(it, settings) != null } }
        runOnMainSync { check(checkNotNull(find(actionWindow(activity, settings), settings)).performClick()) }
        val label = "Back to Application settings"
        await { WindowInspector.getGlobalWindowViews().any { it.hasWindowFocus() && find(it, label) != null } }
        pressBackToHome()
        runOnMainSync {
            check(WindowInspector.getGlobalWindowViews().none { it.isShown && find(it, label) != null })
            workspace.toggle()
        }
        await { workspace.active && activity.hasWindowFocus() }
        runOnMainSync { checkHandles(true) }
        pressBackToHome()

        runOnMainSync { workspace.toggle() }
        awaitFocusedFeed()
        val quickAction = "Aspect ratio"
        runOnMainSync {
            val panels = field(workspace, "panels") as Map<*, *>
            check((field(checkNotNull(panels[0]), "view") as View).performLongClick())
        }
        await { WindowInspector.getGlobalWindowViews().any { it.hasWindowFocus() && find(it, quickAction) != null } }
        pressBackToHome()
        runOnMainSync {
            check(WindowInspector.getGlobalWindowViews().none { it.isShown && find(it, quickAction) != null })
            workspace.toggle()
        }
        awaitFocusedFeed()
        pressBackToHome()
    }

    private fun checkPanelGrabs(activity: Activity, workspace: AuraWorkspace, panels: Map<Int, Any>, planes: List<Plane>) {
        fun entity(slot: Int) = field(panels.getValue(slot), "entity") as PanelEntity
        val moves = planes.map { entity(it.slot).getComponentsOfType(MovableComponent::class.java).single() }
        val resizes = planes.map { entity(it.slot).getComponentsOfType(ResizableComponent::class.java).single() }
        check(moves.distinct().size == planes.size && resizes.distinct().size == planes.size)

        val store = field(activity, "layout") as LayoutStore
        val original = store.visible
        val hidden = planes.map { store[it.slot] }.filter { saved -> original.none { it.slot == saved.slot } }
        try {
            store.replace(planes)
            workspace.update(store.visible)
            val first = entity(0)
            val second = entity(1)
            val neighborPose = second.getPose()
            val move = panels.getValue(0) as EntityMoveListener
            @Suppress("UNCHECKED_CAST")
            val resize = panels.getValue(1) as Consumer<ResizeEvent>
            val ray = Ray(Vector3(0f, 0f, 0f), Vector3(0f, 0f, -1f))
            val target = Pose(Vector3(.48f, .31f, -2.8f), Quaternion.fromAxisAngle(Vector3(0f, 1f, 0f), 21f))
            // Deliver the events that the runtime sends to the installed listeners.
            move.onMoveStart(first, ray, first.getPose(), 1f, checkNotNull(first.parent))
            move.onMoveUpdate(first, ray, target, 1f)
            check(abs(first.getPose().translation.x - .48f) < .01f && second.getPose() == neighborPose)
            workspace.update(store.visible)
            check(abs(first.getPose().translation.x - .48f) < .01f)
            move.onMoveEnd(first, ray, target, 1f, null)
            val moved = store[0]
            check(abs(moved.x - .48f) < .01f && abs(moved.y - .31f) < .01f)
            check(abs(moved.depth - 2.8f) < .01f && abs(moved.yaw - 21f) < .05f)
            check(moved.size == planes[0].size && store[1] == planes[1])

            check(!resizes[1].isFixedAspectRatioEnabled)
            val wide = FloatSize3d(1.6f, .6f, 0f)
            resize.accept(ResizeEvent(second, ResizeEvent.ResizeState.START, resizes[1].affordanceSize))
            resize.accept(ResizeEvent(second, ResizeEvent.ResizeState.ONGOING, wide))
            resize.accept(ResizeEvent(second, ResizeEvent.ResizeState.END, wide))
            check(abs(second.size.width - wide.width) < .02f && abs(second.size.height - wide.height) < .02f)
            check(store[1].size == Size(wide.width, wide.height) && store[0] == moved)
            check(second.getPose() == neighborPose)

            store.update(store[1].copy(locked = true))
            workspace.update(store.visible)
            check(resizes[1].isFixedAspectRatioEnabled)
            val smaller = FloatSize3d(wide.width * .75f, wide.height * .75f, 0f)
            resize.accept(ResizeEvent(second, ResizeEvent.ResizeState.START, resizes[1].affordanceSize))
            val offRatio = FloatSize3d(smaller.width, wide.height, 0f)
            resize.accept(ResizeEvent(second, ResizeEvent.ResizeState.END, offRatio))
            val saved = LayoutStore(activity).visible
            check(saved == store.visible && saved[0] == moved)
            check(abs(saved[1].size.width - smaller.width) < .02f && abs(saved[1].size.height - smaller.height) < .02f)
            check(abs(moves[1].size.width - smaller.width) < .02f && abs(resizes[1].affordanceSize.height - smaller.height) < .02f)

            workspace.update(saved.drop(2))
            workspace.update(saved)
            check(entity(0) !== first && entity(1) !== second)
            check(abs(entity(0).getPose().translation.x - moved.x) < .01f)
            check(abs(entity(1).size.width - smaller.width) < .02f)
            // A release queued for an old panel must not modify a newly connected display.
            move.onMoveEnd(first, ray, Pose.Identity, 1f, null)
            resize.accept(ResizeEvent(second, ResizeEvent.ResizeState.END, wide))
            check(store.visible == saved)
        } finally {
            store.replace(original)
            hidden.forEach(store::update)
        }
    }

    internal fun field(instance: Any, name: String): Any? =
        instance.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(instance)

    internal fun await(condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 6_000
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            runOnMainSync { ready = condition() }
            if (ready) return
            SystemClock.sleep(65)
        }
        error("Timed out waiting for the expected state")
    }

    private fun compositor() {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(EGL14.eglInitialize(display, IntArray(2), 0, IntArray(2), 0))
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        val query = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, 0x40, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_DEPTH_SIZE, 16, EGL14.EGL_NONE,
        )
        check(EGL14.eglChooseConfig(display, query, 0, configs, 0, 1, count, 0) && count[0] > 0)
        val config = configs[0]!!
        val context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        val surface = EGL14.eglCreatePbufferSurface(display, config,
            intArrayOf(EGL14.EGL_WIDTH, 300, EGL14.EGL_HEIGHT, 160, EGL14.EGL_NONE), 0)
        val colors = intArrayOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW, Color.CYAN)
        val images = colors.map { color ->
            Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        }
        val labels = LongArray(5) { 1L }
        val rotations = IntArray(5)
        val disabled = BooleanArray(5)
        val acquired = IntArray(5)
        val sources = Array(5) { slot ->
            RenderSource {
                if (disabled[slot]) null else object : RenderFrame {
                    override val width = 64
                    override val height = 32
                    override val rotation = rotations[slot]
                    override val sequence = labels[slot]
                    override val receivedNanos = System.nanoTime()
                    override val bitmap = images[slot]
                    override val yuy2: ByteBuffer? = null
                    override fun close() { acquired[slot]++ }
                }
            }
        }
        try {
            check(EGL14.eglMakeCurrent(display, surface, surface, context))
            SceneRenderer(FrameAccess { sources[it] }).use { renderer ->
                val grid = RenderScene(List(5) { Plane(it) })
                check(renderer.draw(grid, 300, 160, CameraView()))
                val coordinates = listOf(75 to 133, 225 to 133, 75 to 80, 225 to 80, 150 to 27)
                for (i in coordinates.indices) check(pixel(coordinates[i]) == colors[i]) { "Unexpected color for input $i" }
                check(acquired.all { it == 1 })
                val dim = RenderScene(grid.planes.map { if (it.slot == 0) it.copy(brightness = 50) else it })
                check(renderer.ready() && renderer.draw(dim, 300, 160, CameraView()))
                check(Color.red(pixel(coordinates[0])) in 127..128)
                for (i in 1 until coordinates.size) check(pixel(coordinates[i]) == colors[i])
                check(renderer.ready() && renderer.draw(dim.copy(brightness = 50), 300, 160, CameraView()))
                check(Color.red(pixel(coordinates[0])) in 63..65 && Color.green(pixel(coordinates[1])) in 127..128)
                disabled[2] = true
                images[0].eraseColor(Color.MAGENTA)
                labels[0]++
                check(renderer.ready())
                check(renderer.draw(grid, 300, 160, CameraView()))
                check(pixel(coordinates[0]) == Color.MAGENTA)
                check(pixel(coordinates[2]) == Color.BLACK)
                check(pixel(coordinates[4]) == Color.CYAN)
                check(renderer.ready())
                val regular = sources[0]
                val whiteYuy2 = ByteBuffer.allocateDirect(4).apply {
                    put(byteArrayOf(235.toByte(), 128.toByte(), 235.toByte(), 128.toByte())).flip()
                }
                sources[0] = RenderSource {
                    object : RenderFrame {
                        override val width = 2
                        override val height = 1
                        override val sequence = 1L
                        override val receivedNanos = System.nanoTime()
                        override val bitmap: Bitmap? = null
                        override val yuy2 get() = whiteYuy2.asReadOnlyBuffer()
                        override fun close() = Unit
                    }
                }
                check(renderer.draw(dim, 300, 160, CameraView()))
                val gray = pixel(coordinates[0])
                check(listOf(Color.red(gray), Color.green(gray), Color.blue(gray)).all { it in 126..129 })
                check(pixel(coordinates[1]) == colors[1])
                checkPictureClarity(renderer, sources)
                sources[0] = regular
                check(renderer.ready())
                val center = RenderScene(listOf(Plane(1)), spatial = true)
                check(renderer.draw(center, 300, 160, CameraView(sideBySide = true)))
                check(pixel(75 to 80) == Color.GREEN && pixel(225 to 80) == Color.GREEN)
                check(renderer.ready() && renderer.draw(center.copy(brightness = 50), 300, 160, CameraView(sideBySide = true)))
                check(Color.green(pixel(75 to 80)) in 127..128 && pixel(75 to 80) == pixel(225 to 80))
                check(renderer.ready())
                check(renderer.draw(center, 300, 160, CameraView(y = .70710677f, w = .70710677f, sideBySide = true)))
                check(pixel(75 to 80) == Color.BLACK && pixel(225 to 80) == Color.BLACK)
                if (exportFixture) {
                    for ((index, image) in images.withIndex()) {
                        val canvas = Canvas(image)
                        canvas.drawColor(Color.rgb(19 + index * 5, 30 + index * 4, 42 + index * 9))
                        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colors[index]; textSize = 7f }
                        canvas.drawRect(0f, 0f, 64f, 4f, paint)
                        paint.color = Color.WHITE
                        canvas.drawText("INPUT ${index + 1}", 6f, 16f, paint)
                        paint.color = Color.LTGRAY
                        canvas.drawRect(6f, 22f, 56f, 23f, paint)
                        canvas.drawRect(6f, 25f, 44f, 26f, paint)
                        labels[index]++
                    }
                    disabled.fill(false)
                    check(renderer.ready())
                    check(renderer.draw(grid, 300, 160, CameraView()))
                    saveFixture(300, 160)
                }
                checkTileWindowResize(renderer, images, labels)
                checkPortraitFraming(renderer, images[0], labels, rotations)
            }
            val pointer = ScenePointer().apply { position = PointerPosition(75.5f / 150, 1f - 80.5f / 160) }
            SceneRenderer(FrameAccess { sources[it] }, pointer).use { renderer ->
                val panels = RenderScene(listOf(Plane(0, depth = 1.8f, yaw = 15f), Plane(1, depth = 2.8f)), spatial = true)
                check(renderer.draw(panels, 300, 160, CameraView(sideBySide = true)))
                check(pointer.hits.slotAt(pointer.position) == 0)
                val near = checkNotNull(pointer.hits.aroundViewer(PointerPosition(.5f, .5f), 1.8f))
                val right = checkNotNull(pointer.hits.aroundViewer(PointerPosition(.7f, .5f), 1.8f))
                check(abs(near.first) < .01f && abs(near.second) < .001f && right.first > 3f)
                val cursor = pixel(75 to 80)
                check(Color.green(cursor) == 255 && Color.red(cursor) in 150..170 && pixel(225 to 80) == cursor)
                val gripScene = RenderScene(listOf(Plane(0, size = Size(.8f, .56f))), spatial = true)
                check(renderer.ready() && renderer.draw(gripScene, 300, 160, CameraView(sideBySide = true)))
                for (grip in PanelHandle.entries) {
                    val point = checkNotNull(pointer.hits.target(0, grip))
                    val x = (point.x * 150).toInt()
                    val y = ((1f - point.y) * 160).toInt()
                    val idle = pixel(x to y)
                    // The dark tab and its pale mark contrast with the capture under it.
                    val tab = Color.red(idle) in 16..24 && Color.green(idle) in 29..37 && Color.blue(idle) in 37..45
                    val mark = Color.red(idle) in 210..219 && Color.green(idle) in 235..245 && Color.blue(idle) > 245
                    check((tab || mark) && pixel(x + 150 to y) == idle) { "$grip was missing from the stereo image" }
                    pointer.position = PointerPosition((x + .5f) / 150, 1f - (y + .5f) / 160)
                    check(pointer.hits.handleAt(pointer.position) == grip)
                    check(renderer.ready() && renderer.draw(gripScene, 300, 160, CameraView(sideBySide = true)))
                    val hover = pixel(x to y)
                    check(Color.red(hover) == 255 && Color.green(hover) in 200..215 && pixel(x + 150 to y) == hover) {
                        "$grip did not highlight under the pointer in both eyes"
                    }
                }
                // Hold the same pointer through a 90° head turn. The preview and drop use the same ray.
                pointer.position = PointerPosition(.5f, .5f)
                val original = gripScene.planes.single()
                val anchor = checkNotNull(pointer.hits.aroundViewer(pointer.position, original.distance))
                val move = PanelMove(original.slot, anchor, pointer.position)
                val turned = CameraView(y = -.70710677f, w = .70710677f, sideBySide = true)
                check(renderer.ready() && renderer.draw(gripScene.copy(move = move), 300, 160, turned))
                check(pointer.hits.slotAt(pointer.position) == original.slot)
                val dropped = move.position(original, pointer.hits)
                check(abs(dropped.azimuth - 90f) < .01f)
                val previewPixel = pixel(55 to 80)
                check(renderer.ready() && renderer.draw(gripScene.copy(planes = listOf(dropped)), 300, 160, turned))
                check(pointer.hits.slotAt(pointer.position) == original.slot)
                check(pixel(55 to 80) == previewPixel)
                check(renderer.ready() && renderer.draw(panels, 300, 160, CameraView(blank = true)))
                check(pointer.hits.slotAt(pointer.position) == null && pixel(75 to 80) == Color.BLACK)
            }
        } finally {
            images.forEach(Bitmap::recycle)
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, surface)
            EGL14.eglDestroyContext(display, context)
            EGL14.eglTerminate(display)
        }
    }

    private fun checkPictureClarity(renderer: SceneRenderer, sources: Array<RenderSource>) {
        fun shade(x: Int, y: Int): Int {
            if (y < 16) return when {
                x < 8 -> 0
                x < 24 -> 12
                x < 40 -> 96
                else -> 160
            }
            // Two H glyphs with softened stems, one dark on light and one light on dark.
            val column = x % 32
            val distance = minOf(abs(column - 8), abs(column - 22))
            val level = if (y in 23..24 && column in 8..22) 0 else ((distance - 1) * 85).coerceIn(0, 255)
            return if (x < 32) level else 255 - level
        }

        val image = Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888)
        val packed = ByteBuffer.allocateDirect(64 * 32 * 2)
        fun limited(x: Int, y: Int) = (16 + (shade(x, y) * 219 + 127) / 255).toByte()
        for (y in 0 until 32) {
            for (x in 0 until 64 step 2) packed.put(limited(x, y)).put(128.toByte()).put(limited(x + 1, y)).put(128.toByte())
            for (x in 0 until 64) {
                val value = shade(x, y)
                image.setPixel(x, y, Color.rgb(value, value, value))
            }
        }
        packed.flip()
        try {
            for (usePacked in listOf(false, true)) {
                sources[0] = RenderSource {
                    object : RenderFrame {
                        override val width = 64
                        override val height = 32
                        override val sequence = 1L
                        override val receivedNanos = System.nanoTime()
                        override val bitmap = image.takeUnless { usePacked }
                        override val yuy2 get() = if (usePacked) packed.asReadOnlyBuffer() else null
                        override fun close() = Unit
                    }
                }
                val scene = RenderScene(listOf(Plane(0)))
                fun draw(clarity: PictureClarity?, scale: Int = 1) {
                    check(renderer.ready() && renderer.draw(scene.copy(pictureClarity = clarity), 64 * scale, 32 * scale, CameraView()))
                }
                fun read(clarity: PictureClarity?): List<Int> {
                    draw(clarity)
                    return listOf(3, 15, 32, 39, 40).map { Color.red(pixel(it to 24)) }
                }
                val before = read(null)
                val after = read(PictureClarity())
                check(after[0] == 0 && after[1] in 1 until before[1] && after[2] == before[2] &&
                    before[3] - after[3] in 7..9 && after[4] - before[4] in 7..9) {
                    "Unexpected picture clarity response for packed=$usePacked: $before → $after"
                }
                val edges = read(PictureClarity(sharpness = 100, shadowContrast = 0))
                check(edges.take(3) == before.take(3) && before[3] - edges[3] in 20..28 && edges[4] - before[4] in 20..28) {
                    "Unexpected maximum sharpness for packed=$usePacked: $before → $edges"
                }
                val shadows = read(PictureClarity(sharpness = 0, shadowContrast = 100))
                check(shadows[0] == 0 && shadows[1] in 1 until after[1] && shadows.drop(2) == before.drop(2))
                check(read(PictureClarity(sharpness = 0, shadowContrast = 0)) == before)
                check(read(null) == before)

                for (scale in 1..2) {
                    fun stemContrast(sharpness: Int): List<Int> {
                        draw(PictureClarity(sharpness = sharpness, shadowContrast = 0), scale)
                        return listOf(0, 32).map { start ->
                            val outside = Color.red(pixel((start + 5) * scale to 12 * scale))
                            val inside = Color.red(pixel((start + 7) * scale - 1 to 12 * scale))
                            if (start == 0) outside - inside else inside - outside
                        }
                    }
                    val zero = stemContrast(0)
                    val normal = stemContrast(50)
                    val maximum = stemContrast(100)
                    val measurement = "Soft text edge contrast for packed=$usePacked at ${scale}x: $zero → $normal → $maximum"
                    android.util.Log.i("PictureClarityTest", measurement)
                    for (index in zero.indices) {
                        check(zero[index] > 0 && normal[index] - zero[index] >= 6 && maximum[index] - normal[index] >= 6) { measurement }
                    }
                }
            }
        } finally {
            image.recycle()
        }
    }

    private fun checkTileWindowResize(renderer: SceneRenderer, images: List<Bitmap>, labels: LongArray) {
        val colors = intArrayOf(Color.RED, Color.GREEN)
        val corners = intArrayOf(Color.WHITE, Color.YELLOW, Color.CYAN, Color.MAGENTA)
        val sequence = labels.max() + 1
        val paint = Paint()
        for ((slot, color) in colors.withIndex()) {
            val image = images[slot]
            val canvas = Canvas(image)
            canvas.drawColor(color)
            for ((corner, marker) in corners.withIndex()) {
                val left = if (corner % 2 == 0) 0f else image.width * 7 / 8f
                val top = if (corner < 2) 0f else image.height * 7 / 8f
                paint.color = marker
                canvas.drawRect(left, top, left + image.width / 8f, top + image.height / 8f, paint)
            }
            labels[slot] = sequence
        }

        val scene = RenderScene(listOf(Plane(0), Plane(1)))
        fun checkPictures(width: Int, height: Int, vararg expected: Rect) {
            check(renderer.ready() && renderer.draw(scene, width, height, CameraView()))
            val pixels = readPixels(width, height)
            for ((slot, rect) in expected.withIndex()) {
                val bounds = Rect()
                for (index in pixels.indices) {
                    if (pixels[index] != colors[slot]) continue
                    val x = index % width
                    val y = index / width
                    bounds.union(x, y, x + 1, y + 1)
                }
                check(bounds == rect) { "At ${width}x${height}, input ${slot + 1} occupied $bounds, expected $rect" }
                val dx = rect.width() / 16
                val dy = rect.height() / 16
                for ((corner, marker) in corners.withIndex()) {
                    val x = if (corner % 2 == 0) rect.left + dx else rect.right - 1 - dx
                    val y = if (corner < 2) rect.top + dy else rect.bottom - 1 - dy
                    check(pixels[y * width + x] == marker) { "Missing corner $corner on input ${slot + 1} at ${width}x${height}" }
                }
            }
        }

        // Both captures keep the same sequence through every surface resize.
        checkPictures(120, 40, Rect(0, 5, 60, 35), Rect(60, 5, 120, 35))
        checkPictures(120, 80, Rect(20, 0, 100, 40), Rect(20, 40, 100, 80))
        checkPictures(240, 160, Rect(40, 0, 200, 80), Rect(40, 80, 200, 160))
    }

    private fun checkPortraitFraming(renderer: SceneRenderer, image: Bitmap, labels: LongArray, rotations: IntArray) {
        // Simulate a 16x32 upright phone centered inside a black 64x32 HDMI signal.
        val canvas = Canvas(image)
        canvas.drawColor(Color.BLACK)
        val paint = Paint()
        val markers = intArrayOf(Color.RED, Color.YELLOW, Color.BLUE, Color.CYAN)
        for ((corner, marker) in markers.withIndex()) {
            val x = 24f + (corner % 2) * 8f
            val y = (corner / 2) * 16f
            paint.color = marker
            canvas.drawRect(x, y, x + 8f, y + 16f, paint)
        }
        labels[0]++

        fun render(
            framing: PictureFraming, paired: Boolean = true, rotation: PictureRotation = PictureRotation.NONE,
        ): IntArray {
            val plane = Plane(0, framing = framing, pictureRotation = rotation)
            val scene = RenderScene(if (paired) listOf(plane, Plane(1)) else listOf(plane))
            check(renderer.ready() && renderer.draw(scene, 128, 128, CameraView()))
            return readPixels(128, 128)
        }

        val original = render(PictureFraming.FULL)
        check(original[16 * 128 + 16] == Color.BLACK && original[16 * 128 + 56] == Color.RED)
        val framed = render(PictureFraming.PORTRAIT)
        // The whole left tile shows the upright phone. Input 2 still has its original wide picture.
        for ((corner, marker) in markers.withIndex()) {
            val x = if (corner % 2 == 0) 4 else 59
            val y = if (corner < 2) 4 else 123
            check(framed[y * 128 + x] == marker)
        }
        check(framed[64 * 128 + 96] == Color.GREEN && framed[8 * 128 + 96] == Color.BLACK)
        check(render(PictureFraming.FULL).contentEquals(original))

        val standard = render(PictureFraming.PORTRAIT, paired = false)
        val tall = render(PictureFraming.TALL_PHONE, paired = false)
        check(standard[20 * 128 + 34] == Color.RED && standard[20 * 128 + 93] == Color.YELLOW)
        check(tall[20 * 128 + 34] == Color.BLACK && tall[20 * 128 + 93] == Color.BLACK)
        check(tall[20 * 128 + 36] == Color.RED && tall[20 * 128 + 91] == Color.YELLOW)
        check(tall[108 * 128 + 36] == Color.BLUE && tall[108 * 128 + 91] == Color.CYAN)

        // Reuse the latched texture and rotate its markers in each direction.
        val right = render(PictureFraming.PORTRAIT, paired = false, rotation = PictureRotation.RIGHT)
        val left = render(PictureFraming.PORTRAIT, paired = false, rotation = PictureRotation.LEFT)
        val half = render(PictureFraming.PORTRAIT, paired = false, rotation = PictureRotation.HALF_TURN)
        fun sample(image: IntArray, x: Int, y: Int) = image[y * 128 + x]
        check(sample(right, 40, 56) == Color.BLUE && sample(right, 88, 56) == Color.RED)
        check(sample(left, 40, 56) == Color.YELLOW && sample(left, 88, 56) == Color.CYAN)
        check(sample(half, 40, 20) == Color.CYAN && sample(half, 88, 20) == Color.BLUE)

        rotations[0] = 90
        labels[0]++
        val nativePortrait = render(PictureFraming.FULL)
        check(render(PictureFraming.PORTRAIT).contentEquals(nativePortrait))
        check(render(PictureFraming.TALL_PHONE).contentEquals(nativePortrait))
        check(render(PictureFraming.FULL, rotation = PictureRotation.LEFT).contentEquals(original))
    }

    private fun pixel(at: Pair<Int, Int>): Int {
        val data = ByteBuffer.allocateDirect(4)
        GLES30.glReadPixels(at.first, at.second, 1, 1, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, data)
        return Color.rgb(data[0].toInt() and 255, data[1].toInt() and 255, data[2].toInt() and 255)
    }

    private fun readPixels(width: Int, height: Int): IntArray {
        val data = ByteBuffer.allocateDirect(width * height * 4)
        GLES30.glReadPixels(0, 0, width, height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, data)
        val pixels = IntArray(width * height)
        for (index in pixels.indices) {
            val x = index % width
            val y = height - 1 - index / width
            val at = (y * width + x) * 4
            pixels[index] = Color.rgb(data[at].toInt() and 255, data[at + 1].toInt() and 255, data[at + 2].toInt() and 255)
        }
        return pixels
    }

    private fun saveFixture(width: Int, height: Int) {
        val picture = Bitmap.createBitmap(readPixels(width, height), width, height, Bitmap.Config.ARGB_8888)
        File(targetContext.cacheDir, "synthetic-five-inputs.png").outputStream().use {
            check(picture.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        picture.recycle()
    }

    private val javaClassName = ViewerInstrumentation::class.java.name
}
