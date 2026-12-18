// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.edit
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Observer
import io.github.informaltechcode.quietview.audio.AudioPlayback
import io.github.informaltechcode.quietview.audio.AudioRecoveryService
import io.github.informaltechcode.quietview.audio.RecoveryStatus
import io.github.informaltechcode.quietview.capture.InputController
import io.github.informaltechcode.quietview.capture.InputStatus
import io.github.informaltechcode.quietview.capture.StableCaptureInventory
import io.github.informaltechcode.quietview.capture.UsbSpeed
import io.github.informaltechcode.quietview.capture.UvcSession
import io.github.informaltechcode.quietview.capture.VideoFormat
import io.github.informaltechcode.quietview.capture.VideoMode
import io.github.informaltechcode.quietview.capture.captureResolutions
import io.github.informaltechcode.quietview.capture.connectionKey
import io.github.informaltechcode.quietview.geometry.Arrangement
import io.github.informaltechcode.quietview.geometry.Aspect
import io.github.informaltechcode.quietview.geometry.INPUT_LIMIT
import io.github.informaltechcode.quietview.geometry.LayoutStore
import io.github.informaltechcode.quietview.geometry.PictureFraming
import io.github.informaltechcode.quietview.geometry.PictureRotation
import io.github.informaltechcode.quietview.geometry.Plane
import io.github.informaltechcode.quietview.geometry.Size
import io.github.informaltechcode.quietview.geometry.curvedRow
import io.github.informaltechcode.quietview.geometry.MAX_PANEL_SIZE
import io.github.informaltechcode.quietview.geometry.MIN_PANEL_SIZE
import io.github.informaltechcode.quietview.setups.ViewerSetup
import io.github.informaltechcode.quietview.render.PictureClarity
import io.github.informaltechcode.quietview.render.RenderScene
import io.github.informaltechcode.quietview.render.RenderSource
import io.github.informaltechcode.quietview.render.PanelHandle
import io.github.informaltechcode.quietview.render.PanelMove
import io.github.informaltechcode.quietview.render.PointerPosition
import io.github.informaltechcode.quietview.render.ScenePointer
import io.github.informaltechcode.quietview.render.SceneView
import io.github.informaltechcode.quietview.tracking.GlassesTracking
import io.github.informaltechcode.quietview.tracking.TrackingStatus
import io.github.informaltechcode.quietview.tracking.xrealGlasses
import io.github.informaltechcode.quietview.workspace.AuraWorkspace
import io.github.informaltechcode.quietview.workspace.ExternalWorkspace
import io.github.informaltechcode.quietview.workspace.HEAD_TRACKING_PERMISSION
import io.github.informaltechcode.quietview.workspace.NativeWorkspace
import io.github.informaltechcode.quietview.workspace.PanelGesture
import io.github.informaltechcode.quietview.workspace.PanelPoint

private const val SHOW_AUDIO_RECOVERY_ACTIONS = false

