// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.capture

import android.Manifest
import android.annotation.SuppressLint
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
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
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
    STOPPED("Stopped. Select the card to restart."),
    DENIED("USB capture access denied"),
    UNSUPPORTED("No supported MJPEG or YUY2 modes"),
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
        internal var requireExactMode = false
        internal var attemptedMode: VideoMode? = null
        internal var trial: ModeTrial? = null
        internal var trialMessage: String? = null
        var play: UvcSession? = null
            internal set
        var detail: String? = null
            internal set
        @Volatile var generation = 0
            internal set
        internal var permissionIntent: PendingIntent? = null
        internal val worker = Executors.newSingleThreadExecutor { Thread(it, "ScreenDock XR input ${index + 1}") }
        internal var workerSession: UvcSession? = null
    }

    private val usb = context.getSystemService(UsbManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val ui = Handler(Looper.getMainLooper())
    private val sources = AtomicReferenceArray<RenderSource?>(INPUT_LIMIT)
    private val permissionAction = context.packageName + ".USB_INPUT_PERMISSION." + UUID.randomUUID()
    private val warned = mutableSetOf<String>()
    private var lastToast = 0L
    @Volatile private var visible = false
    private var destroyed = false
    private val prefs = context.getSharedPreferences("capture_modes", Context.MODE_PRIVATE)
    var preferText: Boolean = prefs.getBoolean("prefer_text", false)
        set(value) {
            field = value
            prefs.edit().putBoolean("prefer_text", value).apply()
        }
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
            if (slot.generation != intent.getIntExtra("generation", -1) || slot.status != InputStatus.PERMISSION) return
            val device = slot.device ?: return
            slot.permissionIntent?.cancel()
            slot.permissionIntent = null
            if (usb?.hasPermission(device) == true && connected(device) && cameraAllowed()) open(slot)
            else stopUnavailable(slot, device)
        }
    }

    private val events = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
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

    fun show() { visible = true }

    fun setupNotice(index: Int, message: String) {
        slots[index].detail = message
        changed()
    }

    /** Invoked after the slot workers have processed all operations queued before this call. */
    fun afterReleases(ready: () -> Unit) {
        if (destroyed) return
        val remaining = AtomicInteger(slots.size)
        for (slot in slots) slot.worker.execute {
            if (remaining.decrementAndGet() == 0) ui.post { if (!destroyed) ready() }
        }
    }

    fun hide() {
        if (!visible) return
        visible = false
        for (slot in slots) {
            if (slot.device != null && (slot.trial != null || slot.status in setOf(InputStatus.ACTIVE, InputStatus.OPENING, InputStatus.PERMISSION))) {
                stop(slot.index, InputStatus.STOPPED)
            }
        }
    }

    fun name(device: UsbDevice): String {
        val choice = devices.indexOfFirst { it.deviceName == device.deviceName } + 1
        val deviceLabel = device.productName?.take(60)?.filterNot(Char::isISOControl)?.trim()
        return if (!deviceLabel.isNullOrBlank()) "USB $choice · $deviceLabel" else "USB capture card $choice"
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
                               requireExactMode: Boolean = trial != null, descriptor: VideoMode? = null) {
        if (!visible || !cameraAllowed() || !connected(device)) return
        if (slots.any { it.index != index && it.device?.deviceName == device.deviceName }) return
        val slot = slots[index]
        stop(index)
        slot.device = device
        slot.preference = preference
        slot.openingMode = openingMode
        slot.descriptorChoice = descriptor
        slot.trial = trial
        slot.requireExactMode = requireExactMode
        if (usb?.hasPermission(device) == true) {
            open(slot)
        } else {
            slot.status = InputStatus.PERMISSION
            val intent = Intent(permissionAction).setPackage(context.packageName)
                .putExtra("slot", index).putExtra("generation", slot.generation)
            // The result only wakes this slot. Recheck Android's actual grant and the current attachment.
            val pending = PendingIntent.getBroadcast(context, index, intent,
                PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE)
            slot.permissionIntent = pending
            try {
                usb?.requestPermission(device, pending)
            } catch (_: SecurityException) {
                pending.cancel()
                slot.permissionIntent = null
                slot.status = InputStatus.DENIED
            }
            changed()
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
        if (slot.trial != null || slot.status !in setOf(InputStatus.ACTIVE, InputStatus.ERROR, InputStatus.BUSY)) return null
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
        slot.generation++
        ui.removeCallbacksAndMessages(slot)
        slot.permissionIntent?.cancel()
        slot.permissionIntent = null
        slot.trial = null
        slot.trialMessage = null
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
        slot.status = status
        changed()
    }

    fun rescan() {
        val attached = if (hostAvailable) requireNotNull(usb).deviceList.values else emptyList()
        attachedDeviceCount = attached.size
        devices = UvcCapture.devices(attached)
        val names = devices.mapTo(mutableSetOf()) { it.deviceName }
        warned.retainAll(names)
        for (slot in slots) {
            val device = slot.device ?: continue
            when {
                devices.none { it.connectionKey == device.connectionKey } -> stop(slot.index, InputStatus.DETACHED)
                slot.play != null && !stillGranted(device) -> stop(slot.index, InputStatus.DENIED)
                slot.play?.let { play -> slot.trial?.needsRollback(SystemClock.elapsedRealtime(),
                    play.hasDecodedFrame(), play.failure != null) } == true -> restoreMode(slot.index, automatic = true)
                slot.play?.failure != null -> {
                    val failure = slot.play?.failure
                    val successfulTrial = slot.trial
                    stop(slot.index, InputStatus.ERROR)
                    slot.trial = successfulTrial
                    slot.detail = failure
                }
            }
        }
        changed()
    }

    fun stillGranted(device: UsbDevice): Boolean =
        visible && cameraAllowed() && usb?.hasPermission(device) == true && connected(device)

    private fun cameraAllowed() = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun connected(device: UsbDevice): Boolean {
        val current = usb?.deviceList?.get(device.deviceName)
        return current?.connectionKey == device.connectionKey
    }

    private fun stopUnavailable(slot: Slot, device: UsbDevice) {
        stop(slot.index, if (connected(device)) InputStatus.DENIED else InputStatus.DETACHED)
    }

    private fun open(slot: Slot, retriesUsed: Int = 0) {
        val device = slot.device ?: return
        val generation = slot.generation
        val requested = slot.openingMode
        val descriptor = slot.descriptorChoice
        val strict = slot.requireExactMode
        val concurrent = slots.count { it.device != null }
        val preferText = preferText
        val thermal = power?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE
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
                val automatic = if (preferText && thermal < PowerManager.THERMAL_STATUS_SEVERE) {
                    choices.filter { it.width <= 1920 && it.height <= 1080 && it.frameRate <= 31 }
                        .maxWithOrNull(compareBy<VideoMode> { it.width * it.height }.thenBy { it.frameRate })
                } else null
                val exact = descriptor?.takeIf { it in choices } ?: choices.firstOrNull { ModePreference.from(it) == requested }
                val mode = if (strict) exact else exact ?: automatic
                    ?: UvcCapture.balanced(choices, if (thermal >= PowerManager.THERMAL_STATUS_SEVERE) INPUT_LIMIT else concurrent)
                attempted = mode
                if (requested != null && exact == null) detail = if (strict) "Requested mode is unavailable." else "Saved mode unavailable. Using automatic."
                if (mode != null) {
                    if (slot.generation != generation || !visible) return@execute
                    result = UvcCapture.open(connection, mode, allowKernelHandoff = true)
                    slot.workerSession = result
                    status = InputStatus.ACTIVE
                } else status = InputStatus.UNSUPPORTED
            } catch (_: SecurityException) {
                status = InputStatus.DENIED
            } catch (_: OutOfMemoryError) {
                status = InputStatus.ERROR
                detail = captureError(12).message
            } catch (error: UsbStreamException) {
                status = if (error.error in listOf(1, 13)) InputStatus.DENIED else InputStatus.BUSY
                detail = error.message
                retryDelay = usbOpenRetryDelay(error.error, retriesUsed)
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
                            if (stillGranted(device)) open(slot, retriesUsed + 1)
                            else stopUnavailable(slot, device)
                        }
                    }, slot, delay)
                    return@post
                }
                slot.choices = choices
                slot.attemptedMode = attempted
                slot.requested = attempted?.takeIf { ModePreference.from(it) == slot.preference }
                slot.audioChoices = audio
                slot.play = opened
                slot.status = status
                slot.detail = detail
                if (opened != null) {
                    sources.set(slot.index, RenderSource(opened::latest))
                    notifySpeed(device, opened.speed)
                } else if (slot.trial != null && status in setOf(InputStatus.BUSY, InputStatus.ERROR, InputStatus.UNSUPPORTED)) {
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

internal fun usbOpenRetryDelay(error: Int, retriesUsed: Int): Long? {
    // Linux EIO, EAGAIN, EPROTO and ETIMEDOUT can occur while a newly enumerated device settles.
    if (error !in setOf(5, 11, 71, 110)) return null
    return when (retriesUsed) {
        0 -> 500L
        1 -> 1_500L
        else -> null
    }
}
