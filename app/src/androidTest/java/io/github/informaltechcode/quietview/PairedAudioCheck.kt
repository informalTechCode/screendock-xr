// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.SystemClock
import io.github.informaltechcode.quietview.audio.ViewerAudioFocus
import io.github.informaltechcode.quietview.audio.testToneSamples
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** The pair driver starts this instrumentation in both viewer UIDs, Primary first. */
internal fun ViewerInstrumentation.checkPairedAudioFocus(muteOwner: Boolean) {
    val activity = startActivitySync(Intent(targetContext, ViewerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    val primary = activity.packageName == "io.github.informaltechcode.quietview.debug"
    val manager = checkNotNull(activity.getSystemService(AudioManager::class.java))
    val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE).build()
    val samples = testToneSamples()
    val track = AudioTrack.Builder().setAudioAttributes(attributes)
        .setAudioFormat(AudioFormat.Builder().setSampleRate(48_000).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
        .setBufferSizeInBytes(samples.size * 2).setTransferMode(AudioTrack.MODE_STATIC).build()
    val focus = mainCall { ViewerAudioFocus(activity, attributes) }
    val events = LinkedBlockingQueue<Int>()
    val ready = File(activity.cacheDir, "paired-audio-ready")
    var competitor: AudioFocusRequest? = null
    var headBeforePeerStarts = 0
    var headAtDuck = 0
    fun expect(action: Int) {
        val received = events.poll(25, TimeUnit.SECONDS)
        check(received == action) { "${activity.packageName} expected focus $action, received $received" }
    }
    fun advancing() {
        val before = track.playbackHeadPosition
        val deadline = SystemClock.elapsedRealtime() + 5_000
        while (track.playbackHeadPosition == before) {
            check(track.playState == AudioTrack.PLAYSTATE_PLAYING && SystemClock.elapsedRealtime() < deadline) {
                "${activity.packageName} synthetic AudioTrack did not advance"
            }
            SystemClock.sleep(30)
        }
    }
    // An independent Android focus client in the second UID interrupts the shared viewer focus.
    fun interrupt(gain: Int) {
        if (primary) return
        competitor = AudioFocusRequest.Builder(gain).setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener { }.build().also {
                check(manager.requestAudioFocus(it) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            }
    }
    fun relinquish() {
        competitor?.also { manager.abandonAudioFocusRequest(it); competitor = null }
    }
    fun waitForDriver(marker: String) {
        val deadline = SystemClock.elapsedRealtime() + 25_000
        while (!File(activity.cacheDir, marker).exists()) {
            check(SystemClock.elapsedRealtime() < deadline) { "Pair driver did not signal $marker" }
            SystemClock.sleep(40)
        }
    }
    try {
        check(track.write(samples, 0, samples.size) == samples.size)
        check(track.setLoopPoints(0, samples.size, -1) == AudioTrack.SUCCESS)
        mainCall {
            focus.request { action ->
                when (action) {
                    AudioManager.AUDIOFOCUS_GAIN -> { track.setVolume(1f); track.play() }
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                        headAtDuck = track.playbackHeadPosition
                        track.setVolume(.2f)
                    }
                    else -> track.pause()
                }
                events.add(action)
            }
        }
        expect(AudioManager.AUDIOFOCUS_GAIN)
        advancing()
        if (primary) {
            headBeforePeerStarts = track.playbackHeadPosition
            ready.writeText("playing")
        }

        interrupt(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        expect(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        if (primary) check(headAtDuck != headBeforePeerStarts) { "Primary stopped advancing when Companion joined" }
        else advancing()
        relinquish()
        expect(AudioManager.AUDIOFOCUS_GAIN)
        if (muteOwner) {
            if (primary) {
                mainCall { focus.release(); track.pause() }
                File(activity.cacheDir, "paired-audio-muted").writeText("muted")
                waitForDriver("paired-audio-finished")
                check(track.playState == AudioTrack.PLAYSTATE_PAUSED)
            } else {
                waitForDriver("paired-audio-muted")
                advancing()
                interrupt(AudioManager.AUDIOFOCUS_GAIN)
                expect(AudioManager.AUDIOFOCUS_LOSS)
            }
            return
        }
        interrupt(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        expect(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        relinquish()
        expect(AudioManager.AUDIOFOCUS_GAIN)
        if (!primary) advancing()
        interrupt(AudioManager.AUDIOFOCUS_GAIN)
        expect(AudioManager.AUDIOFOCUS_LOSS)
        check(track.playState == AudioTrack.PLAYSTATE_PAUSED)
    } finally {
        if (primary) ready.delete()
        mainCall { focus.close(); track.release(); activity.finish() }
        relinquish()
    }
}
