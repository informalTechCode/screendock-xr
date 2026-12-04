// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.tracking

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import io.github.informaltechcode.quietview.capture.connectionKey
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Explicitly selected headset sensor. Create, start, stop, and close on the main thread. */
class GlassesTracking(context: Context, private val onStatus: (TrackingStatus) -> Unit) : AutoCloseable {
    private val app = context.applicationContext
    private val manager = app.getSystemService(UsbManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val worker = ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(1),
        { work -> Thread(work, "ScreenDock XR glasses sensor") },
        ThreadPoolExecutor.DiscardOldestPolicy(),
    )
    private val permissionAction = "${app.packageName}.GLASSES_USB.${UUID.randomUUID()}"
    private data class Permit(val id: Int, val device: UsbDevice, val callback: PendingIntent)
    private data class DisplayProfile(
        val mode: GlassesDisplayMode,
        val verticalFov: Float,
        val confirmedNanos: Long,
        val stereoHeight: Int?,
    )
    private var pending: Permit? = null
    private var closed = false
    @Volatile private var generation = 0
    @Volatile private var timeline = PoseTimeline()
    @Volatile private var profile: DisplayProfile? = null
    private val auraConnection = AtomicReference<AuraEthernet?>()
    @Volatile private var auraInput: AuraInputControl? = null
    private var currentStatus = TrackingStatus.IDLE
    internal var selectedAttachment: String? = null
        private set
    private data class BrightnessRequest(val session: Int, val level: Int, val done: (Boolean) -> Unit)
    private val requestedRokidBrightness = AtomicReference<BrightnessRequest?>()
    private var knownRokidBrightness: RokidBrightness? = null

