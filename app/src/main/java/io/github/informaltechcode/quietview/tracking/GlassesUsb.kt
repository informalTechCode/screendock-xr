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

internal enum class GlassesDriver { VITURE_PRO_2, RAYNEO_AIR, ROKID_AIR, ROKID_MAX }

internal fun driverFor(device: UsbDevice): GlassesDriver? = when (device.vendorId) {
    0x35CA -> GlassesDriver.VITURE_PRO_2.takeIf { device.productId == 0x1301 }
    0x1BBB -> GlassesDriver.RAYNEO_AIR.takeIf { device.productId == 0xAF50 }
    0x04D2 -> if (device.productId == 0x162F) {
        when (device.productName?.trim()?.lowercase()) {
            "rokid air" -> GlassesDriver.ROKID_AIR
            "rokid max" -> GlassesDriver.ROKID_MAX
            else -> null
        }
    } else null
    else -> null
}

internal fun selectSensor(device: UsbDevice, model: GlassesDriver): SensorInterface? {
    val candidates = ArrayList<SensorInterface>()
    for (index in 0 until device.interfaceCount) {
        val iface = device.getInterface(index)
        val proprietaryHid = iface.interfaceClass == UsbConstants.USB_CLASS_HID &&
            iface.interfaceSubclass == 0 && iface.interfaceProtocol == 0
        val rayNeoVendorInterface = model == GlassesDriver.RAYNEO_AIR &&
            iface.interfaceClass == UsbConstants.USB_CLASS_VENDOR_SPEC
        if (iface.alternateSetting != 0 || !proprietaryHid && !rayNeoVendorInterface) continue
        if (model == GlassesDriver.VITURE_PRO_2 && iface.id != 0) continue
        val endpoints = (0 until iface.endpointCount).map(iface::getEndpoint).filter {
            it.maxPacketSize == HID_REPORT_BYTES && it.type == UsbConstants.USB_ENDPOINT_XFER_INT
        }
        val inEndpoint = when (model) {
            GlassesDriver.VITURE_PRO_2 -> endpoints.singleOrNull { it.address == 0x81 }
            GlassesDriver.RAYNEO_AIR -> endpoints.singleOrNull { it.direction == UsbConstants.USB_DIR_IN }
            GlassesDriver.ROKID_AIR, GlassesDriver.ROKID_MAX -> endpoints.singleOrNull { it.address == 0x82 }
        } ?: continue
        val outEndpoint = when (model) {
            GlassesDriver.VITURE_PRO_2 -> endpoints.singleOrNull { it.address == 0x01 } ?: continue
            GlassesDriver.RAYNEO_AIR -> endpoints.singleOrNull { it.direction == UsbConstants.USB_DIR_OUT } ?: continue
            GlassesDriver.ROKID_AIR, GlassesDriver.ROKID_MAX -> null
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

    fun rokidDisplayMode(): GlassesDisplayMode {
        val data = ByteArray(HID_REPORT_BYTES)
        if (connection.controlTransfer(0xC0, 0x81, 0, 1, data, data.size, 150) < 2) return GlassesDisplayMode.UNKNOWN
        return when (data[1].toInt() and 255) {
            0, 3 -> GlassesDisplayMode.MONO
            1, 4 -> GlassesDisplayMode.SIDE_BY_SIDE
            // Half-SBS is a different raster format and has no confirmed projection here.
            else -> GlassesDisplayMode.UNKNOWN
        }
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