class ViewerActivity : ComponentActivity() {
    private val updates = Handler(Looper.getMainLooper())
    private lateinit var layout: LayoutStore
    private lateinit var inputs: InputController
    private lateinit var audio: AudioPlayback
    private lateinit var tracking: GlassesTracking
    private lateinit var external: ExternalWorkspace
    private val glassesSettings by lazy { GlassesDisplaySettings(dialogs, external, tracking, ::redraw) }
    private lateinit var chrome: ViewerControls
    private val dialogs by lazy {
        ViewerDialogs(this, { xr?.active == true }, workspaceBack,
            isQuickSettings = { xr?.quickSettingsOpen == true },
            onQuickSettingsMeasured = { width, height -> xr?.sizeQuickSettings(width, height) },
            onPanelsClosed = { xr?.restoreSettingsPosition() }).also { it.allowScreenRecording = allowScreenRecording }
    }
    private lateinit var preview: SceneView
    private lateinit var trackpad: WorkspaceTrackpad
    private data class PanelDrag(
        val original: Plane, val source: RenderSource, val handle: PanelHandle, val anchor: Pair<Float, Float>,
        val visual: Plane, var point: PointerPosition, var resized: Plane? = null, var move: PanelMove? = null,
    )
    private var panelDrag: PanelDrag? = null
    private var externalTiles = false
    private var suspendedExternal: Bundle? = null
    private var fullSpaceAtHide = false
    private var restoreFullSpace = false
    private var workspaceConfirmation: AlertDialog? = null
    private var glassesControls: Pair<ScenePointer, AlertDialog>? = null
    private var pendingWorkspaceEntry: (() -> Unit)? = null
    private var movingSlot: Int? = null
    private var xr: NativeWorkspace? = null
    private var selected = 0
    private var tiled = false
    private var initialInputDecided = false
    private val startupInventory = StableCaptureInventory()
    private var captureDialog: AlertDialog? = null
    private var updateCapturePicker: (() -> Unit)? = null
    private var desiredAudioSlot: Int? = 0
    private var automaticAudioAttempt: UvcSession? = null
    private var enlarged: Int? = null
    private lateinit var pairing: ViewerPairing
    private lateinit var inputCheck: CheckInputPanel
    private val viewerPreferences by lazy { getPreferences(Context.MODE_PRIVATE) }
    private var pictureClarityEnabled: Boolean
        get() = viewerPreferences.getBoolean("picture_clarity", true)
        set(value) = viewerPreferences.edit { putBoolean("picture_clarity", value) }
    private val pictureClarityLevels: PictureClarity
        get() {
            val defaults = PictureClarity()
            return PictureClarity(
                sharpness = viewerPreferences.getInt("picture_sharpness", defaults.sharpness).coerceIn(0, 100),
                shadowContrast = viewerPreferences.getInt("picture_shadow_contrast", defaults.shadowContrast).coerceIn(0, 100),
            )
        }
    private val developerTools get() = viewerPreferences.getBoolean("developer_tools", false)
    private val allowScreenRecording get() = developerTools && viewerPreferences.getBoolean("allow_screen_recording", false)
    private var resumedForHeadTracking = false
    private val headTrackingEnabled get() = viewerPreferences.getBoolean("head_tracking_recenter", false) &&
        checkSelfPermission(HEAD_TRACKING_PERMISSION) == PackageManager.PERMISSION_GRANTED
    private val requestHeadTracking = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        setHeadTrackingEnabled(granted)
        if (!granted && visible) Toast.makeText(this, R.string.recenter_system_fallback, Toast.LENGTH_LONG).show()
    }

    private fun setHeadTrackingEnabled(value: Boolean) {
        viewerPreferences.edit { putBoolean("head_tracking_recenter", value) }
        xr?.headTrackingForRecenter = resumedForHeadTracking && headTrackingEnabled
    }

    private val restoreCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        pairing.cameraResult(granted)
    }
    private var trackerStatus = TrackingStatus.IDLE
    private val trackingActive: Boolean
        get() = (trackerStatus == TrackingStatus.TRACKING || trackerStatus == TrackingStatus.TRACKING_LOST) &&
            tracking.verticalFovDegrees() != null && tracking.lastStable() != null
    private var pending: Pair<Int, String>? = null
    private var visible = false
    private var screenAvailable = false
    private var screenOff = false
    private var ending = false
    private var renderFailed = false
    private val hasXr get() = xr != null
    private val workspaceBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = leaveWorkspace()
    }

    private fun leaveWorkspace() {
        enlarged = null
        if (xr?.active == true) xr?.toggle()
        else if (external.isPresenting || external.hasSleepTarget || external.awaitingModeDisplay) external.stop()
    }

    private val cameraAccess = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) resumeGrantedCapture() else {
            val slot = pending?.first
            pending = null
            if (slot != null && layout.visible.any { it.slot == slot }) inputs.stop(slot, InputStatus.DENIED)
        }
    }
    private val lockEvents = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenOff = true
                    hideSensitive(sleeping = true)
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    screenOff = false
                    showSensitive()
                }
            }
        }
    }
    private val recoveryConsent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val grant = result.data
        if (result.resultCode == RESULT_OK && grant != null && unlockedScreen()) {
            AudioRecoveryService.start(this, grant)
        } else {
            AudioRecoveryService.status.value = RecoveryStatus.CANCELLED
        }
    }
    private fun requestRecoveryConsent() {
        try {
            recoveryConsent.launch(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
        } catch (_: ActivityNotFoundException) {
            AudioRecoveryService.status.value = RecoveryStatus.UNAVAILABLE
        }
    }
    private val recoveryMicrophone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted && unlockedScreen()) requestRecoveryNotificationAccess()
        else AudioRecoveryService.status.value = RecoveryStatus.MIC_REQUIRED
    }
    private val recoveryNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (unlockedScreen()) requestRecoveryConsent()
        else AudioRecoveryService.status.value = RecoveryStatus.CANCELLED
    }
    private fun requestRecoveryNotificationAccess() {
        val asked = "asked_recovery_notifications"
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !viewerPreferences.getBoolean(asked, false)) {
            viewerPreferences.edit { putBoolean(asked, true) }
            recoveryNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            requestRecoveryConsent()
        }
    }
    private val refresh = object : Runnable {
        override fun run() {
            if (!visible) return
            if (screenAvailable && !unlockedScreen()) hideSensitive(sleeping = true) else showSensitive()
            if (screenAvailable) {
                inputs.rescan()
                pairing.tick()
                if (!pairing.restoring && pendingWorkspaceEntry == null) {
                    inputs.reconnectCards { slot, card ->
                        layout.visible.any { it.slot == slot } &&
                            pairing.owner(card.connectionKey) == null && otherDisplayUsing(slot, card) == null
                    }
                }
                tryDefaultInput()
            }
            updates.postDelayed(this, 500L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        onBackPressedDispatcher.addCallback(this, workspaceBack)
        window.setScreenRecordingAllowed(allowScreenRecording)
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        layout = LayoutStore(this)
        selected = savedInstanceState?.getInt("selected")?.takeIf { slot -> layout.visible.any { it.slot == slot } }
            ?: layout.visible.firstOrNull()?.slot ?: 0
        tiled = savedInstanceState?.getBoolean("tiled") ?: false
        enlarged = savedInstanceState?.getInt("enlarged", -1)?.takeIf { slot -> layout.visible.any { it.slot == slot } }
        externalTiles = savedInstanceState?.getBoolean("externalTiles") ?: false
        suspendedExternal = savedInstanceState?.getBundle("externalWorkspace")
        restoreFullSpace = savedInstanceState?.getBoolean("fullSpace") == true
        initialInputDecided = savedInstanceState?.getBoolean("initialInputDecided") ?: false
        savedInstanceState?.getString("pendingCameraCard")?.let { key ->
            val slot = savedInstanceState.getInt("pendingCameraSlot", -1)
            if (layout.visible.any { it.slot == slot }) pending = slot to key
        }
        desiredAudioSlot = (savedInstanceState?.getInt("desiredAudio", 0) ?: 0).takeIf { it >= 0 }
        inputs = InputController(this, ::redraw) { slot ->
            if (::audio.isInitialized && audio.selected == slot) audio.mute()
        }
        inputs.restoreState(savedInstanceState?.getBundle("captureInputs"))
        audio = AudioPlayback(this, inputs, inputs::stillGranted, ::redraw)
        audio.mixWithOtherApps = viewerPreferences.getBoolean("mix_with_other_apps", true)
        inputCheck = CheckInputPanel(this, dialogs, inputs, audio)
        pairing = ViewerPairing(this, inputs, layout, dialogs,
            { xr?.available == true && xr?.active == false && pendingWorkspaceEntry == null && !ending },
            { visible && screenAvailable && !ending },
            { tiled }, { desiredAudioSlot }, { audio.selected }, ::setAudioChoice, ::applyLayout,
            { restoreCamera.launch(Manifest.permission.CAMERA) }, ::redraw, ::afterCaptureReleased,
            recoveryWindow = { xr?.active != true && !external.isPresenting && !external.awaitingModeDisplay &&
                pendingWorkspaceEntry == null && !restoreFullSpace && suspendedExternal == null })
        pairing.restorePendingState(savedInstanceState?.getString("pendingSetupRestore"))
        tracking = GlassesTracking(this) { status ->
            trackerStatus = status
            redraw()
        }
        external = ExternalWorkspace(this, inputs, tracking, ::redraw).also { it.allowScreenRecording = allowScreenRecording }
        preview = createPreview()
        chrome = ViewerControls(this, preview, dialogs)
        trackpad = WorkspaceTrackpad(this, chrome::showMenu, ::leaveWorkspace, {
            movingSlot = if (movingSlot == null) selected else null
            redraw()
        }, { direction ->
            movingSlot?.let { index ->
                val p = layout[index]
                layout.update(p.atDistance(p.distance + .15f * direction))
                redraw()
            }
        }, ::slideTrackpad, ::externalPanelGesture, ::grabPanel, ::releasePanel)
        chrome.root.addView(trackpad.view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setContentView(chrome.root)
        ViewCompat.setOnApplyWindowInsetsListener(chrome.root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        chrome.add.setOnClickListener {
            layout.add()?.let { selected = it }
            redraw()
        }
        chrome.connect.setOnClickListener { chrome.closeMenu(); chooseCapture() }
        chrome.stop.setOnClickListener {
            if (pending?.first == selected) pending = null
            if (enlarged == selected) enlarged = null
            pairing.forget(selected)
            inputs.stop(selected)
        }
        chrome.modes.setOnClickListener { chrome.closeMenu(); chooseMode() }
        chrome.audio.setOnClickListener { chrome.closeMenu(); chooseAudio() }
        chrome.tile.setOnClickListener { tiled = !tiled; chrome.closeMenu(); redraw() }
        chrome.workspace.setOnClickListener { chrome.closeMenu(); workspaceMenu() }
        chrome.layout.setOnClickListener { chrome.closeMenu(); layoutMenu() }
        chrome.settings.setOnClickListener { chrome.closeMenu(); showSettings() }
        chrome.setups.setOnClickListener { chrome.closeMenu(); pairing.menus.show() }
        for (peer in pairing.peers) {
            chrome.addViewerLauncher(peer.openLabel) {
                if (!peer.launch()) showViewerDownload(peer.name)
            }
        }
        chrome.enlarge.setOnClickListener {
            chrome.closeMenu()
            toggleEnlarged(selected)
        }
        if (AuraWorkspace.supported(this)) xr = AuraWorkspace(this, inputs,
            onRowCentered = { row ->
                layout.update(row.map { p -> layout[p.slot].copy(x = p.x, y = p.y, depth = p.depth, yaw = p.yaw) })
            },
            onMoveFinished = { moved ->
                val saved = layout[moved.slot]
                layout.update(saved.copy(x = moved.x, y = moved.y, depth = moved.depth, yaw = moved.yaw))
            },
            onResizeFinished = { slot, size ->
                layout.update(layout[slot].copy(size = size))
                if (enlarged == slot) {
                    enlarged = null
                    chrome.enlarge.text = "Enlarge"
                }
            },
            onPanelGesture = ::handlePanelGesture,
            changed = ::redraw,
        ).also { it.allowScreenRecording = allowScreenRecording }
        registerLockEvents()
        pairing.registerWorkspaceClose(::closeForOtherWorkspace)
        redraw()
    }

    private fun createPreview(): SceneView {
        lateinit var scene: SceneView
        fun renderState(failed: Boolean) {
            if (preview !== scene || renderFailed == failed) return
            renderFailed = failed
            redraw()
        }
        scene = SceneView(this, inputs, secure = !allowScreenRecording,
            onFirstFrame = { renderState(false) }, onFailure = { renderState(true) })
        return scene
    }

    private fun applyScreenRecording() {
        val allowed = allowScreenRecording
        window.setScreenRecordingAllowed(allowed)
        dialogs.allowScreenRecording = allowed
        external.allowScreenRecording = allowed
        xr?.allowScreenRecording = allowed
        // SurfaceView needs its security flag before the new surface is attached.
        preview = createPreview()
        renderFailed = false
        chrome.replacePreview(preview)
        redraw()
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun registerLockEvents() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(lockEvents, filter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(lockEvents, filter)
    }

    override fun onStart() {
        super.onStart()
        visible = true
        if (unlockedScreen()) screenOff = false
        showSensitive()
        updates.post(refresh)
    }

    override fun onResume() {
        super.onResume()
        resumedForHeadTracking = true
        xr?.headTrackingForRecenter = headTrackingEnabled
        if (visible) showSensitive()
    }

    override fun onPause() {
        resumedForHeadTracking = false
        xr?.headTrackingForRecenter = false
        super.onPause()
    }

    override fun onStop() {
        visible = false
        chrome.closeMenu()
        updates.removeCallbacks(refresh)
        hideSensitive()
        super.onStop()
    }

    override fun onDestroy() {
        ending = true
        hideSensitive(sleeping = false)
        pairing.unregisterWorkspaceClose(::afterCaptureReleased)
        unregisterReceiver(lockEvents)
        xr?.close()
        external.close()
        tracking.close()
        inputs.close()
        audio.close()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("selected", selected)
        outState.putBoolean("tiled", tiled)
        outState.putInt("enlarged", enlarged ?: -1)
        outState.putBoolean("externalTiles", externalTiles)
        outState.putBundle("externalWorkspace", suspendedExternal ?: external.sleepState())
        outState.putBoolean("fullSpace", restoreFullSpace || (screenAvailable && xr?.fullSpaceBeforeSleep == true) ||
            ((isChangingConfigurations || !unlockedScreen()) && fullSpaceAtHide))
        outState.putBundle("captureInputs", inputs.saveState())
        outState.putString("pendingSetupRestore", pairing.savePendingRestore())
        outState.putBoolean("initialInputDecided", initialInputDecided)
        pending?.let { (slot, key) ->
            outState.putInt("pendingCameraSlot", slot)
            outState.putString("pendingCameraCard", key)
        }
        outState.putInt("desiredAudio", desiredAudioSlot ?: -1)
        super.onSaveInstanceState(outState)
    }

    private fun unlockedScreen() = getSystemService(PowerManager::class.java)?.isInteractive == true &&
        getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != true

    private fun showSensitive() {
        if (ending || screenAvailable || screenOff || !visible || !unlockedScreen()) return
        screenAvailable = true
        suspendedExternal?.let { state ->
            suspendedExternal = null
            external.restoreAfterSleep(state)
        }
        if (!restoreFullSpace) xr?.restoreAfterSleep(false)
        fullSpaceAtHide = false
        inputs.show()
        pairing.show()
        resumeGrantedCapture()
        redraw()
    }

    private fun hideSensitive(sleeping: Boolean = !unlockedScreen()) {
        pendingWorkspaceEntry = null
        workspaceConfirmation?.dismiss()
        if (screenAvailable) fullSpaceAtHide = restoreFullSpace || xr?.fullSpaceBeforeSleep == true
        if (sleeping && fullSpaceAtHide) restoreFullSpace = true
        if (!screenAvailable) return
        screenAvailable = false
        xr?.suspendForSleep()
        suspendedExternal = external.sleepState()
        external.suspendForSleep()
        inputCheck.dismiss()
        pairing.hide()
        startupInventory.reset()
        captureDialog?.dismiss()
        audio.hide()
        inputs.hide()
        redraw()
    }

    private fun closeForOtherWorkspace(released: () -> Unit) {
        ending = true
        pending = null
        restoreFullSpace = false
        updates.removeCallbacks(refresh)
        chrome.closeMenu()
        dialogs.dismissCurrent()
        hideSensitive(sleeping = false)
        suspendedExternal = null
        external.stop()

        afterCaptureReleased {
            if (!isDestroyed) finishAndRemoveTask()
            released()
        }
    }

    private fun afterCaptureReleased(ready: () -> Unit) {
        // Each card's video and audio interfaces close on separate workers.
        var remaining = 2
        fun drained() { if (--remaining == 0) ready() }
        inputs.afterReleases(evenIfDestroyed = true, ready = ::drained)
        audio.afterRelease(::drained)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            chrome.showMenu()
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun redraw() {
        if (!::chrome.isInitialized || ending) return
        resumeFullSpaceIfReady()
        updateCapturePicker?.invoke()
        glassesSettings.update()
        glassesControls?.let { (opened, dialog) -> if (opened !== external.pointer) dialog.dismiss() }
        val planes = layout.visible
        val slot = inputs.slots[selected]
        val live = planes.filter { inputs.source(it.slot) != null }
        val presenting = external.isPresenting
        val externalWorkspace = presenting || external.hasSleepTarget || external.awaitingModeDisplay || suspendedExternal != null
        if (!externalWorkspace) externalTiles = false
        if (!presenting || externalTiles || movingSlot != selected || live.none { it.slot == selected }) movingSlot = null
        panelDrag?.let {
            if (!presenting || externalTiles || it.original !in live || inputs.source(it.original.slot) !== it.source) panelDrag = null
        }
        val spatial = xr?.active == true || externalWorkspace
        workspaceBack.isEnabled = spatial
        val activePlane = planes.firstOrNull { it.slot == selected }
        preview.visibility = if (spatial) View.GONE else View.VISIBLE
        val flat = if (tiled) live else listOfNotNull(activePlane)
        val clarity = if (pictureClarityEnabled) pictureClarityLevels else null
        preview.update(RenderScene(if (spatial || !screenAvailable) emptyList() else flat, pictureClarity = clarity))
        if (planes.none { it.slot == enlarged }) enlarged = null
        val xrPlanes = if (screenAvailable && xr?.active == true) live.map { saved ->
            val panel = fullSpacePanel(saved)
            if (panel.slot == enlarged) panel.enlargedInPlace() else panel
        } else emptyList()
        xr?.update(xrPlanes, clarity)
        xr?.takeUnless { it.active }?.let { workspace ->
            val ratio = if (!tiled && layout.fitHomeWindow && slot.play?.hasRecentFrame() == true)
                pictureRatio(selected) else null
            workspace.preferHomeAspectRatio(ratio)
        }
        if (presenting) {
            val focused = enlarged
            val externalPlanes = when {
                !externalTiles -> live.map { plane ->
                    val drag = panelDrag?.takeIf { it.original.slot == plane.slot }
                    val positioned = drag?.resized ?: plane
                    if (plane.slot == focused && positioned == plane)
                        positioned.enlargedInPlace() else positioned
                }
                focused != null -> live.filter { it.slot == focused }
                else -> live
            }
            external.update(RenderScene(externalPlanes, spatial = !externalTiles, brightness = glassesSettings.brightness,
                pictureClarity = clarity, move = panelDrag?.move), tracked = trackingActive)
        }
        if (screenAvailable && (live.isNotEmpty() || spatial)) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        chrome.screens(planes.map { it.slot }, selected, planes.map { it.label }) { selected = it; redraw() }
        chrome.viewerLaunchers.visibility = if (xr?.available == true && xr?.active == false && pendingWorkspaceEntry == null)
            View.VISIBLE else View.GONE
        chrome.enlarge.visibility = if (spatial && inputs.source(selected) != null) View.VISIBLE else View.GONE
        chrome.enlarge.text = if (enlarged == selected) "Restore size" else "Enlarge"
        chrome.add.isEnabled = planes.size < INPUT_LIMIT
        chrome.connect.isEnabled = activePlane != null && inputs.hostAvailable &&
            slot.status != InputStatus.OPENING && slot.status != InputStatus.PERMISSION
        chrome.stop.isEnabled = activePlane != null && slot.status != InputStatus.EMPTY
        chrome.modes.isEnabled = slot.choices.isNotEmpty() && activePlane != null
        chrome.tile.visibility = if (spatial) View.GONE else View.VISIBLE
        chrome.tile.text = if (tiled) "Single feed" else "Tile feeds"
        val audioInput = (audio.selected ?: desiredAudioSlot)?.let { inputs.slots[it] }
        val audioName = audioInput?.index?.let(::displayName) ?: "Muted"
        val audioSource = "Audio source · $audioName"
        val workspaceAction = when {
            pendingWorkspaceEntry != null -> "Releasing other viewers’ inputs…"
            xr?.active == true -> "Return to Home Space"
            hasXr -> "Enter workspace"
            presenting -> "Glasses controls"
            external.awaitingModeDisplay -> "Select glasses display"
            externalWorkspace -> "Close external workspace"
            else -> "Open external workspace"
        }
        val play = slot.play
        val hasFrame = play?.hasRecentFrame() == true
        val source = when {
            !inputs.hostAvailable -> "USB capture is unavailable on this device."
            renderFailed && !spatial -> "OpenGL output unavailable."
            activePlane == null -> "Add a display to connect an input."
            play != null && !hasFrame -> "Waiting for a picture from the source · ${play.mode.label()}"
            play != null -> play.mode.label()
            else -> slot.status.label
        }
        val speed = play?.speed?.takeIf { it != UsbSpeed.UNKNOWN || developerTools }?.label()
        val mjpegSuggestion = slot.mjpegSuggestion
        chrome.status.text = listOfNotNull(source, speed, slot.detail, mjpegSuggestion).joinToString(" · ")
        val audioStatus = when {
            audioInput == null -> audio.status
            audio.status == "Muted · audio focus unavailable" -> "Tap ${getString(R.string.app_name)} to play audio from $audioName"
            audio.status != "Muted" -> audio.status
            planes.none { it.slot == audioInput.index } -> "This display was removed. Choose another audio source."
            audioInput.play == null -> "Waiting for a capture input on $audioName"
            audioInput.audioChoices.isEmpty() -> "This capture card has no supported audio."
            else -> "Waiting for a picture from $audioName"
        }
        val workspaceStatus = when {
            hasXr -> xr?.status.orEmpty()
            external.warning != null -> external.warning.orEmpty()
            external.isPresenting && trackingActive && trackerStatus == TrackingStatus.TRACKING -> "${external.status} · 3DoF tracking"
            external.isPresenting && trackingActive -> "${external.status} · tracking lost, holding last view"
            external.isPresenting && !externalTiles && trackerStatus == TrackingStatus.IDLE ->
                "${external.status} · fixed view"
            external.isPresenting -> "${external.status} · ${trackerStatus.label()}"
            external.targets.isNotEmpty() && external.status == "No external workspace open" -> "External display available"
            else -> external.status
        }
        val workspaceFirst = xr?.available == true && !spatial && inputs.devices.size > 1
        val captureSource = audioInput?.device?.let { "Capture input: ${inputs.name(it)}" }
        chrome.output(audioSource, listOfNotNull(captureSource, audioStatus).joinToString("\n"),
            workspaceAction, workspaceStatus, workspaceFirst)
        chrome.workspace.isEnabled = pendingWorkspaceEntry == null
        val showIdle = !presenting && (spatial || renderFailed || flat.none { inputs.slots[it.slot].play?.hasRecentFrame() == true })
        val idleTitle = when {
            spatial -> "Workspace controls"
            activePlane == null -> "No displays"
            tiled -> "Tiled view"
            else -> activePlane.label.ifBlank { "Display ${selected + 1}" }
        }
        val idleMessage = when {
            xr?.active == true && live.isNotEmpty() -> "$workspaceStatus\nGrab a window handle to move it or drag its border to resize."
            spatial -> workspaceStatus
            !inputs.hostAvailable || renderFailed || activePlane == null -> source
            mjpegSuggestion != null -> "$source. $mjpegSuggestion"
            slot.status == InputStatus.EMPTY && inputs.devices.isEmpty() -> getString(R.string.connect_capture_card)
            slot.status == InputStatus.EMPTY -> "Select a capture card to see its picture here."
            slot.status == InputStatus.DETACHED ->
                slot.detail ?: "Capture card disconnected. Reconnect the card, then select it again."
            slot.status == InputStatus.DENIED ->
                if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
                    "USB access was denied. Select the card again and allow access when Android asks."
                else "Camera access was denied. Allow Camera in this app’s Android permission settings, then select the card again."
            play != null && !hasFrame -> "Waiting for a picture. Check that your source is on and connected to the capture card."
            else -> source
        }
        val idleAction = when {
            spatial || !inputs.hostAvailable || renderFailed -> null
            activePlane == null -> chrome.add
            mjpegSuggestion != null -> chrome.modes
            chrome.connect.isEnabled && play == null -> chrome.connect
            else -> null
        }
        chrome.showIdle(showIdle, idleTitle, idleMessage, idleAction)
        chrome.updateLivePreview(screenAvailable && !spatial && !showIdle)
        val selectedName = activePlane?.let { it.label.ifBlank { "Display ${it.slot + 1}" } }
        trackpad.show(presenting, external.warning ?: when {
            live.isEmpty() -> "Use Controls to select a capture input."
            movingSlot != null -> "Moving $selectedName"
            selectedName != null -> "$selectedName · $workspaceStatus"
            else -> workspaceStatus
        }, spatial = !externalTiles, canMove = live.any { it.slot == selected }, moving = movingSlot != null)
        startSelectedAudio()
    }

    private fun tryDefaultInput() {
        if (initialInputDecided || pendingWorkspaceEntry != null || pairing.restoring || !screenAvailable || !hasWindowFocus()) return
        val slot = layout.visible.firstOrNull()?.slot ?: return
        val cards = availableCards(slot)
        if (!startupInventory.ready(cards.mapTo(mutableSetOf()) { it.connectionKey }, SystemClock.elapsedRealtime())) return
        initialInputDecided = true
        selected = slot
        val onlyCard = cards.singleOrNull()
        if (onlyCard != null) requestCapture(slot, onlyCard) else showCapturePicker(slot)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) startupInventory.reset()
        if (hasFocus) resumeFullSpaceIfReady()
        if (hasFocus && screenAvailable && ::audio.isInitialized && audio.status == "Muted · audio focus unavailable") {
            audio.mute()
            automaticAudioAttempt = null
            startSelectedAudio()
        }
    }

    private fun resumeFullSpaceIfReady() {
        val workspace = xr ?: return
        if (!restoreFullSpace || !visible || !screenAvailable || !workspace.available) return
        if (!workspace.active && !hasWindowFocus()) return
        restoreFullSpace = false
        workspace.restoreAfterSleep(true)
    }

    private fun otherDisplayUsing(slot: Int, device: UsbDevice) =
        inputs.slots.firstOrNull { it.index != slot && it.device?.deviceName == device.deviceName }

    private fun availableCards(slot: Int) = inputs.devices.filter { candidate ->
        pairing.owner(candidate.connectionKey) == null && otherDisplayUsing(slot, candidate) == null
    }

    private fun chooseCapture() {
        initialInputDecided = true
        showCapturePicker(selected)
    }

    private fun showCapturePicker(slot: Int) {
        captureDialog?.dismiss()
        inputs.rescan()
        val picker = CapturePicker(this) { key ->
            inputs.rescan()
            val card = availableCards(slot).firstOrNull { it.connectionKey == key }
            if (card != null && visible && screenAvailable) {
                captureDialog?.dismiss()
                requestCapture(slot, card)
            }
        }
        val refreshChoices = {
            val choices = inputs.devices.map { device ->
                val owner = otherDisplayUsing(slot, device)?.let { displayName(it.index) }
                    ?: pairing.owner(device.connectionKey)?.name
                val label = if (owner != null) "${inputs.name(device)} · In use by $owner" else inputs.name(device)
                CapturePicker.Choice(device.connectionKey, label,
                    device.connectionKey == inputs.slots[slot].device?.connectionKey, owner == null)
            }
            val hint = when {
                choices.isNotEmpty() -> "To use a card here, stop it on the display or in the viewer shown below."
                inputs.attachedDeviceCount > 0 -> "No USB video input found. Check the capture card’s USB data cable. Cards appear here automatically."
                else -> getString(R.string.connect_capture_card) + " Cards appear here automatically."
            }
            picker.update(choices, hint)
        }
        refreshChoices()
        val dialog = dialogs.panel("Capture for ${displayName(slot)}", picker, "Cancel")
        captureDialog = dialog
        updateCapturePicker = refreshChoices
        dialog.setOnDismissListener {
            if (captureDialog === dialog) {
                captureDialog = null
                updateCapturePicker = null
            }
        }
    }

    private fun resumeGrantedCapture() {
        val (slot, key) = pending ?: return
        if (!visible || !screenAvailable || checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        pending = null
        if (layout.visible.any { it.slot == slot }) selectPresentCard(slot, key)
    }

    private fun selectPresentCard(slot: Int, key: String) {
        inputs.rescan()
        val current = availableCards(slot).firstOrNull { it.connectionKey == key }
        if (current == null) showCapturePicker(slot) else inputs.select(slot, current)
    }

    private fun requestCapture(slot: Int, device: UsbDevice) {
        pairing.forget(slot)
        initialInputDecided = true
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            selectPresentCard(slot, device.connectionKey)
        } else {
            dialogs.message("Allow USB video capture",
                "Android requires camera access for ${inputs.name(device)}. Continue to use it for ${displayName(slot)}.") {
                pending = slot to device.connectionKey
                cameraAccess.launch(Manifest.permission.CAMERA)
            }
        }
    }

    private fun chooseMode(index: Int = selected) {
        val slot = inputs.slots[index]
        val advertised = slot.choices
        val title = getString(R.string.capture_format_resolution)
        if (advertised.isEmpty()) {
            dialogs.message(title, "No capture formats are available for Display ${index + 1}.")
            return
        }
        val current = slot.requested ?: slot.play?.mode
        val generation = slot.generation
        fun applyMode(mode: VideoMode?) {
            if (slot.generation == generation) inputs.selectMode(index, mode)
        }
        val formats = listOf(VideoFormat.YUY2, VideoFormat.MJPEG).filter { format -> advertised.any { it.format == format } }
        val selectedFormat = slot.requested?.let { formats.indexOf(it.format) + 1 } ?: 0
        val formatGuide = dialogs.body().apply {
            dialogs.note(this, getString(R.string.capture_format_yuy2_description))
            dialogs.note(this, getString(R.string.capture_format_mjpeg_description))
        }
        dialogs.picker(title, listOf("Automatic") + formats.map { it.name }, selectedFormat, footer = formatGuide) { choice ->
            if (slot.generation != generation) return@picker
            if (choice == 0) {
                applyMode(null)
                return@picker
            }
            val format = formats[choice - 1]
            val sizes = captureResolutions(advertised, format, current)
            dialogs.picker("${format.name} resolution", sizes.map { it.label }, sizes.indexOfFirst { current in it.modes }) resolution@{ size ->
                if (slot.generation != generation) return@resolution
                val selectedSize = sizes[size]
                dialogs.picker("${format.name} · ${selectedSize.label}", selectedSize.rateLabels,
                    selectedSize.modes.indexOf(current)) { rate -> applyMode(selectedSize.modes[rate]) }
            }
        }
    }

    private fun displayName(index: Int) = layout[index].label.ifBlank { "Display ${index + 1}" }

    private fun chooseAudio() {
        val sources = buildList<Int?> {
            add(0)
            add(null)
            for (plane in layout.visible) {
                val slot = inputs.slots[plane.slot]
                if (slot.index != 0 && slot.play != null && slot.device != null && slot.audioChoices.isNotEmpty()) add(slot.index)
            }
        }
        val choices = sources.map { index ->
            val name = when (index) {
                null -> "Muted"
                0 -> "${displayName(0)} (automatic)"
                else -> displayName(index)
            }
            val device = index?.let { inputs.slots[it].device }
            if (device == null) name else "$name · ${inputs.name(device)}"
        }
        if (!SHOW_AUDIO_RECOVERY_ACTIONS) {
            dialogs.picker("Audio source", choices, sources.indexOf(desiredAudioSlot)) { choice ->
                pairing.changeAudio(sources[choice])
            }
            return
        }
        val glassesControls = dialogs.body()
        val result = dialogs.note(glassesControls, "Retry pauses this card’s audio for 5 seconds. Video keeps playing.").apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        dialogs.action(glassesControls, "Retry glasses audio") {
            result.text = "Releasing card audio…"
            startSelectedAudio { message -> result.text = message }
        }
        val record = dialogs.action(glassesControls, "Try screen recording to restore audio") {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                requestRecoveryNotificationAccess()
            } else {
                recoveryMicrophone.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
        val recordingNote = dialogs.note(glassesControls, "").apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val observer = Observer<RecoveryStatus> { state ->
            record.isEnabled = !state.active
            recordingNote.text = state.message
        }
        val picker = dialogs.picker("Audio source", choices, sources.indexOf(desiredAudioSlot), footer = glassesControls) { choice ->
            pairing.changeAudio(sources[choice])
        }
        AudioRecoveryService.status.observe(this, observer)
        picker.setOnDismissListener { AudioRecoveryService.status.removeObserver(observer) }
    }

    private fun setAudioChoice(slot: Int?) {
        desiredAudioSlot = slot
        automaticAudioAttempt = null
        audio.mute()
        startSelectedAudio()
    }

    private fun startSelectedAudio(retryReport: ((String) -> Unit)? = null) {
        val slot = desiredAudioSlot?.let(inputs.slots::get)
        val session = slot?.play
        if (session == null) automaticAudioAttempt = null
        if (retryReport == null && (audio.selected != null || automaticAudioAttempt === session)) return
        val device = slot?.device
        val mode = slot?.audioChoices?.firstOrNull()
        if (!screenAvailable || session == null || !session.hasRecentFrame() || device == null || mode == null) {
            retryReport?.invoke("Select a display with live video and supported USB audio first.")
            return
        }
        if (!inputs.stillGranted(device)) {
            retryReport?.invoke("USB audio access unavailable.")
            return
        }
        automaticAudioAttempt = session
        if (retryReport == null) audio.choose(slot.index, device, mode)
        else audio.retryGlassesAudio(slot.index, device, mode, retryReport)
    }

    private fun applyLayout(setup: ViewerSetup) {
        pending = null
        initialInputDecided = true
        enlarged = null
        tiled = setup.tiled
        selected = layout.visible.firstOrNull()?.slot ?: 0
    }

    private fun workspaceMenu() {
        xr?.let { workspace ->
            when {
                !workspace.available -> dialogs.message("Android XR", workspace.status)
                workspace.active -> {
                    restoreFullSpace = false
                    leaveWorkspace()
                }
                else -> confirmWorkspaceEntry({ if (workspace.available) null else workspace.status }) {
                    restoreFullSpace = false
                    if (!workspace.active) workspace.toggle()
                }
            }
            return
        }
        external.waitingModeSession?.let { session ->
            val choices = external.targets.filter { it.flags and Display.FLAG_SECURE != 0 && it.state != Display.STATE_OFF }
            if (choices.isEmpty()) {
                dialogs.message("Glasses display unavailable", "Wait for the glasses to reconnect, then select their display.")
            } else dialogs.picker("Select glasses display", choices.map { it.name }) { index ->
                if (screenAvailable && external.waitingModeSession == session &&
                    !external.resumeModeDisplay(session, choices[index])) {
                    dialogs.message("Glasses display unavailable", "The display or its tracking connection changed.")
                }
            }
            return
        }
        if (!external.isPresenting && external.hasSleepTarget) {
            leaveWorkspace()
            return
        }
        if (external.isPresenting) {
            val opened = external.pointer ?: return
            val adapters = tracking.supportedDevices()
            val actions = mutableListOf<Pair<String, () -> Unit>>()
            actions.add(GlassesDisplaySettings.TITLE to { glassesSettings.show() })
            if (!externalTiles) actions.add("Recenter" to ::recenterExternal)
            actions.add((if (externalTiles) "Use spatial layout" else "Use tiled view") to {
                externalTiles = !externalTiles
                enlarged = null
                redraw()
            })
            for (adapter in adapters) {
                val name = xrealGlasses(adapter)?.label ?: adapter.productName ?: "USB glasses"
                actions.add("Track $name" to {
                    externalTiles = false
                    redraw()
                    tracking.start(adapter)
                })
            }
            if (trackerStatus != TrackingStatus.IDLE) actions.add("Turn off head tracking" to { tracking.stop() })
            actions.add("Close external workspace" to ::leaveWorkspace)
            val dialog = dialogs.picker("Glasses controls", actions.map { it.first }) { index ->
                if (screenAvailable && external.pointer === opened) actions[index].second()
            }
            glassesControls = opened to dialog
            dialog.setOnDismissListener { if (glassesControls?.second === dialog) glassesControls = null }
        } else {
            val targets = external.targets
            if (targets.isEmpty()) dialogs.message("External display unavailable", "Connect glasses or a display through a compatible Android video output.")
            else dialogs.picker("External display", targets.map { it.name }) { index ->
                val display = targets[index]
                confirmWorkspaceEntry({
                    when {
                        !display.isValid || display.state == Display.STATE_OFF -> "The selected display is unavailable."
                        display.flags and Display.FLAG_SECURE == 0 -> "This display does not advertise secure surfaces."
                        else -> null
                    }
                }) { external.show(display) }
            }
        }
    }

    private fun showViewerDownload(viewerName: String) {
        val releasesUrl = "https://github.com/informalTechCode/screendock-xr/releases"
        dialogs.confirm("Viewer unavailable", "Install the matching $viewerName APK to open this viewer.", "Download") {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(releasesUrl)).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                // Resolve a browser without matching a GitHub app link.
                selector = Intent(Intent.ACTION_VIEW, Uri.parse("https:")).addCategory(Intent.CATEGORY_BROWSABLE)
            }
            try {
                startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                dialogs.message("Browser unavailable", "Open $releasesUrl on a device with a browser to download the APK.")
            }
        }
    }

    private fun confirmWorkspaceEntry(unavailable: () -> String?, enter: () -> Unit) {
        fun canEnter(): Boolean {
            if (ending || !visible || !screenAvailable) return false
            val reason = unavailable() ?: return true
            dialogs.message("Workspace unavailable", reason)
            return false
        }
        if (pendingWorkspaceEntry != null || workspaceConfirmation?.isShowing == true || !canEnter()) return
        val dialog = dialogs.confirm(getString(R.string.enter_workspace_question),
            getString(R.string.workspace_handoff, pairing.peers.joinToString(" and ") { it.name }),
            getString(R.string.enter_workspace)) {
            if (!canEnter()) return@confirm
            pendingWorkspaceEntry = enter
            redraw()
            pairing.closeOtherViewersForWorkspace { failed ->
                if (pendingWorkspaceEntry !== enter) return@closeOtherViewersForWorkspace
                pendingWorkspaceEntry = null
                redraw()
                if (canEnter()) {
                    if (failed.isEmpty()) enter()
                    else dialogs.message("Workspace unavailable", getString(R.string.workspace_handoff_failed, failed.joinToString(", ")))
                }
            }
        }
        workspaceConfirmation = dialog
        dialog.setOnDismissListener { if (workspaceConfirmation === dialog) workspaceConfirmation = null }
    }

    private fun toggleEnlarged(index: Int) {
        enlarged = if (enlarged == index) null else index
        redraw()
    }

    private fun recenterExternal() {
        panelDrag = null
        tracking.recenter()
        val live = layout.visible.filter { inputs.source(it.slot) != null }
        if (live.isNotEmpty()) layout.update(curvedRow(live))
        external.pointer?.position = PointerPosition(.5f, .5f)
        redraw()
    }

    private fun externalPanelGesture(gesture: PanelGesture) {
        val pointer = external.pointer ?: return
        val index = pointer.hits.slotAt(pointer.position) ?: return
        if (!screenAvailable || inputs.source(index) == null || layout.visible.none { it.slot == index }) return
        openPanelAction(index, gesture)
    }

    private fun grabPanel(handleOnly: Boolean): Boolean {
        if (!screenAvailable || externalTiles || external.warning != null) return false
        val pointer = external.pointer ?: return false
        val hits = pointer.hits
        val slot = movingSlot ?: hits.slotAt(pointer.position) ?: return false
        val source = inputs.source(slot) ?: return false
        val plane = layout.visible.firstOrNull { it.slot == slot } ?: return false
        val handle = when {
            movingSlot != null -> PanelHandle.MOVE
            handleOnly -> hits.handleAt(pointer.position) ?: return false
            else -> PanelHandle.MOVE
        }
        val visual = if (slot == enlarged) plane.enlargedInPlace() else plane
        val point = if (movingSlot != null) PointerPosition(.5f, .5f) else pointer.position
        val anchor = (if (handle == PanelHandle.RESIZE) hits.positionOnPlane(point, visual)
            else hits.aroundViewer(point, plane.distance)) ?: return false
        selected = slot
        val drag = PanelDrag(plane, source, handle, anchor, visual, point)
        panelDrag = drag
        // Move screen is explicit. For ordinary taps and holds wait for the drag threshold.
        if (movingSlot != null) {
            drag.move = PanelMove(slot, anchor, point)
            redraw()
        }
        return true
    }

    private fun slideTrackpad(dx: Float, dy: Float) {
        val pointer = external.pointer ?: return
        if (movingSlot == null) pointer.position = pointer.position.offset(dx, dy)
        val drag = panelDrag ?: return
        // Relative strokes in Move screen start at the view center, even if the selected panel is offscreen.
        drag.point = if (movingSlot != null) PointerPosition(drag.point.x + dx, drag.point.y + dy) else pointer.position
        when (drag.handle) {
            PanelHandle.MOVE -> drag.move = PanelMove(drag.original.slot, drag.anchor, drag.point)
            PanelHandle.RESIZE -> {
                val position = pointer.hits.positionOnPlane(drag.point, drag.visual) ?: return
                drag.resized = resizeFromCorner(drag.visual, position.first - drag.anchor.first, drag.anchor.second - position.second)
            }
        }
        redraw()
    }

    private fun resizeFromCorner(plane: Plane, dx: Float, dy: Float): Plane {
        val original = plane.size
        val size = if (plane.locked) {
            val scale = 1f + (dx * original.width + dy * original.height) /
                (original.width * original.width + original.height * original.height)
            val limited = scale.coerceIn(MIN_PANEL_SIZE / minOf(original.width, original.height),
                MAX_PANEL_SIZE / maxOf(original.width, original.height))
            Size(original.width * limited, original.height * limited)
        } else Size((original.width + dx).coerceIn(MIN_PANEL_SIZE, MAX_PANEL_SIZE),
            (original.height + dy).coerceIn(MIN_PANEL_SIZE, MAX_PANEL_SIZE))
        val halfWidth = (size.width - original.width) / 2f
        val radians = Math.toRadians(plane.yaw.toDouble())
        return plane.copy(x = plane.x + kotlin.math.cos(radians).toFloat() * halfWidth,
            y = plane.y - (size.height - original.height) / 2f,
            depth = plane.depth + kotlin.math.sin(radians).toFloat() * halfWidth, size = size).bounded()
    }

    private fun releasePanel(save: Boolean) {
        val drag = panelDrag ?: return
        panelDrag = null
        val pointer = external.pointer
        if (save && screenAvailable && pointer != null && !externalTiles && external.warning == null &&
            inputs.source(drag.original.slot) === drag.source &&
            layout.visible.any { it == drag.original }) {
            val placed = drag.move?.position(drag.original, pointer.hits) ?: drag.resized
            if (placed != null && placed != drag.original) {
                if (drag.handle == PanelHandle.RESIZE && enlarged == drag.original.slot) enlarged = null
                layout.update(placed)
            }
        }
        redraw()
    }

    private fun handlePanelGesture(index: Int, gesture: PanelGesture, point: PanelPoint) {
        if (!visible || !screenAvailable || ending || xr?.active != true || inputs.source(index) == null ||
            layout.visible.none { it.slot == index }) return
        openPanelAction(index, gesture, point)
    }

    private fun openPanelAction(index: Int, gesture: PanelGesture, point: PanelPoint? = null) {
        selected = index
        chrome.closeMenu()
        dialogs.dismissCurrent()
        if (gesture == PanelGesture.DOUBLE_TAP) {
            toggleEnlarged(index)
            return
        }
        redraw()
        if (point != null) xr?.placeSettingsAt(index, point, quick = gesture == PanelGesture.LONG_PRESS)
        if (gesture == PanelGesture.TAP) layoutMenu(index)
        else {
            dialogs.picker("Display ${index + 1} quick settings",
                listOf("Brightness", "Aspect ratio", "Rotate picture", getString(R.string.capture_format_resolution))) {
                when (it) {
                    0 -> brightness(index)
                    1 -> pictureFraming(index)
                    2 -> pictureRotation(index)
                    3 -> chooseMode(index)
                }
            }
        }
    }

    private fun layoutMenu(index: Int = selected) {
        val pane = dialogs.body()
        lateinit var dialog: AlertDialog
        fun option(title: String, open: () -> Unit) = dialogs.action(pane, title) {
            dialog.dismiss()
            open()
        }
        val hasDisplay = layout.visible.any { it.slot == index }
        val spatial = xr?.active == true || (external.isPresenting && !externalTiles)
        dialogs.section(pane, getString(R.string.viewer_display_settings))
        option(getString(R.string.picture_clarity)) { showPictureClarity(index) }
        if (hasDisplay) {
            val name = displayName(index)
            dialogs.section(pane, getString(R.string.selected_display_settings, name))
            option("Picture framing") { pictureFraming(index) }
            option("Rotate picture") { pictureRotation(index) }
            option("Picture brightness") { brightness(index) }
            option(getString(R.string.capture_format_resolution)) { chooseMode(index) }
                .isEnabled = inputs.slots[index].choices.isNotEmpty()
            option("Name input") {
                dialogs.name("Name input", layout[index].label) {
                    layout.update(layout[index].copy(label = it))
                    redraw()
                }
            }
            if (spatial) {
                option("Move, resize and angle") { editPlane(index) }
                if (xr?.active != true || !layout.matchFullSpaceCapture) option("Fit window to source") {
                    val plane = layout[index]
                    val fitted = pictureRatio(index)?.let { Aspect.fitWindow(plane.size, it) }
                    if (fitted == null) {
                        dialogs.message("Fit window to source", "Connect a live input with an aspect ratio that fits the panel limits.")
                    } else {
                        layout.update(plane.copy(size = fitted))
                        redraw()
                    }
                }
            } else if (xr?.available == true && !tiled) {
                val title = if (layout.fitHomeWindow) "Allow free window resizing" else "Fit window to source"
                option(title) {
                    layout.fitHomeWindow = !layout.fitHomeWindow
                    redraw()
                }
            }
            option("Remove $name") {
                dialogs.confirm("Remove $name?", "This removes $name from the current layout and stops its input.", "Remove display") {
                    pairing.forget(index)
                    if (pending?.first == index) pending = null
                    layout.remove(index)
                    if (selected == index) {
                        val remaining = layout.visible
                        selected = remaining.firstOrNull { it.slot > index }?.slot ?: remaining.lastOrNull()?.slot ?: 0
                    }
                    inputs.stop(index)
                    redraw()
                }
            }
        }
        if (spatial || external.isPresenting) {
            dialogs.section(pane, getString(R.string.workspace_display_settings))
            if (xr?.active == true) {
                dialogs.toggle(pane, "Match panels to capture aspect ratio", layout.matchFullSpaceCapture) { enabled ->
                    layout.matchFullSpaceCapture = enabled
                    redraw()
                }
            }
            if (spatial) {
                option("Arrange in a row") { layout.arrange(Arrangement.ROW); redraw() }
                option("Arrange in a stack") { layout.arrange(Arrangement.STACK); redraw() }
                option("Recenter") { if (external.isPresenting) recenterExternal() else xr?.recenter() }
            }
            if (external.isPresenting) option(GlassesDisplaySettings.TITLE) { glassesSettings.show() }
        }
        dialog = dialogs.panel(getString(R.string.display_settings), pane, onBack = chrome::showMenu)
    }

    private fun editPlane(index: Int) {
        enlarged = null
        val content = dialogs.body()
        val initial = layout[index]
        val matchCapture = xr?.active == true && layout.matchFullSpaceCapture
        fun modify(change: (Plane) -> Plane) {
            layout.update(change(layout[index]))
            redraw()
        }
        dialogs.stepper(content, "Around you", "Left", "Right") { modify { p -> p.orbit(5f * it) } }
        dialogs.stepper(content, "Vertical", "Down", "Up") { modify { p -> p.copy(y = p.y + .12f * it) } }
        dialogs.stepper(content, "Distance", "Closer", "Farther") { modify { p -> p.atDistance(p.distance + .15f * it) } }
        dialogs.stepper(content, "Angle", "Left", "Right") { modify { p -> p.turned(5f * it) } }
        fun resize(horizontal: Boolean, step: Int) = modify { saved ->
            val shown = if (matchCapture) fullSpacePanel(saved) else saved
            val size = shown.size
            val ratio = size.width / size.height
            val next = if (horizontal) {
                val width = (size.width + .10f * step).coerceIn(MIN_PANEL_SIZE, MAX_PANEL_SIZE)
                Size(width, if (shown.locked) width / ratio else size.height)
            } else {
                val height = (size.height + .10f * step).coerceIn(MIN_PANEL_SIZE, MAX_PANEL_SIZE)
                Size(if (shown.locked) height * ratio else size.width, height)
            }
            if (next.width in MIN_PANEL_SIZE..MAX_PANEL_SIZE && next.height in MIN_PANEL_SIZE..MAX_PANEL_SIZE)
                saved.copy(size = next) else saved
        }
        dialogs.stepper(content, "Width", "Smaller", "Larger") { resize(horizontal = true, it) }
        dialogs.stepper(content, "Height", "Smaller", "Larger") { resize(horizontal = false, it) }
        if (!matchCapture) dialogs.toggle(content, "Lock aspect when resizing", initial.locked) { locked ->
            modify { p -> p.copy(locked = locked) }
        }
        dialogs.panel("Place Display ${index + 1}", content)
    }

    private fun sourceRatio(index: Int): Float? = inputs.source(index)?.acquire()?.use {
        Aspect.ratio(it.width, it.height, it.pixelAspect, it.rotation)
    } ?: inputs.slots[index].play?.mode?.let { Aspect.ratio(it.width, it.height, it.pixelAspect) }

    private fun fullSpacePanel(plane: Plane): Plane {
        if (!layout.matchFullSpaceCapture) return plane
        val ratio = sourceRatio(plane.slot)?.let(plane::pictureRatio) ?: return plane
        return plane.copy(size = Aspect.capturePanel(plane.size, ratio), locked = true)
    }

    private fun pictureRatio(index: Int) = sourceRatio(index)?.let(layout[index]::pictureRatio)

    private fun pictureFraming(index: Int) {
        val modes = PictureFraming.entries
        val choices = modes.map {
            when (it) {
                PictureFraming.FULL -> "Full frame"
                PictureFraming.PORTRAIT -> "Portrait crop · flip aspect ratio"
                PictureFraming.TALL_PHONE -> "Tall phone crop · 9:20"
            }
        }
        dialogs.picker("Picture framing", choices, modes.indexOf(layout[index].framing)) { choice ->
            val plane = layout[index]
            val framing = modes[choice]
            if (framing == plane.framing) return@picker
            updatePicture(plane.copy(framing = framing), resize = true)
        }
    }

    private fun pictureRotation(index: Int) {
        val rotations = PictureRotation.entries
        val choices = rotations.map {
            when (it) {
                PictureRotation.NONE -> "0° · Original"
                PictureRotation.RIGHT -> "90° clockwise"
                PictureRotation.HALF_TURN -> "180°"
                PictureRotation.LEFT -> "90° counterclockwise"
            }
        }
        dialogs.picker("Rotate picture", choices, rotations.indexOf(layout[index].pictureRotation)) { choice ->
            val plane = layout[index]
            val rotation = rotations[choice]
            if (rotation == plane.pictureRotation) return@picker
            val updated = plane.copy(pictureRotation = rotation)
            val source = sourceRatio(index) ?: 16f / 9f
            val resize = plane.pictureRatio(source) != updated.pictureRatio(source)
            updatePicture(updated, resize, source)
        }
    }

    private fun updatePicture(plane: Plane, resize: Boolean, source: Float = sourceRatio(plane.slot) ?: 16f / 9f) {
        val size = if (resize) {
            val ratio = plane.pictureRatio(source)
            // Preserve the longest edge when the picture changes shape.
            val edge = maxOf(plane.size.width, plane.size.height)
            if (ratio < 1f) Size(edge * ratio, edge) else Size(edge, edge / ratio)
        } else plane.size
        layout.update(plane.copy(size = size))
        redraw()
    }

    private fun brightness(index: Int) {
        dialogs.brightness(layout[index].brightness) { value ->
            layout.update(layout[index].copy(brightness = value))
            redraw()
        }
    }

    private fun showPictureClarity(index: Int) {
        val pane = dialogs.body()
        val levels = pictureClarityLevels
        lateinit var sharpness: SeekBar
        lateinit var shadowContrast: SeekBar
        dialogs.toggle(pane, getString(R.string.picture_clarity), pictureClarityEnabled) { enabled ->
            pictureClarityEnabled = enabled
            sharpness.isEnabled = enabled
            shadowContrast.isEnabled = enabled
            redraw()
        }
        dialogs.note(pane, getString(R.string.picture_clarity_description))
        sharpness = dialogs.percentageSlider(pane, getString(R.string.picture_sharpness), levels.sharpness, large = true) { value ->
            viewerPreferences.edit { putInt("picture_sharpness", value) }
            redraw()
        }.apply { isEnabled = pictureClarityEnabled }
        shadowContrast = dialogs.percentageSlider(pane, getString(R.string.picture_shadow_contrast), levels.shadowContrast, large = true) { value ->
            viewerPreferences.edit { putInt("picture_shadow_contrast", value) }
            redraw()
        }.apply { isEnabled = pictureClarityEnabled }
        dialogs.panel(getString(R.string.picture_clarity), pane, onBack = { layoutMenu(index) })
    }

    private fun showSettings() {
        val pane = dialogs.body()
        lateinit var dialog: AlertDialog
        dialogs.action(pane, getString(R.string.help)) {
            dialog.dismiss()
            dialogs.help(::showSettings)
        }
        dialogs.toggle(pane, getString(R.string.mix_with_other_apps), audio.mixWithOtherApps) { enabled ->
            viewerPreferences.edit().putBoolean("mix_with_other_apps", enabled).apply()
            audio.mixWithOtherApps = enabled
            setAudioChoice(desiredAudioSlot)
        }
        if (hasXr) {
            dialogs.toggle(pane, getString(R.string.recenter_head_direction), headTrackingEnabled) { enabled ->
                if (enabled && checkSelfPermission(HEAD_TRACKING_PERMISSION) != PackageManager.PERMISSION_GRANTED) {
                    dialog.dismiss()
                    requestHeadTracking.launch(HEAD_TRACKING_PERMISSION)
                } else setHeadTrackingEnabled(enabled)
            }
            dialogs.note(pane, getString(R.string.recenter_head_direction_description))
        }
        val advanced = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun showTools(enabled: Boolean) {
            advanced.removeAllViews()
            if (!enabled) return
            dialogs.section(advanced, getString(R.string.screen_capture))
            dialogs.toggle(advanced, getString(R.string.allow_screen_recording), allowScreenRecording) { allowed ->
                viewerPreferences.edit { putBoolean("allow_screen_recording", allowed) }
                applyScreenRecording()
            }
            dialogs.note(advanced, getString(R.string.screen_recording_explanation))
            val index = selected
            if (layout.visible.any { it.slot == index }) {
                dialogs.section(advanced, "Display ${index + 1}")
                dialogs.action(advanced, "Check input") { dialog.dismiss(); inputCheck.show(index, ::showSettings) }
                dialogs.action(advanced, "Capture statistics") { dialog.dismiss(); captureStatistics(index) }
            }
            dialogs.section(advanced, "Capture tuning")
            dialogs.toggle(advanced, "Allow a small audio alignment buffer", audio.preferLipSync) { audio.preferLipSync = it }
        }
        dialogs.toggle(pane, getString(R.string.developer_tools), developerTools) { enabled ->
            val revokeRecording = !enabled && allowScreenRecording
            viewerPreferences.edit {
                putBoolean("developer_tools", enabled)
                if (!enabled) remove("allow_screen_recording")
            }
            if (revokeRecording) applyScreenRecording()
            showTools(enabled)
            redraw()
        }
        pane.addView(advanced)
        showTools(developerTools)
        dialog = dialogs.panel(getString(R.string.settings), pane, onBack = chrome::showMenu)
    }

    private fun captureStatistics(index: Int) {
        val session = inputs.slots[index].play
        val pane = dialogs.body()
        dialogs.section(pane, "Display ${index + 1}")
        val details = dialogs.group(pane)
        dialogs.metric(details, "Connection", session?.speed?.label() ?: "Unknown")
        session?.statistics()?.let { stats ->
            dialogs.metric(details, "Complete frames", stats.assembledFrames.toString())
            dialogs.metric(details, "Decoded frames", stats.decodedFrames.toString())
            dialogs.metric(details, "Transport errors", stats.transportErrors.toString())
            dialogs.metric(details, "Stale drops", stats.staleFrameDrops.toString())
            dialogs.metric(details, "Clock confidence", stats.clockConfidence.toString())
            dialogs.metric(details, "Clock drift", "${stats.driftPpm} ppm")
            dialogs.metric(details, "Capture buffers", "${stats.reservedBytes / 1024} KiB")
        }
        if (audio.selected == index) {
            dialogs.metric(details, "Audio underruns", audio.statistics.underruns.toString())
            dialogs.metric(details, "USB audio signal", if (audio.statistics.signalPresent) "Detected" else "Quiet")
        }
        dialogs.note(pane, "USB 3 requires a compatible card, cable, hub and host.")
        if (session?.kernelHandoff == true) dialogs.note(pane, "Android passed the selected video interface to ${getString(R.string.app_name)}.")
        dialogs.panel("Capture statistics", pane, onBack = ::showSettings)
    }

    private fun TrackingStatus.label() = when (this) {
        TrackingStatus.IDLE -> "Display-only"
        TrackingStatus.PERMISSION_REQUIRED -> "Waiting for USB tracking access"
        TrackingStatus.PERMISSION_DENIED -> "USB tracking access denied"
        TrackingStatus.CONNECTING, TrackingStatus.WAITING_FOR_POSE -> "Waiting for glasses pose"
        TrackingStatus.TRACKING -> "Display-only · optical profile unavailable"
        TrackingStatus.TRACKING_LOST -> "Tracking lost"
        TrackingStatus.BUSY_OR_UNAVAILABLE -> "Tracking busy or unavailable"
        TrackingStatus.XREAL_LINK_UNAVAILABLE -> "XREAL USB Ethernet unavailable. Check your cable or dock."
    }
}
