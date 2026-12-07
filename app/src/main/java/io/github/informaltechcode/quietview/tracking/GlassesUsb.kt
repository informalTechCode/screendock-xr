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

internal data class SensorInterface(val usb: UsbInterface, val input: UsbEndpoint, val output: UsbEndpoint?)

internal enum class GlassesDriver(val rayNeo: Boolean = false, val rokid: Boolean = false) {
    VITURE_PRO_2,
    RAYNEO_AIR(rayNeo = true),
    RAYNEO_GT(rayNeo = true),
    ROKID_AIR(rokid = true),
    ROKID_MAX(rokid = true),
    ROKID_MAX_2(rokid = true),
}

internal fun driverFor(device: UsbDevice): GlassesDriver? =
    glassesDriver(device.vendorId, device.productId) { device.productName }

internal fun glassesDriver(vendorId: Int, productId: Int, productName: () -> String?): GlassesDriver? = when (vendorId) {
    0x35CA -> GlassesDriver.VITURE_PRO_2.takeIf { productId == 0x1301 }
    0x1BBB -> GlassesDriver.RAYNEO_AIR.takeIf { productId == 0xAF50 }
    // GT and GT Max share the Air product ID under their own vendor ID. 0xAF51 is their firmware updater.
    0x3941 -> GlassesDriver.RAYNEO_GT.takeIf { productId == 0xAF50 }
    0x04D2 -> when (productId) {
        0x162F -> when (productName()?.trim()?.lowercase()) {
            "rokid air" -> GlassesDriver.ROKID_AIR
            "rokid max" -> GlassesDriver.ROKID_MAX
            else -> null
        }
        0x2002 -> GlassesDriver.ROKID_MAX_2
        else -> null
    }
    else -> null
}

/** Air-series names the standard Air motion profile applies to. The board ID identifies Air 4 Pro. */
internal fun isRayNeoAirName(name: String?): Boolean =
    name != null && Regex("""^(tcl\s+)?ray\s*neo\s+air\b""", RegexOption.IGNORE_CASE).containsMatchIn(name.trim())

internal fun selectSensor(device: UsbDevice, model: GlassesDriver): SensorInterface? {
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
            GlassesDriver.RAYNEO_AIR, GlassesDriver.RAYNEO_GT, GlassesDriver.ROKID_MAX_2 ->
                endpoints.singleOrNull { it.direction == UsbConstants.USB_DIR_IN }
            GlassesDriver.ROKID_AIR, GlassesDriver.ROKID_MAX -> endpoints.singleOrNull { it.address == 0x82 }
        } ?: continue
        val outEndpoint = when (model) {
            GlassesDriver.VITURE_PRO_2 -> endpoints.singleOrNull { it.address == 0x01 } ?: continue
            GlassesDriver.RAYNEO_AIR, GlassesDriver.RAYNEO_GT ->
                endpoints.singleOrNull { it.direction == UsbConstants.USB_DIR_OUT } ?: continue
            GlassesDriver.ROKID_AIR, GlassesDriver.ROKID_MAX, GlassesDriver.ROKID_MAX_2 -> null
        }
        candidates += SensorInterface(iface, inEndpoint, outEndpoint)
    }
    return candidates.singleOrNull()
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
    private var readPending = false
    private var writePending = false
    private var writeOk = false
    private var readCount = 0
    private val inBuffer = ByteBuffer.allocateDirect(HID_REPORT_BYTES)
    private val outBuffer = ByteBuffer.allocateDirect(HID_REPORT_BYTES)
    val report = ByteArray(HID_REPORT_BYTES)
    var receivedNanos: Long = 0L
        private set

    fun initialize(): Boolean {
        claimed = connection.claimInterface(sensor.usb, false)
        if (!claimed && sensor.usb.interfaceClass == UsbConstants.USB_CLASS_HID) {
            claimed = TrackingUsbNative.claimKernelHid(connection.fileDescriptor, sensor.usb.id)
        }
        return claimed && input.initialize(connection, sensor.input) &&
            (sensor.output?.let { output.initialize(connection, it) } ?: true)
    }

    private fun queueRead(): Boolean {
        if (readCount > 0 || readPending) return true
        inBuffer.clear()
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
            if (claimed) connection.releaseInterface(sensor.usb)
        } finally {
            connection.close()
            input.close()
            output.close()
        }
    }
}

internal fun remainingMillis(deadline: Long): Long = ((deadline - System.nanoTime() + 999_999L) / 1_000_000L).coerceAtLeast(0)
