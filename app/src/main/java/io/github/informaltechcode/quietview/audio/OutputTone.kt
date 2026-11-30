// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Handler
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

internal fun testToneSamples(rate: Int = 48_000): ShortArray {
    val length = rate * 4 / 10
    val ramp = rate / 100
    return ShortArray(length) { index ->
        val envelope = min(1.0, min(index, length - 1 - index).toDouble() / ramp)
        (1_300 * envelope * sin(2 * PI * 440 * index / rate)).toInt().toShort()
    }
}

/** Short local media output. Captured USB PCM never enters this track. All calls use the UI thread. */
internal class OutputTone(context: Context, private val attributes: AudioAttributes, private val ui: Handler) {
    private var track: AudioTrack? = null
    private val focus = ViewerAudioFocus(context, attributes, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
    private var routing: AudioRouting.OnRoutingChangedListener? = null
    private var generation = 0
    val playing get() = track != null
    var status = ""
        private set

    fun play(playImmediately: Boolean) {
        stop()
        val epoch = generation
        if (playImmediately) start(epoch) else {
            status = "Waiting for audio focus"
            focus.request { state ->
                if (generation == epoch) {
                    if (state == AudioManager.AUDIOFOCUS_GAIN) {
                        if (track == null) start(epoch)
                    } else {
                        stop()
                        status = "Audio focus unavailable. Focus this window and try again."
                    }
                }
            }
        }
    }

    private fun start(epoch: Int) {
        try {
            val samples = testToneSamples()
            val player = AudioTrack.Builder().setAudioAttributes(attributes)
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(48_000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(samples.size * 2).build()
            track = player
            var routeId: Int? = null
            val listener = AudioRouting.OnRoutingChangedListener {
                if (generation == epoch) {
                    val current = it.routedDevice?.id
                    if (routeId != null && current != routeId) {
                        stop()
                        status = "Test tone stopped after output change"
                    } else routeId = current
                }
            }
            routing = listener
            player.addOnRoutingChangedListener(listener, ui)
            check(player.write(samples, 0, samples.size) == samples.size)
            player.play()
            routeId = player.routedDevice?.id
            status = "Playing test tone"
            ui.postDelayed({
                if (generation == epoch) {
                    val route = player.routedDevice?.productName?.toString()
                    stop()
                    status = route?.let { "Test tone sent to $it" } ?: "Test tone finished"
                }
            }, 600)
        } catch (_: RuntimeException) {
            stop()
            status = "Test tone output unavailable"
        }
    }

    fun stop(reason: String = "") {
        generation++
        track?.let { player ->
            routing?.let(player::removeOnRoutingChangedListener)
            try { player.pause() } catch (_: IllegalStateException) { /* Failed initialization. */ }
            player.release()
        }
        track = null
        routing = null
        focus.close()
        status = reason
    }
}
