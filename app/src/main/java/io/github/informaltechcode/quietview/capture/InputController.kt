// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.capture

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.os.UserManager
import android.widget.Toast
import io.github.informaltechcode.quietview.geometry.INPUT_LIMIT
import io.github.informaltechcode.quietview.render.FrameAccess
import io.github.informaltechcode.quietview.render.RenderSource
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReferenceArray

enum class InputStatus(val label: String) {
    EMPTY("Choose a capture card"),
    PERMISSION("Waiting for USB access"),
    OPENING("Negotiating video"),
    ACTIVE("Capture open"),
    DETACHED("Capture card disconnected"),
    PAUSED("Waiting for the selected capture card"),
    DENIED("USB capture access denied"),
    UNSUPPORTED("No supported MJPEG or YUY2 modes"),
    BANDWIDTH("Insufficient USB bandwidth for this video mode"),
    BUSY("Capture interface busy or unavailable"),
    ERROR("Capture stopped after a transport error"),
}

class InputController(
    private val context: Context,
    private val changed: () -> Unit,
    private val beforeStop: (Int) -> Unit,
) : FrameAccess, AutoCloseable {
    class Slot internal constructor(val index: Int) {
        var device: UsbDevice? = null
            internal set
        var status = InputStatus.EMPTY
            internal set
        var choices: List<VideoMode> = emptyList()
            internal set
        var audioChoices: List<AudioMode> = emptyList()
            internal set
        var requested: VideoMode? = null
            internal set
        var preference: ModePreference? = null
            internal set
        internal var openingMode: ModePreference? = null
        internal var descriptorChoice: VideoMode? = null
        internal var startupRetry: StartupAttempt? = null
        internal var requireExactMode = false
        internal var attemptedMode: VideoMode? = null
        internal var awaitingFirstFrame: StartupAttempt? = null
        internal var firstFrameDeadline = 0L
        internal var trial: ModeTrial? = null
        internal var trialMessage: String? = null
        var play: UvcSession? = null
            internal set
        var detail: String? = null
            internal set
        internal val mjpegSuggestion: String? get() =
            if ((status == InputStatus.ERROR || status == InputStatus.BANDWIDTH) &&
                attemptedMode?.format == VideoFormat.YUY2 && choices.any { it.format == VideoFormat.MJPEG }
            ) "Try MJPEG in Capture format & resolution. It can use less USB bandwidth than YUY2." else null
        @Volatile var generation = 0
            internal set
        internal var permissionIntent: PendingIntent? = null
        internal var permissionLease: UsbPromptLease? = null
            private set
        internal var permissionDeadline = 0L

        internal fun tryAcquirePermissionLease(address: String): Boolean {
            if (permissionLease != null) return false
            permissionLease = UsbPromptLease.tryAcquire(address)
            return permissionLease != null
        }

        internal fun releasePermissionRequest(afterResult: Handler? = null) {
            permissionIntent?.cancel()
            permissionIntent = null
            permissionDeadline = 0L
            val lease = permissionLease ?: return
            permissionLease = null
            // SystemUI can deliver the result just before its single-top dialog finishes.
            // Capture this exact socket so a delayed close cannot release a newer request.
            if (afterResult == null) lease.close() else afterResult.postDelayed(lease::close, 500L)
        }

        internal var cardIdentity: CaptureCardIdentity? = null
        internal var verifyingReconnect: ReconnectInput? = null
        internal val worker = Executors.newSingleThreadExecutor { Thread(it, "ScreenDock XR input ${index + 1}") }
        internal var workerSession: UvcSession? = null
    }

    private val usb = context.getSystemService(UsbManager::class.java)
    private val ui = Handler(Looper.getMainLooper())
    private val sources = AtomicReferenceArray<RenderSource?>(INPUT_LIMIT)
    private val permissionAction = context.packageName + ".USB_INPUT_PERMISSION." + UUID.randomUUID()
    private val permissionAddress = Process.myUserHandle().let { user ->
        val serial = context.getSystemService(UserManager::class.java)?.getSerialNumberForUser(user)
        UsbPromptLease.address(context.packageName, serial?.takeIf { it >= 0 } ?: user.hashCode().toLong())
    }
    private val warned = mutableSetOf<String>()
    private val paused = mutableMapOf<Int, ResumeInput>()
    private val disconnected = mutableMapOf<Int, ReconnectInput>()
    private data class AttachmentPort(val granted: Boolean, val path: String?)
    private val attachmentPorts = mutableMapOf<String, AttachmentPort>()
    private val reconnectInventory = StableCaptureInventory()
    private var resumeDeadline = 0L
    private var lastToast = 0L
    @Volatile private var visible = false
    private var destroyed = false
    val slots = List(INPUT_LIMIT, ::Slot)
    val hostAvailable = context.packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST) && usb != null
    var devices: List<UsbDevice> = emptyList()
        private set
    var attachedDeviceCount = 0
        private set

    private val permissions = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != permissionAction || !visible) return
            val slot = slots.getOrNull(intent.getIntExtra("slot", -1)) ?: return
            if (slot.generation != intent.getIntExtra("generation", -1) || slot.status != InputStatus.PERMISSION ||
                slot.permissionIntent == null) return
            val device = slot.device ?: return
            slot.releasePermissionRequest(afterResult = ui)
            if (stillGranted(device)) openGranted(slot, device)
            else stopUnavailable(slot, device)
        }
    }

    private val events = object : BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == UsbManager.ACTION_USB_DEVICE_DETACHED) {
                val key = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)?.connectionKey
                if (key != null) {
                    attachmentPorts.remove(key)
                    for ((index, waiting) in disconnected.toMap()) {
                        disconnected[index] = waiting.forgetAttachment(key)
                    }
                    for (slot in slots) {
                        slot.verifyingReconnect = slot.verifyingReconnect?.forgetAttachment(key)
                        val resume = paused[slot.index]
                        val verifying = resume?.verifying?.forgetAttachment(key)
                        if (resume != null && verifying !== resume.verifying) {
                            paused[slot.index] = resume.copy(verifying = verifying)
                        }
                        if (resume != null && resume.attachment == key) {
                            val waiting = verifying ?: resume.reconnect()
                            if (waiting != null) waitForReconnect(slot, waiting) else stop(slot.index, InputStatus.DETACHED)
                        } else if (visible && slot.device?.connectionKey == key) {
                            detach(slot)
                        }
                    }
                }
            }
            if (visible) rescan()
        }
    }

    init {
        register(permissions, IntentFilter(permissionAction), false)
        register(events, IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }, true)
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun register(receiver: BroadcastReceiver, filter: IntentFilter, exported: Boolean) {
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, if (exported) Context.RECEIVER_EXPORTED else Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter)
        }
    }

    override fun source(slot: Int): RenderSource? = sources.get(slot)

    fun show() {
        if (visible || destroyed) return
        visible = true
        if (paused.isNotEmpty()) {
            // Some USB hosts need a few inventory polls after waking their hub.
            resumeDeadline = SystemClock.elapsedRealtime() + 5_000L
            rescan()
        }
    }

    internal fun saveState(): Bundle = Bundle().apply {
        for (slot in slots) {
            if (slot.verifyingReconnect != null || paused[slot.index]?.verifying != null) continue
            val assignment = paused[slot.index] ?: resumeInput(slot) ?: continue
            putBundle(slot.index.toString(), assignment.toBundle())
        }
    }

    internal fun restoreState(state: Bundle?) {
        if (state == null) return
        for (slot in slots) {
            val row = state.getBundle(slot.index.toString()) ?: continue
            val attachment = row.getString("attachment") ?: continue
            paused[slot.index] = ResumeInput(attachment, row.mode("preference"), row.mode("mode"))
            slot.status = InputStatus.PAUSED
        }
    }

    private fun resumeInput(slot: Slot): ResumeInput? {
        if (slot.status != InputStatus.ACTIVE && slot.status != InputStatus.OPENING && slot.status != InputStatus.PERMISSION) return null
        val assignment = currentAssignment(slot) ?: return null
        return if (slot.status == InputStatus.PERMISSION && slot.permissionIntent == null)
            assignment.copy(queuedPermission = true) else assignment
    }

    private fun currentAssignment(slot: Slot): ResumeInput? {
        val key = slot.device?.connectionKey ?: return null
        // An interrupted diagnostic trial goes back to the user's previous setting.
        val trial = slot.trial
        return if (trial != null) ResumeInput(key, trial.originalPreference, ModePreference.from(trial.original), slot.cardIdentity)
        else ResumeInput(key, slot.preference, slot.play?.mode?.let(ModePreference::from) ?: slot.openingMode,
            slot.cardIdentity, slot.verifyingReconnect)
    }

    fun setupNotice(index: Int, message: String) {
        slots[index].detail = message
        changed()
    }

    /** Invoked after the slot workers have processed all operations queued before this call. */
    fun afterReleases(evenIfDestroyed: Boolean = false, ready: () -> Unit) {
        if (destroyed) return
        val remaining = AtomicInteger(slots.size)
        for (slot in slots) slot.worker.execute {
            if (remaining.decrementAndGet() == 0) ui.post { if (!destroyed || evenIfDestroyed) ready() }
        }
    }

    fun hide() {
        if (!visible) return
        visible = false
        reconnectInventory.reset()
        for (slot in slots) {
            val assignment = resumeInput(slot) ?: continue
            stop(slot.index, InputStatus.PAUSED)
            paused[slot.index] = assignment
        }
    }

    fun name(device: UsbDevice): String {
        val choice = devices.indexOfFirst { it.deviceName == device.deviceName } + 1
        val deviceLabel = device.productName?.take(60)?.filterNot(Char::isISOControl)?.trim()
        val label = if (!deviceLabel.isNullOrBlank()) "USB $choice · $deviceLabel" else "USB capture card $choice"
        if (devices.count { it.vendorId == device.vendorId && it.productId == device.productId } > 1) {
            portOf(device)?.let { return "$label · port ${it.substringAfterLast('/')}" }
        }
        return label
    }

    fun select(index: Int, device: UsbDevice) {
        val slot = slots[index]
        if (slot.device?.connectionKey == device.connectionKey) {
            startSelection(index, device, slot.preference, descriptor = slot.requested)
        } else select(index, device, null)
    }

    fun select(index: Int, device: UsbDevice, preferredMode: ModePreference?) =
        startSelection(index, device, preferredMode)

    private fun startSelection(index: Int, device: UsbDevice, preference: ModePreference?,
                               openingMode: ModePreference? = preference, trial: ModeTrial? = null,
                               requireExactMode: Boolean = trial != null, descriptor: VideoMode? = null,
                               startupRetry: StartupAttempt? = null, reconnect: ReconnectInput? = null) {
        if (!visible || !cameraAllowed() || !connected(device)) return
        if (slots.any { it.index != index && it.device?.deviceName == device.deviceName }) return
        val slot = slots[index]
        val previousIdentity = slot.cardIdentity.takeIf { slot.device?.connectionKey == device.connectionKey }
        stop(index)
        slot.device = device
        slot.cardIdentity = reconnect?.identity ?: previousIdentity
        slot.verifyingReconnect = reconnect
        slot.preference = preference
        slot.openingMode = openingMode
        slot.descriptorChoice = descriptor
        slot.startupRetry = startupRetry
        slot.trial = trial
        slot.requireExactMode = requireExactMode
        if (usb?.hasPermission(device) == true) {
            openGranted(slot, device)
        } else {
            slot.status = InputStatus.PERMISSION
            pollPermission(slot, device)
            changed()
        }
    }

    private fun pollPermission(slot: Slot, device: UsbDevice) {
        val manager = usb ?: return
        if (!visible || !cameraAllowed() || !connected(device)) {
            stopUnavailable(slot, device)
            return
        }
        if (manager.hasPermission(device)) {
            slot.releasePermissionRequest(afterResult = ui)
            slot.detail = null
            openGranted(slot, device)
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (slot.permissionIntent != null) {
            // Foreground focus has returned when our Android dialog is gone. A silent return
            // ends this attempt; queuing the same request again could override a denial.
            if (now >= slot.permissionDeadline && (context as? Activity)?.hasWindowFocus() == true) {
                slot.releasePermissionRequest(afterResult = ui)
                stopUnavailable(slot, device)
                setupNotice(slot.index, "Android did not return a USB access result. Select the input to try again.")
            }
            return
        }
        if (!slot.tryAcquirePermissionLease(permissionAddress)) {
            slot.detail = "Waiting for another viewer’s USB access prompt"
            return
        }
        slot.detail = null
        try {
            val intent = Intent(permissionAction).setPackage(context.packageName)
                .putExtra("slot", slot.index).putExtra("generation", slot.generation)
            val pending = PendingIntent.getBroadcast(context, slot.index, intent,
                PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE)
            slot.permissionIntent = pending
            slot.permissionDeadline = now + 30_000L
            manager.requestPermission(device, pending)
        } catch (_: RuntimeException) {
            slot.releasePermissionRequest()
            stopUnavailable(slot, device)
        }
    }

    fun selectMode(index: Int, mode: VideoMode?) {
        val slot = slots[index]
        val device = slot.device ?: return
        if (mode != null && mode !in slot.choices) return
        startSelection(index, device, mode?.let(ModePreference::from), descriptor = mode)
    }

    internal fun suggestedMode(index: Int): VideoMode? {
        val slot = slots[index]
        if (slot.trial != null || slot.status !in setOf(InputStatus.ACTIVE, InputStatus.ERROR, InputStatus.BUSY, InputStatus.BANDWIDTH)) return null
        return slot.attemptedMode?.let { lowerBandwidthMode(it, slot.choices) }
    }

    internal fun tryMode(index: Int, candidate: VideoMode) {
        val slot = slots[index]
        val device = slot.device ?: return
        val previous = slot.attemptedMode ?: return
        if (candidate != suggestedMode(index) || !stillGranted(device)) return
        startSelection(index, device, ModePreference.from(candidate),
            trial = ModeTrial(previous, slot.preference), descriptor = candidate)
    }

    internal fun restoreMode(index: Int, automatic: Boolean = false) {
        val slot = slots[index]
        val trial = slot.trial ?: return
        val device = slot.device ?: return
        slot.trial = null
        if (!stillGranted(device)) return
        startSelection(index, device, trial.originalPreference, ModePreference.from(trial.original),
            requireExactMode = true, descriptor = trial.original)
        slot.trialMessage = if (automatic) "Trial failed. Requested the previous mode." else "Requested the previous mode."
    }

    internal fun hasUsbPermission(device: UsbDevice?) = device != null && usb?.hasPermission(device) == true

    fun stop(index: Int, status: InputStatus = InputStatus.EMPTY) {
        val slot = slots[index]
        paused.remove(index)
        disconnected.remove(index)
        slot.verifyingReconnect = null
        slot.generation++
        ui.removeCallbacksAndMessages(slot)
        slot.releasePermissionRequest()
        slot.trial = null
        slot.trialMessage = null
        slot.awaitingFirstFrame = null
        slot.startupRetry = null
        beforeStop(index)
        sources.set(index, null)
        slot.worker.execute { closeSession(slot) }
        slot.play = null
        slot.detail = null
        slot.audioChoices = emptyList()
        if (status == InputStatus.EMPTY || status == InputStatus.DETACHED) {
            slot.device = null
            slot.choices = emptyList()
            slot.requested = null
            slot.preference = null
            slot.openingMode = null
            slot.descriptorChoice = null
            slot.attemptedMode = null
        }
        if (status == InputStatus.EMPTY || status == InputStatus.DETACHED || status == InputStatus.DENIED)
            slot.cardIdentity = null
        slot.status = status
        changed()
    }

    fun rescan() {
        val attached = if (hostAvailable) requireNotNull(usb).deviceList.values else emptyList()
        attachedDeviceCount = attached.size
        devices = UvcCapture.devices(attached)
        attachmentPorts.keys.retainAll(devices.mapTo(mutableSetOf()) { it.connectionKey })
        val names = devices.mapTo(mutableSetOf()) { it.deviceName }
        warned.retainAll(names)
        for (slot in slots) {
            val resume = if (visible) paused[slot.index] else null
            if (resume != null) {
                val device = devices.firstOrNull { it.connectionKey == resume.attachment }
                if (device == null) {
                    if (SystemClock.elapsedRealtime() < resumeDeadline) continue
                    val reconnect = resume.verifying ?: resume.reconnect()
                    if (reconnect == null) stop(slot.index, InputStatus.DETACHED) else waitForReconnect(slot, reconnect)
                } else {
                    paused.remove(slot.index)
                    slot.device = device
                    slot.cardIdentity = resume.identity
                    val waiting = resume.verifying ?: resume.reconnect()
                    slot.verifyingReconnect = waiting
                    slot.preference = resume.preference
                    slot.openingMode = resume.mode
                    slot.descriptorChoice = null
                    slot.requireExactMode = false
                    if (stillGranted(device)) openGranted(slot, device, resuming = true)
                    else if (resume.queuedPermission && cameraAllowed()) {
                        slot.status = InputStatus.PERMISSION
                        pollPermission(slot, device)
                    }
                    else if (waiting != null) waitForReconnect(slot, waiting)
                    else stopUnavailable(slot, device)
                }
                continue
            }
            val device = slot.device ?: continue
            val play = slot.play
            val fallback = slot.awaitingFirstFrame?.let { attempt ->
                when {
                    play == null || play.hasDecodedFrame() -> { slot.awaitingFirstFrame = null; null }
                    play.failure != null || SystemClock.elapsedRealtime() >= slot.firstFrameDeadline -> {
                        slot.awaitingFirstFrame = null
                        attempt.next(slot.choices, play.failureCode ?: 110)
                    }
                    else -> null
                }
            }
            when {
                devices.none { it.connectionKey == device.connectionKey } ||
                    play?.failureCode == 19 || play?.failureCode == 108 -> detach(slot)
                visible && slot.status == InputStatus.PERMISSION -> pollPermission(slot, device)
                slot.play != null && !stillGranted(device) -> stop(slot.index, InputStatus.DENIED)
                slot.play?.let { play -> slot.trial?.needsRollback(SystemClock.elapsedRealtime(),
                    play.hasDecodedFrame(), play.failure != null) } == true -> restoreMode(slot.index, automatic = true)
                fallback != null && play != null -> {
                    val next = fallback.mode
                    startSelection(slot.index, device, slot.preference, ModePreference.from(next),
                        descriptor = next, startupRetry = fallback)
                    slot.detail = "${play.mode.format} delivered no video. Trying ${next.width} × ${next.height} ${next.format}."
                }
                slot.play?.failure != null -> {
                    val failure = play?.failure
                    val successfulTrial = slot.trial
                    slot.openingMode = play?.mode?.let(ModePreference::from)
                    stop(slot.index, InputStatus.ERROR)
                    slot.trial = successfulTrial
                    slot.detail = failure
                }
            }
            slot.cardIdentity?.let { identity ->
                if (slot.verifyingReconnect == null && slot.status == InputStatus.ACTIVE) {
                    val siblings = modelCards(identity)
                    if (siblings.size > 1 && (identity.serialHistory != CaptureSerialHistory.DUPLICATED ||
                            siblings.size > identity.maxModelCount)) {
                        slot.cardIdentity = identity.observeModel(siblings.map(::grantedSerial))
                    }
                }
            }
        }
        changed()
    }

    private fun modelCards(identity: CaptureCardIdentity) =
        devices.filter { identity.matchesModel(it.vendorId, it.productId) }

    private fun grantedSerial(device: UsbDevice): String? {
        if (!stillGranted(device)) return null
        return try { device.serialNumber?.trim()?.takeIf { it.isNotEmpty() } } catch (_: SecurityException) { null }
    }

    private fun openGranted(slot: Slot, device: UsbDevice, resuming: Boolean = slot.verifyingReconnect != null) {
        val reconnect = slot.verifyingReconnect
        val serial = grantedSerial(device)
        // A hub reset can reuse the same bus address for the other copy of a card.
        // Read this attachment again after its grant before opening either streaming interface.
        attachmentPorts.remove(device.connectionKey)
        val port = portOf(device)
        val previous = reconnect?.identity ?: slot.cardIdentity
        val identity = previous ?: CaptureCardIdentity(device.vendorId, device.productId, serial, false)
        val siblings = modelCards(identity)
        val missingSerialProof = identity.serial != null && serial == null && (port == null || port != identity.portPath)
        if (reconnect != null && (missingSerialProof ||
                identity.returningCard(siblings, ::grantedSerial, ::portOf, allowUnverifiedPort = false)?.connectionKey != device.connectionKey)) {
            waitForReconnect(slot, reconnect.copy(rejected = reconnect.rejected + device.connectionKey))
            slot.detail = "Waiting for the capture card assigned to this display"
            changed()
            return
        }
        slot.cardIdentity = identity.copy(serial = serial ?: identity.serial, portPath = port)
            .observeModel(siblings.map(::grantedSerial))
        slot.verifyingReconnect = null
        open(slot, resuming = resuming)
    }

    private fun portOf(device: UsbDevice): String? {
        val key = device.connectionKey
        val granted = usb?.hasPermission(device) == true && visible && cameraAllowed()
        attachmentPorts[key]?.let { if (it.granted == granted) return it.path }
        val port = if (granted) UsbPortTopology.portPath(usb, device)
            else UsbPortTopology.attachedPort(device)
        attachmentPorts[key] = AttachmentPort(granted, port)
        return port
    }

    private fun detach(slot: Slot) {
        val resume = currentAssignment(slot)
        val assignment = resume?.verifying ?: resume?.reconnect()
        if (assignment != null && visible) waitForReconnect(slot, assignment) else stop(slot.index, InputStatus.DETACHED)
    }

    private fun waitForReconnect(slot: Slot, assignment: ReconnectInput) {
        if (disconnected.isEmpty()) reconnectInventory.reset()
        stop(slot.index, InputStatus.DETACHED)
        disconnected[slot.index] = assignment
        slot.detail = "Waiting for the capture card to reconnect"
        changed()
    }

    internal fun reconnectCards(canUse: (Int, UsbDevice) -> Boolean) {
        if (!visible || disconnected.isEmpty() || !cameraAllowed()) return
        val ready = reconnectInventory.ready(devices.mapTo(mutableSetOf()) { it.connectionKey }, SystemClock.elapsedRealtime())
        for ((index, waiting) in disconnected.toMap()) {
            val matches = modelCards(waiting.identity)
            if (!ready) continue
            val identity = waiting.identity.observeModel(matches.map(::grantedSerial), assigned = false)
            val assignment = waiting.copy(identity = identity, rejected = waiting.rejected.intersect(matches.map { it.connectionKey }.toSet()))
            disconnected[index] = assignment
            val identified = identity.returningCard(matches, ::grantedSerial, ::portOf)
            // Some Android builds reveal hub topology only on an authorized USB descriptor.
            // Android can prompt for each matching candidate once. openGranted verifies the
            // port before capture starts, including when two viewers are looking at the same twin.
            val device = identified ?: matches.firstOrNull { candidate ->
                identity.portPath != null && candidate.connectionKey !in assignment.rejected &&
                    !stillGranted(candidate) && portOf(candidate) == null && canUse(index, candidate)
            }
            val message = when {
                matches.isEmpty() -> "Waiting for the capture card to reconnect"
                device == null || device.connectionKey in assignment.rejected -> "Select the input to confirm which capture card to use"
                !canUse(index, device) -> "Waiting for the capture card to become available"
                !stillGranted(device) && slots.any { it.status == InputStatus.PERMISSION } ->
                    "Waiting for the current USB access prompt"
                else -> {
                    startSelection(index, device, assignment.preference, assignment.mode, reconnect = assignment)
                    continue
                }
            }
            val slot = slots[index]
            if (slot.detail != message) setupNotice(index, message)
        }
    }

    fun stillGranted(device: UsbDevice): Boolean =
        visible && cameraAllowed() && usb?.hasPermission(device) == true && connected(device)

    private fun cameraAllowed() = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun connected(device: UsbDevice): Boolean {
        val current = usb?.deviceList?.get(device.deviceName)
        return current?.connectionKey == device.connectionKey
    }

    private fun stopUnavailable(slot: Slot, device: UsbDevice) {
        val waiting = slot.verifyingReconnect
        when {
            !connected(device) -> detach(slot)
            waiting == null -> stop(slot.index, InputStatus.DENIED)
            else -> {
                waitForReconnect(slot, waiting.copy(rejected = waiting.rejected + device.connectionKey))
                setupNotice(slot.index, "USB access was declined. Select the input to try this card again.")
            }
        }
    }

    private fun open(slot: Slot, retriesUsed: Int = 0, resuming: Boolean = false) {
        val device = slot.device ?: return
        val generation = slot.generation
        val requested = slot.openingMode
        val preference = slot.preference
        val descriptor = slot.descriptorChoice
        val strict = slot.requireExactMode
        val startupRetry = slot.startupRetry
        slot.status = InputStatus.OPENING
        changed()
        slot.worker.execute {
            closeSession(slot)
            if (slot.generation != generation || !visible) return@execute
            var result: UvcSession? = null
            var attempted: VideoMode? = null
            var choices: List<VideoMode> = emptyList()
            var audio: List<AudioMode> = emptyList()
            var status = InputStatus.BUSY
            var detail: String? = null
            var awaitingFirstFrame: StartupAttempt? = null
            var retryDelay: Long? = null
            var connection: UsbDeviceConnection? = null
            try {
                if (!stillGranted(device)) throw SecurityException()
                connection = usb?.openDevice(device)
                    ?: throw UsbStreamException(11, "Android could not open the selected capture card.")
                val configuration = activeConfiguration(connection)
                val descriptors = connection.rawDescriptors?.takeIf { it.isNotEmpty() }
                    ?: throw UsbStreamException(5, "Android could not read the capture card’s USB descriptors.")
                choices = UvcDescriptors.parse(descriptors, configuration)
                if (choices.isNotEmpty()) audio = UacDescriptors.parse(descriptors, configuration)
                val available = startupRetry?.available(choices) ?: choices
                val exact = descriptor?.takeIf { it in available } ?: requested?.let { available.firstOrNull(it::matches) }
                val mode = if (strict) exact else exact ?: UvcDescriptors.automaticMode(available)
                attempted = mode
                if (requested != null && exact == null) detail = if (strict) "Requested mode is unavailable." else "Saved mode unavailable. Using automatic."
                if (mode != null) {
                    val automatic = !strict && (startupRetry != null || preference == null || exact == null)
                    var attempt = startupRetry?.copy(mode = mode) ?: StartupAttempt(mode)
                    while (true) {
                        if (slot.generation != generation || !visible) return@execute
                        if (!stillGranted(device)) throw SecurityException()
                        attempted = attempt.mode
                        try {
                            result = UvcCapture.open(connection, attempt.mode, allowKernelHandoff = true)
                            if (automatic) awaitingFirstFrame = attempt
                            break
                        } catch (error: UsbStreamException) {
                            val next = if (automatic) attempt.next(choices, error.error) else null
                            if (next == null) throw error
                            detail = if (next.stage == StartupStage.OTHER_FORMAT) "${attempt.mode.format} could not start. Automatic switched to ${next.mode.format}."
                                else "Automatic switched to 1080p due to USB bandwidth."
                            attempt = next
                        }
                    }
                    slot.workerSession = result
                    status = InputStatus.ACTIVE
                } else status = InputStatus.UNSUPPORTED
            } catch (_: SecurityException) {
                status = InputStatus.DENIED
            } catch (_: OutOfMemoryError) {
                status = InputStatus.ERROR
                detail = captureError(12).message
            } catch (error: UsbStreamException) {
                status = when (error.error) {
                    1, 13 -> InputStatus.DENIED
                    USB_BANDWIDTH_ERROR -> InputStatus.BANDWIDTH
                    else -> InputStatus.BUSY
                }
                detail = error.message.takeUnless { status == InputStatus.BANDWIDTH }
                retryDelay = usbOpenRetryDelay(error.error, retriesUsed, resuming)
            } catch (_: Exception) {
                status = InputStatus.BUSY
            } finally {
                if (result == null) connection?.close()
            }
            val opened = result
            val delay = retryDelay
            ui.post {
                if (generation != slot.generation || !visible || destroyed || !stillGranted(device)) {
                    if (opened != null && !slot.worker.isShutdown) {
                        slot.worker.execute { if (slot.workerSession === opened) closeSession(slot) }
                    }
                    if (generation == slot.generation && visible && !destroyed) stopUnavailable(slot, device)
                    return@post
                }
                if (delay != null) {
                    slot.detail = "Waiting for the capture card to finish connecting"
                    changed()
                    ui.postDelayed({
                        if (slot.generation == generation && visible) {
                            if (stillGranted(device)) open(slot, retriesUsed + 1, resuming)
                            else stopUnavailable(slot, device)
                        }
                    }, slot, delay)
                    return@post
                }
                slot.choices = choices
                slot.attemptedMode = attempted
                slot.requested = attempted?.takeIf { slot.preference?.matches(it) == true }
                if (opened != null && slot.requested != null) slot.preference = ModePreference.from(opened.mode)
                slot.audioChoices = audio
                slot.play = opened
                slot.awaitingFirstFrame = awaitingFirstFrame
                slot.firstFrameDeadline = SystemClock.elapsedRealtime() + 5_000L
                slot.status = status
                slot.detail = detail
                if (opened != null) {
                    sources.set(slot.index, RenderSource(opened::latest))
                    notifySpeed(device, opened.speed)
                } else if (slot.trial != null && status in setOf(
                    InputStatus.BUSY, InputStatus.ERROR, InputStatus.UNSUPPORTED, InputStatus.BANDWIDTH,
                )) {
                    restoreMode(slot.index, automatic = true)
                    return@post
                } else {
                    slot.trial = null
                }
                changed()
            }
        }
    }

    private fun notifySpeed(device: UsbDevice, speed: UsbSpeed) {
        if (speed != UsbSpeed.HIGH || !warned.add(device.deviceName)) return
        val now = System.nanoTime()
        if (now - lastToast < 3_000_000_000L) return
        lastToast = now
        Toast.makeText(context, "USB 2 link. USB 3 may improve quality/FPS with compatible hardware.", Toast.LENGTH_SHORT).show()
    }

    private fun closeSession(slot: Slot) {
        slot.workerSession?.let {
            it.close()
            it.awaitStopped()
        }
        slot.workerSession = null
    }

    override fun close() {
        hide()
        destroyed = true
        context.unregisterReceiver(permissions)
        context.unregisterReceiver(events)
        for (slot in slots) slot.worker.shutdown()
    }
}

