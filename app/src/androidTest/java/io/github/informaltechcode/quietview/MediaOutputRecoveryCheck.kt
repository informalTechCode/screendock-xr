// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import android.media.AudioTrack
import android.os.SystemClock
import android.util.Log
import io.github.informaltechcode.quietview.audio.AudioPlayback
import io.github.informaltechcode.quietview.capture.AudioMode
import io.github.informaltechcode.quietview.capture.PcmInput
import io.github.informaltechcode.quietview.capture.PcmReadTimeout
import io.github.informaltechcode.quietview.render.FrameAccess
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.sin

/** A card that keeps returning zero bytes must take the same reopen path as ETIMEDOUT. */
internal fun ViewerInstrumentation.checkStalledCardInput() {
    val audio = mainCall { AudioPlayback(targetContext, FrameAccess { null }, { true }, {}) }
    val detail = "The selected alternate remained active without delivering PCM."
    val started = SystemClock.elapsedRealtime()
    val input = object : PcmInput {
        override val mode = AudioMode(48_000, 1, 16, 2, 1, 1, 0x81, 96, 1, false, 0, 0)
        override fun checkAccess(force: Boolean) = Unit
        override fun stallReason() = detail
        override fun read(destination: ByteArray): Int {
            check(SystemClock.elapsedRealtime() - started < 5_000) { "PCM watchdog did not fire" }
            SystemClock.sleep(8)
            return 0
        }
    }
    try {
        audio.streamPcm(0, 0, input, false) { true }
        error("The stalled stream ended without requesting a reopen")
    } catch (timeout: PcmReadTimeout) {
        check(timeout.message.orEmpty().contains(detail))
        check(SystemClock.elapsedRealtime() - started >= 750)
    } finally {
        mainCall { audio.close() }
    }
}

/** Run the card playback loop with a synthetic 1 kHz input and real Android media tracks. */
internal fun ViewerInstrumentation.checkMediaOutputRecovery(holdForScrcpy: Boolean = false) {
    val audio = mainCall { AudioPlayback(targetContext, FrameAccess { null }, { true }, {}) }
    @Suppress("UNCHECKED_CAST")
    val output = field(audio, "output") as AtomicReference<AudioTrack?>
    val samples = ByteArray(960)
    for (frame in 0 until 480) {
        val sample = (8_000 * sin(2 * PI * frame / 48)).toInt()
        samples[2 * frame] = sample.toByte()
        samples[2 * frame + 1] = (sample shr 8).toByte()
    }
    val input = object : PcmInput {
        override val mode = AudioMode(48_000, 1, 16, 2, 1, 1, 0x81, 96, 1, false, 0, 0)
        override fun checkAccess(force: Boolean) = Unit
        override fun stallReason() = error("Synthetic input stalled")
        override fun read(destination: ByteArray): Int {
            SystemClock.sleep(10)
            samples.copyInto(destination)
            return samples.size
        }
    }
    fun awaitPlaying(previous: AudioTrack? = null): AudioTrack {
        val deadline = SystemClock.elapsedRealtime() + 5_000
        while (SystemClock.elapsedRealtime() < deadline) {
            val track = output.get()
            if (track != null && track !== previous && track.playbackHeadPosition > 0 && audio.statistics.signalPresent) {
                check(track.preferredDevice == null)
                return track
            }
            SystemClock.sleep(30)
        }
        error("Media playback did not start")
    }
    val worker = Executors.newSingleThreadExecutor()
    try {
        val stream = worker.submit { audio.streamPcm(0, 0, input, false) { true } }
        val original = awaitPlaying()
        original.pause() // Force bounded writes to stall while input is still delivering PCM.
        awaitPlaying(original)
        if (holdForScrcpy) {
            Log.i("ScreenDockRouteTest", "Ready for scrcpy")
            SystemClock.sleep(20_000)
            check(!stream.isDone)
            val restored = awaitPlaying()
            val head = restored.playbackHeadPosition
            SystemClock.sleep(150)
            check(restored.playbackHeadPosition != head) { "Playback stopped after scrcpy disconnected" }
        }
        mainCall { audio.mute() }
        stream.get(3, TimeUnit.SECONDS)
        check(output.get() == null)
    } finally {
        mainCall { audio.close() }
        worker.shutdownNow()
    }
}
