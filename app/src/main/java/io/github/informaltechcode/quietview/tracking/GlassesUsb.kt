// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.tracking

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbRequest
import java.nio.ByteBuffer
import java.util.concurrent.TimeoutException

private const val HID_REPORT_BYTES = 64

/** [control] is the separate interface holding [output] when commands and reports use different interfaces. */
internal data class SensorInterface(
    val usb: UsbInterface,
    val input: UsbEndpoint,
    val output: UsbEndpoint?,
    val control: UsbInterface? = null,
)

internal enum class GlassesDriver(val rayNeo: Boolean = false, val rokid: Boolean = false, val vitureFov: Float = 0f) {
    VITURE_PRO_2,
    VITURE_ONE(vitureFov = 43f),
    VITURE_PRO(vitureFov = 46f),
    VITURE_LUMA(vitureFov = 50f),
    RAYNEO_AIR(rayNeo = true),
    RAYNEO_GT(rayNeo = true),
    ROKID_AIR(rokid = true),
    ROKID_MAX(rokid = true),
    ROKID_MAX_2(rokid = true),
}

internal fun driverFor(device: UsbDevice): GlassesDriver? =
    glassesDriver(device.vendorId, device.productId) { device.productName }

internal fun glassesDriver(vendorId: Int, productId: Int, productName: () -> String?): GlassesDriver? = when (vendorId) {
    0x35CA -> when (productId) {
        0x1301 -> GlassesDriver.VITURE_PRO_2
        0x1011, 0x1013, 0x1015, 0x1017, 0x101B -> GlassesDriver.VITURE_ONE
        0x1019, 0x101D -> GlassesDriver.VITURE_PRO
        0x1121, 0x1131, 0x1141, 0x1151 -> GlassesDriver.VITURE_LUMA
        // Luma Ultra and Beast stream motion only through the vendor SDK.
        else -> null
    }
    0x1BBB, 0x22D9 -> GlassesDriver.RAYNEO_AIR.takeIf {
        vendorId == 0x1BBB && productId == 0xAF50 || isRayNeoAirName(productName())
    }
    // GT and GT Max share the Air product ID under their own vendor ID. 0xAF51 is their firmware updater.
    0x3941 -> GlassesDriver.RAYNEO_GT.takeIf { productId == 0xAF50 }
    // Other products share this vendor ID, so a Rokid product name is required.
    0x04D2 -> productName()?.trim()?.takeIf { it.startsWith("rokid", ignoreCase = true) }?.let { name ->
        when {
            productId == 0x2002 -> GlassesDriver.ROKID_MAX_2
            productId != 0x162F -> null
            name.contains("max", ignoreCase = true) -> GlassesDriver.ROKID_MAX
            else -> GlassesDriver.ROKID_AIR
        }
    }
    else -> null
}

private val rayNeoAirName = Regex("""\b(ray\s*neo|tcl)\b.*\bair(?=\b|\d)""", RegexOption.IGNORE_CASE)

/** RayNeo and TCL Air-series names, for Air glasses reporting another USB identity. */
internal fun isRayNeoAirName(name: String?): Boolean = name != null && rayNeoAirName.containsMatchIn(name)

