// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.audio

import android.media.AudioDeviceInfo
import android.media.AudioTrack
import android.os.Build
import android.os.Handler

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

internal fun isAuraOutput(isSink: Boolean, type: Int, productName: String) = isSink && isAuraUsbPort(type, productName)

internal fun isAuraUsbPort(type: Int, productName: String): Boolean {
    if (type != AudioDeviceInfo.TYPE_USB_DEVICE && type != AudioDeviceInfo.TYPE_USB_HEADSET) return false
    return productName.trim().removePrefix("USB-Audio - ").equals("XREAL AURA", ignoreCase = true)
}

internal data class GlassesAudioRoute(val device: AudioDeviceInfo, val followSystem: Boolean) {
    val preferredDevice get() = device.takeUnless { followSystem }
}

internal fun isPuckMediaOutput(isSink: Boolean, type: Int, productName: String) =
    isSink && type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER && productName == "Android XR Puck"

internal fun AudioDeviceInfo.outputLabel() =
    if (isAuraAudioPuck() && isPuckMediaOutput(isSink, type, productName.toString())) {
        "System media route (reported as ${productName})"
    } else productName.toString()

internal fun glassesAudioTarget(outputs: Array<AudioDeviceInfo>, auraPuck: Boolean = isAuraAudioPuck()): GlassesAudioRoute? {
    val named = outputs.filter { isAuraOutput(it.isSink, it.type, it.productName.toString()) }
    if (named.isNotEmpty()) return named.singleOrNull()?.let { GlassesAudioRoute(it, followSystem = false) }
    if (!auraPuck) return null
    // On axrpuck the app can see the active USB port with its ID intact but its name and type masked.
    // Use this ID only to check Android's choice on a playing track. Never request the speaker.
    val masked = outputs.singleOrNull {
        isPuckMediaOutput(it.isSink, it.type, it.productName.toString())
    }
    return masked?.let { GlassesAudioRoute(it, followSystem = true) }
}

internal fun isAuraAudioPuck() = Build.DEVICE == "axrpuck" && Build.MODEL == "Android XR Puck"
