// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.capture

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import java.io.Closeable

object UacCapture {
    /** Run on the audio worker. A separate authorized open has a completion queue distinct from video. */
    fun open(
        manager: UsbManager, device: UsbDevice, requested: AudioMode, allowKernelHandoff: Boolean = false,
        audioAllowed: () -> Boolean = { true },
    ): UacSession {
        val permission = { manager.hasPermission(device) && audioAllowed() }
        if (!UvcDescriptors.isCameraDevice(device) || !permission()) throw audioError(13)
        val connection = manager.openDevice(device) ?: throw audioError(13)
        try {
            val configuration = activeConfiguration(connection)
            val descriptors = connection.rawDescriptors
            if (UvcDescriptors.parse(descriptors, configuration).isEmpty() ||
                requested !in UacDescriptors.parse(descriptors, configuration)
            ) throw audioError(71)
            val allowHandoff = allowKernelHandoff && canHandOffAudio(device, configuration, requested)
            if (!permission()) throw audioError(13)
            val handle = NativePcm.openAudio(
                connection.fileDescriptor, requested.interfaceId, requested.alternate, requested.endpoint,
                requested.packetBytes, requested.serviceInterval, requested.bytesPerSampleFrame,
                requested.sampleRate, requested.rateControl, requested.clockId, requested.controlInterfaceId,
                allowHandoff,
            )
            if (isUsbError(handle)) throw audioError(-handle.toInt())
            try {
                if (!permission()) throw audioError(13)
                val mode = requested.copy(sampleRate = NativePcm.audioRate(handle))
                return UacSession(handle, mode, NativePcm.audioKernelHandoff(handle), permission)
            } catch (error: Throwable) {
                NativePcm.closeAudio(handle)
                throw error
            }
        } finally {
            connection.close()
        }
    }

    private fun canHandOffAudio(device: UsbDevice, configurationId: Int, mode: AudioMode): Boolean {
        val configuration = (0 until device.configurationCount)
            .map(device::getConfiguration).singleOrNull { it.id == configurationId } ?: return false

        // snd-usb-audio may tear down its whole ALSA card on a streaming-interface detach.
        // Only allow handoff for a capture-only audio function with no other audio stream or MIDI.
        return (0 until configuration.interfaceCount).all { index ->
            val usbInterface = configuration.getInterface(index)
            if (usbInterface.interfaceClass != UsbConstants.USB_CLASS_AUDIO) return@all true
            when (usbInterface.interfaceSubclass) {
                1 -> usbInterface.id == mode.controlInterfaceId
                2 -> usbInterface.id == mode.interfaceId && (0 until usbInterface.endpointCount).all {
                    usbInterface.getEndpoint(it).direction == UsbConstants.USB_DIR_IN
                }
                else -> false
            }
        }
    }
}

class UacSession internal constructor(
    private var handle: Long,
    val mode: AudioMode,
    val kernelHandoff: Boolean,
    private val permission: () -> Boolean,
) : Closeable {
    private val time = LongArray(1)
    private var checkAtNanos = 0L

    @Volatile var lastReadNanos: Long = 0L
        private set

    /** The returned bytes are little-endian PCM. The caller owns and clears its sample buffer. */
    @Synchronized fun read(destination: ByteArray): Int {
        require(destination.size >= mode.minimumReadBytes)
        if (handle == 0L) return 0
        checkAccess()
        var bytes = NativePcm.readAudio(handle, destination, time)
        if (bytes == -2) {
            checkAccess(force = true)
            val restored = NativePcm.restoreIdleAlternate(handle)
            bytes = if (restored == 0) NativePcm.readAudio(handle, destination, time) else restored
        }
        try {
            checkAccess()
        } catch (failure: UsbStreamException) {
            if (bytes > 0) destination.fill(0, 0, bytes)
            throw failure
        }
        if (bytes < 0) {
            close()
            throw audioError(-bytes, reading = true)
        }
        if (bytes > 0) lastReadNanos = time[0]
        return bytes
    }

    @Synchronized override fun close() {
        if (handle != 0L) {
            NativePcm.closeAudio(handle)
            handle = 0L
        }
    }

    internal fun checkAccess(force: Boolean = false) {
        val now = System.nanoTime()
        if (!force && now < checkAtNanos) return
        // On Android versions with microphone privacy, USB permission for audio-capture devices
        // incorporates that privacy state. An already-open FD must not outlive its grant.
        val allowed = try { permission() } catch (_: RuntimeException) { false }
        if (!allowed) {
            close()
            throw audioError(13)
        }
        checkAtNanos = now + 50_000_000L
    }
}

private fun audioError(error: Int, reading: Boolean = false): UsbStreamException = UsbStreamException(error, when (error) {
    1, 13 -> "USB audio access was denied by Android or microphone privacy."
    2 -> if (reading) "The selected USB audio endpoint became unavailable while reading (error 2)."
        else "The selected USB audio interface or endpoint was unavailable during setup (error 2)."
    16 -> "USB audio is busy or reserved by the Android audio driver."
    19, 108 -> "The selected USB audio device was disconnected."
    28 -> "There is insufficient USB bandwidth for this audio mode."
    34 -> "The selected card could not provide 44.1 or 48 kHz PCM."
    110 -> "The selected USB audio input timed out."
    2002 -> "The Android USB audio driver owns this card’s audio interface."
    else -> if (reading) "The selected card could not read direct USB audio (error $error)."
        else "The selected card could not start direct USB audio (error $error)."
})

internal object NativePcm {
    init { System.loadLibrary("screendock_xr_usb") }

    external fun openAudio(
        fd: Int, interfaceId: Int, alternate: Int, endpoint: Int, packetBytes: Int, serviceInterval: Int,
        sampleFrame: Int, rate: Int, rateControl: Boolean, clockId: Int, controlInterfaceId: Int,
        allowKernelHandoff: Boolean,
    ): Long
    external fun audioRate(handle: Long): Int
    external fun audioKernelHandoff(handle: Long): Boolean
    external fun readAudio(handle: Long, destination: ByteArray, timestamp: LongArray): Int
    external fun restoreIdleAlternate(handle: Long): Int
    external fun closeAudio(handle: Long)
}
