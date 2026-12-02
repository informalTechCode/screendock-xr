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

internal fun isAuraOutput(device: AudioDeviceInfo): Boolean {
    if (!device.isSink || device.type !in setOf(AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET)) {
        return false
    }
    return device.productName.toString().trim().removePrefix("USB-Audio - ").equals("XREAL AURA", ignoreCase = true)
}

internal fun glassesAudioTarget(outputs: Array<AudioDeviceInfo>): AudioDeviceInfo? {
    val named = outputs.filter(::isAuraOutput)
    // On this puck the app has seen Aura's port exposed as a speaker with the puck's name.
    val speakers = outputs.filter {
        it.isSink && it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER &&
            it.productName.toString().trim() == "Android XR Puck"
    }
    val id = chooseGlassesOutput(named.map { it.id }, speakers.map { it.id }, isAuraAudioPuck()) ?: return null
    return outputs.singleOrNull { it.id == id }
}

internal fun isAuraAudioPuck() = Build.DEVICE == "axrpuck" && Build.MODEL == "Android XR Puck"

internal fun chooseGlassesOutput(
    named: List<Int>, puckSpeakers: List<Int>, auraPuck: Boolean,
): Int? {
    if (named.isNotEmpty()) return named.singleOrNull()
    return if (auraPuck) puckSpeakers.singleOrNull() else null
}
