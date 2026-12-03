// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import io.github.informaltechcode.quietview.audio.CaptureAudioRetry
import io.github.informaltechcode.quietview.audio.PlaybackRouteGate
import io.github.informaltechcode.quietview.audio.glassesAudioTarget
import io.github.informaltechcode.quietview.audio.outputLabel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private fun streamingOutput(rate: Int): AudioTrack {
    val channels = AudioFormat.CHANNEL_OUT_STEREO
    val encoding = AudioFormat.ENCODING_PCM_16BIT
    val minimum = AudioTrack.getMinBufferSize(rate, channels, encoding)
    check(minimum > 0)
    return AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
        .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(encoding)
            .setChannelMask(channels).build())
        .setBufferSizeInBytes(maxOf(minimum, rate / 25 * 4))
        .setTransferMode(AudioTrack.MODE_STREAM)
        .build()
}

private fun checkStreaming(track: AudioTrack): AudioDeviceInfo {
    check(track.playState == AudioTrack.PLAYSTATE_PLAYING)
    val initialPosition = track.playbackHeadPosition
    val pcm = ShortArray(track.bufferCapacityInFrames * 2)
    var accepted = false
    val until = SystemClock.elapsedRealtime() + 5_000
    do {
        val count = track.write(pcm, 0, pcm.size, AudioTrack.WRITE_NON_BLOCKING)
        check(count >= 0) { "Output rejected PCM ($count)" }
        if (count > 0) accepted = true
        val route = track.routedDevice
        if (accepted && track.playbackHeadPosition != initialPosition && route != null) return route
        SystemClock.sleep(10)
    } while (SystemClock.elapsedRealtime() < until)
    error("Playing output did not consume PCM on a reported route")
}

/** Capture Android's active route while playing, then relinquish the output before reopening it. */
private fun currentMediaOutput(): AudioDeviceInfo {
    val current = streamingOutput(48_000)
    try {
        current.play()
        return checkStreaming(current)
    } finally {
        current.release()
    }
}

internal fun ViewerInstrumentation.checkGlassesAudioReplacement() {
    val sink = currentMediaOutput()
    val manager = checkNotNull(targetContext.getSystemService(AudioManager::class.java))
    for (speaker in manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }) {
        check(glassesAudioTarget(arrayOf(speaker), auraPuck = false) == null)
        check(glassesAudioTarget(arrayOf(speaker), auraPuck = true)?.preferredDevice == null) {
            "The built-in speaker was explicitly requested"
        }
    }
    checkReplacement(sink)

    val track = streamingOutput(48_000)
    try {
        track.play()
        val wrongRoute = PlaybackRouteGate(track, -1)
        check(!wrongRoute.poll())
        SystemClock.sleep(1_100)
        check(runCatching { wrongRoute.poll() }.exceptionOrNull() is IllegalStateException) {
            "Playback failed to reject the unconfirmed route after its deadline"
        }
    } finally {
        track.release()
    }
}

/** The worker releases USB asynchronously. Start the timer only when that worker acknowledges close. */
internal fun ViewerInstrumentation.checkGlassesAudioRetryPause() {
    val retry = CaptureAudioRetry(Handler(Looper.getMainLooper()))
    val reports = mutableListOf<String>()
    var staleRestarts = 0
    lateinit var oldDrained: () -> Unit
    lateinit var drained: () -> Unit
    var reopenTime = 0L
    val reopened = CountDownLatch(1)
    mainCall {
        // Cancel once before the worker releases USB, and once after the timer has started.
        check(retry.begin({ oldDrained = it }, { staleRestarts++ }, reports::add))
        retry.finish("Before release")
        check(retry.begin({ it() }, { staleRestarts++ }, reports::add))
        retry.finish("During pause")
        check(retry.begin({ drained = it }, {
            reopenTime = SystemClock.uptimeMillis()
            reopened.countDown()
        }, reports::add))
        check(!retry.begin({ error("Duplicate release") }, { error("Duplicate reopen") }, {}))
        oldDrained()
    }
    SystemClock.sleep(5_100)
    val releaseTime = mainCall {
        check(retry.pending && staleRestarts == 0 && reopened.count == 1L)
        SystemClock.uptimeMillis().also { drained() }
    }
    check(reopened.await(10, TimeUnit.SECONDS)) { "Retry never reopened after the worker released the input" }
    mainCall {
        check(reopenTime - releaseTime >= 5_000) { "Card audio reopened before five seconds of release" }
        check(retry.pending && staleRestarts == 0)
        check(!retry.begin({ error("Duplicate release while opening") }, { error("Duplicate open") }, {}))
        retry.finish("Reopened")
        check(!retry.pending)
        for (message in listOf("Before release", "During pause", "Reopened")) check(reports.count { it == message } == 1)
    }
}

/** Explicit physical fixture. Send zero-valued PCM and report only Android's route. */
internal fun ViewerInstrumentation.checkPhysicalAuraAudioOutput() {
    val manager = checkNotNull(targetContext.getSystemService(AudioManager::class.java))
    val usb = checkNotNull(targetContext.getSystemService(UsbManager::class.java))
    val route = currentMediaOutput()
    val outputs = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
    val devices = usb.deviceList.values
    val target = checkNotNull(glassesAudioTarget(outputs)) {
        val publicOutputs = outputs.joinToString { "${it.productName} type=${it.type} id=${it.id}" }
        "No eligible Aura route. Current=${route.productName} type=${route.type} id=${route.id}; " +
            "outputs=[$publicOutputs]; USB=[${devices.joinToString(transform = ::usbAudioSummary)}]"
    }
    check(glassesAudioTarget(arrayOf(target.device, target.device)) == null) {
        "More than one matching output must leave the route unresolved"
    }
    checkReplacement(target.device, target.preferredDevice)
    sendStatus(0, Bundle().apply {
        putString("stream", "Available outputs: " + outputs.joinToString { "${it.productName} type=${it.type} id=${it.id}" } +
            ". Current media: ${route.productName} id=${route.id}. Confirmed track: ${target.device.outputLabel()} id=${target.device.id}.")
    })
}

private fun usbAudioSummary(device: UsbDevice): String {
    val streams = (0 until device.interfaceCount).map(device::getInterface).filter {
        it.interfaceClass == UsbConstants.USB_CLASS_AUDIO && it.interfaceSubclass == 2
    }
    val summary = streams.joinToString { stream ->
        val endpoints = (0 until stream.endpointCount).map(stream::getEndpoint).joinToString { ep ->
            "dir=${ep.direction} type=${ep.type} attr=0x${ep.attributes.toString(16)}"
        }
        "${stream.id}/${stream.alternateSetting}($endpoints)"
    }
    return "${device.vendorId.toString(16)}:${device.productId.toString(16)}{$summary}"
}

private fun checkReplacement(sink: AudioDeviceInfo, preference: AudioDeviceInfo? = sink) {
    val track = streamingOutput(48_000)
    try {
        if (preference != null) check(track.setPreferredDevice(preference))
        track.play()
        val gate = PlaybackRouteGate(track, sink.id)
        while (!gate.poll()) SystemClock.sleep(10)
        check(track.preferredDevice?.id == preference?.id && checkStreaming(track).id == sink.id)
    } finally {
        track.release()
    }
}
