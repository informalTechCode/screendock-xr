// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.audio

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.media.AudioDeviceInfo
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import io.github.informaltechcode.quietview.tracking.isAura

/** Main-thread sequencing. The quiet interval starts when the worker has released the USB interface. */
internal class CaptureAudioRetry(private val handler: Handler) {
    private data class Attempt(val resume: Runnable, val report: (String) -> Unit)
    private var attempt: Attempt? = null
    val pending get() = attempt != null

    fun begin(releaseAndDrain: (() -> Unit) -> Unit, reopen: () -> Unit, report: (String) -> Unit): Boolean {
        if (pending) return false
        val current = Attempt(Runnable(reopen), report)
        attempt = current
        releaseAndDrain {
            if (attempt === current) {
                handler.postDelayed(current.resume, 5_000L)
                report("Card audio released. Reopening in 5 seconds…")
            }
        }
        return true
    }

    fun finish(message: String) {
        val current = attempt ?: return
        attempt = null
        handler.removeCallbacks(current.resume)
        current.report(message)
    }
}

/** Prime a fresh output with silence until Android reports the requested route. */
internal class PlaybackRouteGate(private val track: AudioTrack, private val requiredId: Int) {
    private val silence = ShortArray(track.sampleRate / 25 * 2)
    private val deadline = System.nanoTime() + 1_000_000_000L
    var submittedFrames = 0L
        private set

    fun poll(): Boolean {
        if (track.routedDevice?.id == requiredId) return true
        check(System.nanoTime() < deadline) { "Requested audio output unavailable" }
        val written = track.write(silence, 0, silence.size, AudioTrack.WRITE_NON_BLOCKING)
        check(written >= 0) { "Audio output lost" }
        submittedFrames += written / 2
        return false
    }
}

internal fun isAuraOutput(device: AudioDeviceInfo): Boolean {
    if (!device.isSink || device.type !in setOf(AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET)) {
        return false
    }
    return device.productName.toString().trim().removePrefix("USB-Audio - ").equals("XREAL AURA", ignoreCase = true)
}

internal fun glassesAudioTarget(
    outputs: Array<AudioDeviceInfo>, devices: Collection<UsbDevice>, currentRoute: AudioDeviceInfo?,
): AudioDeviceInfo? {
    val usbTypes = setOf(AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY)
    val usbSinks = outputs.filter { it.isSink && it.type in usbTypes }
    val named = usbSinks.filter(::isAuraOutput)
    // This puck hides Aura from UsbManager and presents its port as the built-in speaker.
    // We can reopen the already-playing port. Its physical destination is opaque to the app.
    val canRetryPuckSpeaker = Build.DEVICE == "axrpuck" && Build.MODEL == "Android XR Puck" &&
        devices.none { !isAura(it) && hasUsbPlayback(it) }
    val speakers = outputs.filter { it.isSink && it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
    val id = chooseGlassesOutput(named.map { it.id }, usbSinks.map { it.id }, speakers.map { it.id },
        currentRoute?.id, canRetryPuckSpeaker) ?: return null
    return outputs.singleOrNull { it.id == id }
}

internal fun chooseGlassesOutput(
    named: List<Int>, usbOutputs: List<Int>, speakers: List<Int>, current: Int?, canRetryPuckSpeaker: Boolean,
): Int? {
    if (named.isNotEmpty()) return named.singleOrNull()
    if (!canRetryPuckSpeaker || usbOutputs.isNotEmpty()) return null
    return speakers.singleOrNull()?.takeIf { it == current }
}

private fun hasUsbPlayback(device: UsbDevice): Boolean = (0 until device.interfaceCount).any { index ->
    val stream = device.getInterface(index)
    stream.interfaceClass == UsbConstants.USB_CLASS_AUDIO && stream.interfaceSubclass == 2 &&
        (0 until stream.endpointCount).any { endpointIndex ->
            val endpoint = stream.getEndpoint(endpointIndex)
            endpoint.direction == UsbConstants.USB_DIR_OUT && endpoint.type == UsbConstants.USB_ENDPOINT_XFER_ISOC &&
                (endpoint.attributes and 0x30) != 0x10 // Explicit feedback carries no playback samples.
        }
}