/** Task state contains only the transient attachment key and mode identities. */
private data class ResumeInput(
    val attachment: String,
    val preference: ModePreference?,
    val mode: ModePreference?,
    val identity: CaptureCardIdentity? = null,
    val verifying: ReconnectInput? = null,
    val queuedPermission: Boolean = false,
) {
    fun reconnect() = identity?.let { ReconnectInput(it, preference, mode) }

    fun toBundle() = Bundle().apply {
        putString("attachment", attachment)
        putMode("preference", preference)
        putMode("mode", mode)
    }
}

internal data class ReconnectInput(
    val identity: CaptureCardIdentity,
    val preference: ModePreference?,
    val mode: ModePreference?,
    val rejected: Set<String> = emptySet(),
) {
    fun forgetAttachment(key: String) = if (key in rejected) copy(rejected = rejected - key) else this
}

private fun Bundle.putMode(key: String, mode: ModePreference?) {
    if (mode == null) return
    val identity = intArrayOf(mode.format.ordinal, mode.width, mode.height, mode.interval100ns)
    putIntArray(key, mode.pixelAspect?.let { identity + it.toBits() } ?: identity)
}

private fun Bundle.mode(key: String): ModePreference? {
    val data = getIntArray(key)?.takeIf { it.size in 4..5 } ?: return null
    val format = VideoFormat.entries.getOrNull(data[0]) ?: return null
    val aspect = data.getOrNull(4)?.let { Float.fromBits(it) }
    if (aspect != null && (!aspect.isFinite() || aspect <= 0f)) return null
    return ModePreference(format, data[1], data[2], data[3], aspect)
}