    private val permission = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != permissionAction) return
            val request = pending ?: return
            if (request.id != generation || intent.getIntExtra(EXTRA_GENERATION, -1) != request.id) return
            pending = null
            val usb = manager ?: return
            val attached = usb.deviceList[request.device.deviceName]
            if (attached?.deviceId == request.device.deviceId && usb.hasPermission(attached)) {
                connect(request.id, attached)
            } else {
                status(TrackingStatus.PERMISSION_DENIED)
            }
        }
    }

    init {
        registerPermissionReceiver()
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun registerPermissionReceiver() {
        val filter = IntentFilter(permissionAction)
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(permission, filter, Context.RECEIVER_NOT_EXPORTED)
        else app.registerReceiver(permission, filter)
    }

    fun supportedDevices(): List<UsbDevice> = manager?.deviceList?.values.orEmpty().filter { device ->
        isAura(device) || driverFor(device)?.let { selectSensor(device, it) != null } == true
    }.sortedBy(UsbDevice::getDeviceName)

    internal fun rokidBrightness() = knownRokidBrightness

    internal fun setRokidBrightness(snapshot: RokidBrightness, level: Int, onResult: (Boolean) -> Unit) {
        val current = knownRokidBrightness
        if (current?.session != snapshot.session || current.scale != snapshot.scale || level !in current.choices ||
            !requestedRokidBrightness.compareAndSet(null, BrightnessRequest(current.session, level, onResult))) {
            onResult(false)
        }
    }

    private fun clearRokidBrightness() {
        knownRokidBrightness = null
        requestedRokidBrightness.getAndSet(null)?.let { request -> main.post { request.done(false) } }
    }

    fun start(device: UsbDevice) {
        if (closed) return
        val id = replaceSession()
        val usb = manager
        val attached = usb?.deviceList?.get(device.deviceName)
        if (usb == null || attached?.deviceId != device.deviceId || !isAura(attached) && driverFor(attached) == null) {
            status(TrackingStatus.BUSY_OR_UNAVAILABLE)
            return
        }
        if (usb.hasPermission(attached)) {
            connect(id, attached)
            return
        }
        val intent = Intent(permissionAction).setPackage(app.packageName).putExtra(EXTRA_GENERATION, id)
        // The notification is a wakeup. UsbManager.hasPermission provides the authoritative result.
        val callback = PendingIntent.getBroadcast(
            app, id, intent, PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE,
        )
        pending = Permit(id, attached, callback)
        status(TrackingStatus.PERMISSION_REQUIRED)
        try {
            usb.requestPermission(attached, callback)
        } catch (_: SecurityException) {
            pending = null
            callback.cancel()
            status(TrackingStatus.PERMISSION_DENIED)
        }
    }

    internal fun resumeAfterSleep(attachment: String?) {
        if (attachment == null || closed) return
        val device = supportedDevices().firstOrNull { it.connectionKey == attachment } ?: return
        if (manager?.hasPermission(device) == true) connect(replaceSession(), device)
    }

    fun latest(nowNanos: Long = System.nanoTime()): HeadPose? = timeline.latest(nowNanos)
    fun lastStable(): HeadPose? = timeline.lastStable()
    fun recenter(): Boolean = timeline.recenter(System.nanoTime())
    private fun confirmedProfile(now: Long) = profile?.takeIf { now - it.confirmedNanos <= MODE_QUERY_INTERVAL * 2 }

    fun displayMode(): GlassesDisplayMode {
        val now = System.nanoTime()
        return auraInput?.confirmedMode(now) ?: confirmedProfile(now)?.mode ?: GlassesDisplayMode.UNKNOWN
    }

    fun modeForSurface(width: Int, height: Int): GlassesDisplayMode? {
        val now = System.nanoTime()
        auraInput?.let { return it.forSurface(width, height, now) }
        val confirmed = confirmedProfile(now)
        return (confirmed?.mode ?: GlassesDisplayMode.UNKNOWN).forSurface(width, height, confirmed?.stereoHeight)
    }

    internal val selectedAuraInput get() = auraInput?.takeIf { it.available() }
    internal fun auraInputStatus(width: Int, height: Int): String? =
        auraInput?.describe(width, height, System.nanoTime())
    fun verticalFovDegrees(): Float? = profile?.verticalFov

    fun stop() {
        if (closed) return
        replaceSession()
        status(TrackingStatus.IDLE)
    }

    override fun close() {
        if (closed) return
        stop()
        closed = true
        app.unregisterReceiver(permission)
        worker.queue.clear()
        worker.shutdown()
    }

    private fun replaceSession(): Int {
        selectedAttachment = null
        pending?.callback?.cancel()
        pending = null
        timeline = PoseTimeline()
        profile = null
        auraInput?.close()
        auraInput = null
        generation += 1
        clearRokidBrightness()
        auraConnection.getAndSet(null)?.close()
        return generation
    }

    private fun status(next: TrackingStatus) {
        if (next == currentStatus) return
        currentStatus = next
        onStatus(next)
    }

    private fun connect(id: Int, device: UsbDevice) {
        selectedAttachment = device.connectionKey
        status(TrackingStatus.CONNECTING)
        val samples = timeline
        worker.execute {
            val session = Session(id, device, samples)
            if (!session.active()) return@execute
            try {
                session.run()
            } catch (_: SecurityException) {
                session.publish(TrackingStatus.PERMISSION_DENIED)
            } catch (_: AuraNetworkUnavailable) {
                session.publish(TrackingStatus.AURA_LINK_UNAVAILABLE)
            } catch (_: IOException) {
                session.publish(TrackingStatus.BUSY_OR_UNAVAILABLE)
            } catch (_: IllegalStateException) {
                session.publish(TrackingStatus.BUSY_OR_UNAVAILABLE)
            } finally {
                main.post { if (generation == id) profile = null }
            }
        }
    }

    private inner class Session(
        private val id: Int,
        private val device: UsbDevice,
        private val samples: PoseTimeline,
    ) {
        private var state = TrackingStatus.CONNECTING
        private var nextDeviceCheck = 0L
        private var firstPoseDeadline = 0L

        fun active(): Boolean = generation == id

        fun publish(next: TrackingStatus) {
            if (next == state) return
            state = next
            main.post { if (active()) status(next) }
        }

        private fun mode(next: GlassesDisplayMode, fov: Float, stereoHeight: Int? = null) {
            val confirmed = DisplayProfile(next, fov, System.nanoTime(), stereoHeight)
            main.post { if (active()) profile = confirmed }
        }

        fun run() {
            if (isAura(device)) {
                runAura()
                return
            }
            val usb = manager ?: throw IOException()
            val driver = driverFor(device) ?: throw IOException()
            val sensor = selectSensor(device, driver) ?: throw IOException()
            val connection = usb.openDevice(device) ?: throw IOException()
            GlassesUsb(connection, sensor).use { transport ->
                if (!active()) return
                if (!transport.initialize()) throw IOException()
                if (!active()) return
                waitForPose()
                when (driver) {
                    GlassesDriver.VITURE_PRO_2 -> runViture(transport)
                    GlassesDriver.RAYNEO_AIR -> runRayNeo(transport)
                    GlassesDriver.ROKID_AIR, GlassesDriver.ROKID_MAX -> runRokid(transport, driver)
                }
            }
        }

        private fun waitForPose() {
            firstPoseDeadline = System.nanoTime() + 2_000_000_000L
            publish(TrackingStatus.WAITING_FOR_POSE)
        }

        private fun checkConnection(now: Long, force: Boolean = false) {
            if (!force && now < nextDeviceCheck) return
            nextDeviceCheck = now + 750_000_000L
            val usb = manager ?: throw IOException()
            val attached = usb.deviceList
            val present = attached[device.deviceName]
            if (present?.deviceId != device.deviceId) throw IOException()
            if (!usb.hasPermission(present)) throw SecurityException()
            if (isAura(device) && attached.values.count(::isAura) != 1) throw AuraNetworkUnavailable()
        }

        private fun read(transport: GlassesUsb): Int {
            val count = transport.receive(50)
            val now = System.nanoTime()
            checkConnection(now)
            if (count < 0) throw IOException()
            checkPose(now)
            return count
        }

        private fun checkPose(now: Long) {
            if (state == TrackingStatus.WAITING_FOR_POSE && now >= firstPoseDeadline ||
                state == TrackingStatus.TRACKING && samples.latest(now) == null
            ) publish(TrackingStatus.TRACKING_LOST)
        }

        private fun pose(orientation: Quaternion, at: Long) {
            if (samples.accept(orientation, at)) publish(TrackingStatus.TRACKING)
        }

        private fun runAura() {
            val connection = AuraEthernet(app)
            val input = AuraInputControl(attached = {
                val usb = manager
                val present = usb?.deviceList?.values?.singleOrNull(::isAura)
                active() && usb != null && present != null && present.deviceName == device.deviceName &&
                    present.deviceId == device.deviceId && usb.hasPermission(present)
            }) {
                main.post { if (active()) onStatus(currentStatus) }
            }
            auraConnection.set(connection)
            try {
                if (!active()) return
                checkConnection(System.nanoTime())
                connection.open()
                if (!active()) return
                val filter = InertialOrientation(Quaternion.IDENTITY)
                val clock = DeviceTicks(wrapsAt32Bits = false)
                val fov = verticalFov(70f)
                mode(GlassesDisplayMode.UNKNOWN, fov)
                main.post {
                    if (active()) {
                        auraInput = input
                        onStatus(currentStatus)
                    }
                }
                waitForPose()
                var lastReport = System.nanoTime()
                while (active()) {
                    val sample = connection.sample()
                    val now = System.nanoTime()
                    checkConnection(now)
                    if (sample != null) {
                        val delta = clock.advance(sample.tick, now)
                        if (delta != null) {
                            lastReport = now
                            filter.update(sample, delta * 1e-9f)?.let { pose(it, now) }
                        }
                    }
                    if (now - lastReport > 3_000_000_000L) throw IOException("No fresh Aura motion reports")
                    checkPose(now)
                    input.nextCommand(now)?.let { command ->
                        if (command.writesInput) checkConnection(now, force = true)
                        if (!active()) return
                        connection.send(command)
                    }
                    if (input.awaitingReply(now)) connection.readReply(input)
                }
            } finally {
                input.close()
                main.post {
                    if (auraInput === input) {
                        auraInput = null
                        onStatus(currentStatus)
                    }
                }
                auraConnection.compareAndSet(connection, null)
                connection.close()
            }
        }

        private fun runViture(usb: GlassesUsb) {
            val clock = DeviceTicks(wrapsAt32Bits = true)
            val fov = verticalFov(50f)
            var accepted = false
            val firstAckDeadline = System.nanoTime() + 1_500_000_000L
            try {
                if (!usb.send(VitureV2.start())) throw IOException()
                if (!usb.send(VitureV2.queryDisplay())) throw IOException()
                var nextModeQuery = System.nanoTime() + MODE_QUERY_INTERVAL
                while (active()) {
                    val count = read(usb)
                    when (val event = VitureV2.parse(usb.report, count)) {
                        is VitureV2.Event.Ack -> {
                            if (!event.accepted) throw IOException()
                            accepted = true
                        }
                        is VitureV2.Event.DisplayMode -> mode(event.mode, fov)
                        is VitureV2.Event.Pose -> if (accepted && clock.advance(event.tick, usb.receivedNanos) != null) {
                            pose(event.orientation, usb.receivedNanos)
                        }
                        null -> Unit
                    }
                    val now = System.nanoTime()
                    if (!accepted && now >= firstAckDeadline) throw IOException()
                    if (now >= nextModeQuery) {
                        if (!usb.send(VitureV2.queryDisplay())) throw IOException()
                        nextModeQuery = now + MODE_QUERY_INTERVAL
                    }
                }
            } finally {
                usb.send(VitureV2.stop())
            }
        }

        private fun runRayNeo(usb: GlassesUsb) {
            if (!usb.send(RayNeoAir.command(RayNeoAir.GET_INFO))) throw IOException()
            val info = readRayNeoInfo(usb) ?: throw IOException()
            val name = device.productName?.trim()?.lowercase()
            val isAir4 = info.board == RayNeoAir.AIR_4_PRO_BOARD
            if (!isAir4 && name !in setOf("rayneo air 3s pro", "tcl rayneo air 3s pro")) throw IOException()
            val correction = Quaternion.axisAngle(Vector3(1f, 0f, 0f), Math.toRadians(if (isAir4) -20.0 else 0.0).toFloat())
            val filter = InertialOrientation(correction)
            val clock = DeviceTicks(wrapsAt32Bits = true)
            val fov = verticalFov(46f)
            mode(info.mode, fov)
            val firstAckDeadline = System.nanoTime() + 1_500_000_000L
            var accepted = false
            try {
                if (!usb.send(RayNeoAir.command(RayNeoAir.OPEN_IMU))) throw IOException()
                var nextModeQuery = System.nanoTime() + MODE_QUERY_INTERVAL
                while (active()) {
                    val count = read(usb)
                    if (RayNeoAir.acknowledges(usb.report, count, RayNeoAir.OPEN_IMU)) accepted = true
                    RayNeoAir.deviceInfo(usb.report, count)?.let { mode(it.mode, fov) }
                    val sample = if (accepted) RayNeoAir.sample(usb.report, count) else null
                    if (sample != null) {
                        val at = usb.receivedNanos
                        val delta = clock.advance(sample.tick, at)
                        if (delta != null) filter.update(sample, delta * 0.0001f)?.let { pose(it, at) }
                    }
                    val now = System.nanoTime()
                    if (!accepted && now >= firstAckDeadline) throw IOException()
                    if (now >= nextModeQuery) {
                        if (!usb.send(RayNeoAir.command(RayNeoAir.GET_INFO))) throw IOException()
                        nextModeQuery = now + MODE_QUERY_INTERVAL
                    }
                }
            } finally {
                usb.send(RayNeoAir.command(RayNeoAir.CLOSE_IMU))
            }
        }

        private fun readRayNeoInfo(usb: GlassesUsb): RayNeoAir.DeviceInfo? {
            val deadline = System.nanoTime() + 1_500_000_000L
            while (active() && remainingMillis(deadline) > 0) {
                val count = read(usb)
                RayNeoAir.deviceInfo(usb.report, count)?.let { return it }
            }
            return null
        }

        private fun runRokid(usb: GlassesUsb, driver: GlassesDriver) {
            val reports = RokidReports()
            val max = driver == GlassesDriver.ROKID_MAX
            val correction = Quaternion.axisAngle(Vector3(1f, 0f, 0f), if (max) -0.07f else -0.022f)
            val filter = InertialOrientation(correction)
            val clock = DeviceTicks(wrapsAt32Bits = false)
            val diagonalFov = if (max) 49f else 43f
            val scale = if (max) RokidBrightnessScale.MAX else RokidBrightnessScale.AIR
            val brightness = usb.rokidBrightness(scale)
            var nextModeQuery = 0L
            try {
                while (active()) {
                    val count = read(usb)
                    val sample = reports.sample(usb.report, count)
                    if (sample != null) {
                        val at = usb.receivedNanos
                        val delta = clock.advance(sample.tick, at)
                        if (delta != null) filter.update(sample, delta * 1e-9f)?.let { pose(it, at) }
                    }
                    val now = System.nanoTime()
                    val request = requestedRokidBrightness.get()
                    if (request?.session == id && requestedRokidBrightness.compareAndSet(request, null)) {
                        var result: Int? = null
                        try {
                            if (active()) result = brightness.setAndRead(request.level, ::active)
                        } finally {
                            reportRokidBrightness(scale, result, request)
                        }
                    } else if (now >= nextModeQuery) {
                        val display = usb.rokidDisplayMode(max)
                        val height = display.stereoHeight
                        mode(display.layout, verticalFov(diagonalFov, height = height ?: 1080), height)
                        reportRokidBrightness(scale, brightness.read())
                        nextModeQuery = now + MODE_QUERY_INTERVAL
                    }
                }
            } finally {
                main.post { if (active()) clearRokidBrightness() }
            }
        }

        private fun reportRokidBrightness(scale: RokidBrightnessScale, raw: Int?, request: BrightnessRequest? = null) {
            main.post {
                if (active()) {
                    val next = raw?.let { RokidBrightness(id, scale, it) }
                    if (next != knownRokidBrightness) {
                        knownRokidBrightness = next
                        onStatus(currentStatus)
                    }
                }
                request?.done?.invoke(active() && raw == request.level)
            }
        }
    }

    private companion object {
        const val EXTRA_GENERATION = "generation"
        const val MODE_QUERY_INTERVAL = 2_000_000_000L
    }
}