internal fun selectSensor(device: UsbDevice, model: GlassesDriver): SensorInterface? {
    if (model.vitureFov > 0f) return selectVitureMcu(device)
    val candidates = ArrayList<SensorInterface>()
    for (index in 0 until device.interfaceCount) {
        val iface = device.getInterface(index)
        val proprietaryHid = iface.interfaceClass == UsbConstants.USB_CLASS_HID &&
            iface.interfaceSubclass == 0 && iface.interfaceProtocol == 0
        val rayNeoVendorInterface = model.rayNeo && iface.interfaceClass == UsbConstants.USB_CLASS_VENDOR_SPEC
        if (iface.alternateSetting != 0 || !proprietaryHid && !rayNeoVendorInterface) continue
        if (model == GlassesDriver.VITURE_PRO_2 && iface.id != 0) continue
        // Max 2 streams its combined motion report from the same interface number as Max.
        if (model == GlassesDriver.ROKID_MAX_2 && iface.id != 2) continue
        val endpoints = (0 until iface.endpointCount).map(iface::getEndpoint).filter {
            it.type == UsbConstants.USB_ENDPOINT_XFER_INT && (it.maxPacketSize == HID_REPORT_BYTES ||
                model == GlassesDriver.ROKID_MAX_2 && it.maxPacketSize in ROKID_COMBINED_BYTES..HID_REPORT_BYTES)
        }
        val inEndpoint = when (model) {
            GlassesDriver.VITURE_PRO_2 -> endpoints.singleOrNull { it.address == 0x81 }
            GlassesDriver.VITURE_ONE, GlassesDriver.VITURE_PRO, GlassesDriver.VITURE_LUMA -> null
            GlassesDriver.RAYNEO_AIR, GlassesDriver.RAYNEO_GT, GlassesDriver.ROKID_MAX_2 ->
                endpoints.singleOrNull { it.direction == UsbConstants.USB_DIR_IN }
            GlassesDriver.ROKID_AIR, GlassesDriver.ROKID_MAX -> endpoints.singleOrNull { it.address == 0x82 }
        } ?: continue
        val outEndpoint = when (model) {
            GlassesDriver.VITURE_PRO_2 -> endpoints.singleOrNull { it.address == 0x01 } ?: continue
            GlassesDriver.VITURE_ONE, GlassesDriver.VITURE_PRO, GlassesDriver.VITURE_LUMA -> continue
            GlassesDriver.RAYNEO_AIR, GlassesDriver.RAYNEO_GT ->
                endpoints.singleOrNull { it.direction == UsbConstants.USB_DIR_OUT } ?: continue
            GlassesDriver.ROKID_AIR, GlassesDriver.ROKID_MAX, GlassesDriver.ROKID_MAX_2 -> null
        }
        candidates += SensorInterface(iface, inEndpoint, outEndpoint)
    }
    return candidates.singleOrNull()
}

/**
 * VITURE One, Pro and Luma take commands on the last HID interface with an interrupt OUT endpoint and
 * stream motion on the first other HID interface with an interrupt IN endpoint.
 */
private fun selectVitureMcu(device: UsbDevice): SensorInterface? {
    fun UsbInterface.interrupt(direction: Int): UsbEndpoint? = (0 until endpointCount).map(::getEndpoint).firstOrNull {
        it.type == UsbConstants.USB_ENDPOINT_XFER_INT && it.direction == direction && it.maxPacketSize in 1..HID_REPORT_BYTES
    }
    val hid = (0 until device.interfaceCount).map(device::getInterface)
        .filter { it.interfaceClass == UsbConstants.USB_CLASS_HID && it.alternateSetting == 0 }
        .sortedBy { it.id }
    val control = hid.lastOrNull { it.interrupt(UsbConstants.USB_DIR_OUT) != null } ?: return null
    val motion = hid.firstOrNull { it.id != control.id && it.interrupt(UsbConstants.USB_DIR_IN) != null } ?: return null
    return SensorInterface(motion, motion.interrupt(UsbConstants.USB_DIR_IN)!!, control.interrupt(UsbConstants.USB_DIR_OUT), control)
}

internal object TrackingUsbNative {
    private val available = runCatching { System.loadLibrary("screendock_xr_usb") }.isSuccess

    fun claimKernelHid(fd: Int, iface: Int): Boolean = available && detachHidAndClaim(fd, iface)

    private external fun detachHidAndClaim(fd: Int, iface: Int): Boolean
}