/** Errors which may be specific to the format, payload size or endpoint negotiation. */
internal fun modeStartupError(error: Int): Boolean = error in setOf(5, 12, 22, USB_BANDWIDTH_ERROR, 32, 34, 71, 75, 110)

internal fun preferredStartupFallback(alternate: VideoMode?, hd: VideoMode?): VideoMode? {
    if (alternate == null || hd == null) return hd ?: alternate
    return if (alternate.width.toLong() * alternate.height > hd.width.toLong() * hd.height) alternate else hd
}

/** Keep a bandwidth downshift in bounds and never return to a format that failed startup. */
internal fun startupModesAfterFallback(modes: List<VideoMode>, selected: VideoMode, restrictFormat: Boolean): List<VideoMode> =
    modes.filter { it.width <= selected.width && it.height <= selected.height && (!restrictFormat || it.format == selected.format) }

/** Keep the same retry history across negotiation errors and a stream that never delivers a picture. */
internal enum class StartupStage { INITIAL, OTHER_FORMAT, FULL_HD }

internal data class StartupAttempt(val mode: VideoMode, val stage: StartupStage = StartupStage.INITIAL, val deferredHd: VideoMode? = null) {
    fun available(modes: List<VideoMode>) = if (stage == StartupStage.INITIAL) modes
        else startupModesAfterFallback(modes, mode, restrictFormat = stage == StartupStage.OTHER_FORMAT)

    fun next(modes: List<VideoMode>, error: Int): StartupAttempt? {
        if (!modeStartupError(error)) return null
        val alternate = UvcDescriptors.automaticMode(available(modes).filter { it.format != mode.format })
        val hd = deferredHd?.let { previous -> modes.firstOrNull(ModePreference.from(previous)::matches) }
            ?: UvcDescriptors.automaticBandwidthFallback(mode, modes, error, automatic = true)
        val next = preferredStartupFallback(alternate, hd) ?: return null
        // At a new bandwidth tier, both formats are untried. A format retry stays in the other format.
        return if (next == hd) StartupAttempt(next, StartupStage.FULL_HD)
            else StartupAttempt(next, StartupStage.OTHER_FORMAT, hd)
    }
}

internal fun usbOpenRetryDelay(error: Int, retriesUsed: Int, resuming: Boolean = false): Long? {
    // Linux EIO, EAGAIN, EPROTO and ETIMEDOUT can occur while a newly enumerated device settles.
    // A recreated Activity can also see EBUSY briefly while its predecessor releases the stream.
    if (error !in setOf(5, 11, 71, 110) && !(resuming && error == 16)) return null
    return when (retriesUsed) {
        0 -> 500L
        1 -> 1_500L
        else -> null
    }
}