/** One Android-authorized device connection. A worker owns the synchronous request loop. */
internal class GlassesUsb(
    private val connection: UsbDeviceConnection,
    private val sensor: SensorInterface,
) : AutoCloseable {
    private val input = UsbRequest()
    private val output = UsbRequest()
    private var claimed = false
    private var controlClaimed = false
    private var readPending = false
    private var writePending = false
    private var writeOk = false
    private var readCount = 0
    private val inBuffer = ByteBuffer.allocateDirect(HID_REPORT_BYTES)
    private val outBuffer = ByteBuffer.allocateDirect(HID_REPORT_BYTES)
    val report = ByteArray(HID_REPORT_BYTES)
    var receivedNanos: Long = 0L
        private set

    private fun claim(iface: UsbInterface): Boolean = connection.claimInterface(iface, false) ||
        iface.interfaceClass == UsbConstants.USB_CLASS_HID && TrackingUsbNative.claimKernelHid(connection.fileDescriptor, iface.id)

    fun initialize(): Boolean {
        claimed = claim(sensor.usb)
        sensor.control?.let { controlClaimed = claimed && claim(it) }
        return claimed && (sensor.control == null || controlClaimed) && input.initialize(connection, sensor.input) &&
            (sensor.output?.let { output.initialize(connection, it) } ?: true)
    }

    private fun queueRead(): Boolean {
        if (readCount > 0 || readPending) return true
        // Ask for one packet at most, so a full-size packet shorter than 64 bytes still ends the transfer.
        inBuffer.clear().limit(minOf(HID_REPORT_BYTES, sensor.input.maxPacketSize))
        readPending = input.queue(inBuffer)
        return readPending
    }

    fun send(bytes: ByteArray, timeoutMillis: Long = 150): Boolean {
        if (sensor.output == null || writePending || bytes.size !in 1..HID_REPORT_BYTES || !queueRead()) return false
        outBuffer.clear()
        outBuffer.put(bytes)
        outBuffer.flip()
        writeOk = false
        writePending = output.queue(outBuffer)
        if (!writePending) return false
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000L
        while (writePending) {
            val timeLeft = remainingMillis(deadline)
            if (timeLeft == 0L || !waitForRequest(timeLeft)) return false
        }
        return writeOk
    }

    /** Positive length is a report, zero is a timeout, negative is transport failure. */
    fun receive(timeoutMillis: Long): Int {
        if (!queueRead()) return -1
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000L
        while (readCount == 0) {
            val timeLeft = remainingMillis(deadline)
            if (timeLeft == 0L) return 0
            if (!waitForRequest(timeLeft)) return if (readPending) 0 else -1
            if (readCount == 0 && !queueRead()) return -1
        }
        val length = readCount
        readCount = 0
        return length
    }

    private fun waitForRequest(timeoutMillis: Long): Boolean {
        val completed = try {
            connection.requestWait(timeoutMillis)
        } catch (_: TimeoutException) {
            return false
        }
        when (completed) {
            input -> {
                readPending = false
                receivedNanos = System.nanoTime()
                readCount = inBuffer.position()
                inBuffer.flip()
                inBuffer.get(report, 0, readCount)
            }
            output -> {
                writePending = false
                writeOk = outBuffer.position() == outBuffer.limit()
            }
            else -> {
                readPending = false
                writePending = false
                return false
            }
        }
        return true
    }

    fun rokidDisplayMode(max: Boolean): RokidDisplayMode {
        val data = ByteArray(HID_REPORT_BYTES)
        if (connection.controlTransfer(0xC0, 0x81, 0, 1, data, data.size, 150) < 2) return RokidDisplayMode.UNKNOWN
        return RokidDisplayMode.fromReport(data[1].toInt() and 255, max)
    }

    fun rokidBrightness(scale: RokidBrightnessScale) = RokidBrightnessRegister(scale) { type, request, value, index, data ->
        connection.controlTransfer(type, request, value, index, data, data.size, 150)
    }

    override fun close() {
        if (readPending) input.cancel()
        if (writePending) output.cancel()
        val deadline = System.nanoTime() + 100_000_000L
        while ((readPending || writePending) && remainingMillis(deadline) > 0L) {
            if (!waitForRequest(remainingMillis(deadline).coerceAtLeast(1))) break
        }
        try {
            if (controlClaimed) sensor.control?.let(connection::releaseInterface)
            if (claimed) connection.releaseInterface(sensor.usb)
        } finally {
            connection.close()
            input.close()
            output.close()
        }
    }
}

internal fun remainingMillis(deadline: Long): Long = ((deadline - System.nanoTime() + 999_999L) / 1_000_000L).coerceAtLeast(0)
