// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.audio

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import io.github.informaltechcode.quietview.capture.AudioMode
import io.github.informaltechcode.quietview.capture.UacCapture
import io.github.informaltechcode.quietview.capture.UsbStreamException
import io.github.informaltechcode.quietview.render.FrameAccess
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

class AudioPlayback(
    private val context: Context,
    private val frames: FrameAccess,
    private val allowed: (UsbDevice) -> Boolean,
    private val changed: () -> Unit,
) : AutoCloseable {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val usb = context.getSystemService(UsbManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val generation = AtomicInteger()
    private val output = AtomicReference<AudioTrack?>()
    private data class Source(val slot: Int, val device: UsbDevice, val mode: AudioMode)
    private var source: Source? = null
    private val retry = CaptureAudioRetry(handler)
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "ScreenDock XR selected audio") }
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
        .setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE)
        .build()
    private val focus = ViewerAudioFocus(context, attributes)
    private var focusGranted = false
    internal var pausedForFocus = false
        private set
    @Volatile private var outputGain = 1f
    internal val testTone = OutputTone(context, attributes, handler)
    @Volatile internal var mixWithOtherApps = true

    internal fun playTestTone() {
        if (retry.pending) return
        if (callInterruptsMix()) {
            testTone.stop("Test tone unavailable during a call")
            return
        }
        val playImmediately = mixWithOtherApps || focusGranted
        if (!dead && !pausedForFocus && outputGain == 1f && (selected == null || playImmediately)) {
            testTone.play(playImmediately)
        }
    }
    internal val routeName get() = try { output.get()?.routedDevice?.outputLabel() } catch (_: IllegalStateException) { null }

    internal fun retryGlassesAudio(slot: Int, device: UsbDevice, mode: AudioMode, report: (String) -> Unit) {
        if (retry.pending) {
            report("A glasses audio retry is already in progress.")
            return
        }
        if (dead || pausedForFocus) {
            report("Audio is paused. Try again when playback can resume.")
            return
        }
        // On the puck, releasing capture can make the named glasses output reappear.
        if (!isAuraAudioPuck() && glassesTarget() == null) {
            val current = routeName?.let { " Current Android output: $it." }.orEmpty()
            report("Android did not expose a unique glasses output.$current Choose the glasses as the Android media output and try again.")
            return
        }
        val input = Source(slot, device, mode)
        retry.begin(
            releaseAndDrain = { drained ->
                // A previous request still waiting for focus must not open a track during the pause.
                if (!focusGranted || source != input) {
                    focus.release()
                    focusGranted = false
                }
                source = input
                stopOutput()
                status = "Pausing Display ${input.slot + 1} audio for retry"
                afterRelease(drained)
                changed()
            },
            reopen = {
                when {
                    dead || source !== input || pausedForFocus -> retry.finish("Audio retry canceled.")
                    manager?.isMicrophoneMute != false || !allowed(input.device) -> mute("Muted · USB audio access unavailable")
                    callInterruptsMix() -> mute("Muted · call in progress")
                    focusGranted -> startStream(input.slot, input.device, input.mode, glassesRetry = true)
                    else -> requestPlaybackFocus(input)
                }
            },
            report = report,
        )
    }

    private fun glassesTarget() = try {
        glassesAudioTarget(manager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS) ?: emptyArray())
    } catch (_: SecurityException) {
        null
    }
    private var dead = false
    private val events = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY || manager?.isMicrophoneMute == true) {
                testTone.stop()
                if (selected != null) mute("Muted after an output or privacy change")
            }
        }
    }

    val selected: Int? get() = source?.slot
    var status = "Muted"
        private set
    @Volatile var preferLipSync = false
    @Volatile private var measured = Statistics()
    val statistics get() = measured.takeIf { it.epoch == generation.get() } ?: Statistics()

    data class Statistics(
        val underruns: Int = 0,
        val driftAdjustmentPpm: Int = 0,
        val videoReceiptAgeMs: Long? = null,
        val signalPresent: Boolean = false,
        val peak: Int = 0,
        val receivingPcm: Boolean = false,
        internal val epoch: Int = -1,
    )

    init {
        val filter = IntentFilter().apply {
            addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            addAction(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED)
        }
        registerEvents(filter)
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun registerEvents(filter: IntentFilter) {
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(events, filter, Context.RECEIVER_NOT_EXPORTED)
        else context.registerReceiver(events, filter)
    }

    fun choose(slot: Int, device: UsbDevice, mode: AudioMode) {
        if (dead) return
        mute()
        if (manager == null || manager.isMicrophoneMute || !allowed(device)) {
            mute("Muted · USB audio access unavailable")
            return
        }
        val input = Source(slot, device, mode)
        source = input
        requestPlaybackFocus(input)
    }

    private fun requestPlaybackFocus(input: Source) {
        val (slot, device, mode) = input
        var resumeRouteId: Int? = null
        if (!mixWithOtherApps) {
            status = "Waiting for audio focus"
            changed()
        }
        focus.request(mixWithOtherApps) { action ->
            when (action) {
                AudioManager.AUDIOFOCUS_GAIN, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    val ducked = action == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK
                    if (ducked) testTone.stop()
                    setOutputGain(if (ducked) .2f else 1f)
                    if (!focusGranted || pausedForFocus) {
                        focusGranted = !mixWithOtherApps
                        pausedForFocus = false
                        if (allowed(device) && manager?.isMicrophoneMute == false) {
                            startStream(slot, device, mode, resumeRouteId, glassesRetry = retry.pending)
                        } else mute("Muted · USB audio access unavailable")
                    }
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    if (retry.pending) {
                        mute("Muted · audio retry interrupted by focus loss")
                        return@request
                    }
                    if (!pausedForFocus) resumeRouteId = try { output.get()?.routedDevice?.id } catch (_: IllegalStateException) { null }
                    pausedForFocus = true
                    haltStream()
                    status = "Paused · temporary audio focus loss"
                    changed()
                }
                AudioManager.AUDIOFOCUS_LOSS -> mute("Muted · audio focus lost")
                AudioManager.AUDIOFOCUS_REQUEST_FAILED -> {
                    if (retry.pending) {
                        mute("Muted · audio focus unavailable")
                        return@request
                    }
                    haltStream()
                    focusGranted = false
                    pausedForFocus = false
                    status = "Muted · audio focus unavailable"
                    changed()
                }
            }
        }
    }

    private fun startStream(slot: Int, device: UsbDevice, mode: AudioMode, resumeRouteId: Int? = null,
                            glassesRetry: Boolean = false) {
        val epoch = generation.get()
        status = "Opening Display ${slot + 1} audio"
        changed()
        worker.execute {
            if (generation.get() != epoch) return@execute
            try {
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                } catch (_: SecurityException) {
                    // Keep the default worker priority on systems that reserve audio priority.
                }
                play(epoch, slot, device, mode, resumeRouteId, glassesRetry)
            } catch (failure: UsbStreamException) {
                end(epoch, "Muted · ${failure.message}")
            } catch (_: Exception) {
                end(epoch, "Muted · capture audio unavailable")
            }
        }
    }

    fun mute(reason: String = "Muted") {
        haltStream(reason)
        source = null
        status = reason
        if (mixWithOtherApps) focus.close() else focus.release()
        focusGranted = false
        pausedForFocus = false
        changed()
    }

    fun hide() {
        mute()
        focus.close()
    }

    /** After hide, wait until the audio worker has closed its USB audio interface. */
    internal fun afterRelease(ready: () -> Unit) {
        worker.execute { handler.post(ready) }
    }

    private fun haltStream(reason: String = "Playback stopped before the retry finished.") {
        retry.finish(if (reason == "Muted") "Audio retry canceled." else reason)
        stopOutput()
        outputGain = 1f
    }

    private fun stopOutput() {
        testTone.stop()
        generation.incrementAndGet()
        measured = Statistics()
        synchronized(output) { output.getAndSet(null)?.let(::silence) }
    }

    private inner class RoutedOutput(val track: AudioTrack, val requiredId: Int?, private val epoch: Int) : AutoCloseable {
        val actualId = AtomicInteger(-1)
        private var listening = false
        private val listener = AudioRouting.OnRoutingChangedListener {
            synchronized(output) {
                if (generation.get() != epoch || output.get() !== track) return@OnRoutingChangedListener
                val route = track.routedDevice
                val oldId = actualId.get()
                if (oldId != -1 && oldId != route?.id) {
                    mute("Muted · audio route changed")
                } else if (route != null && (requiredId == null || route.id == requiredId) &&
                    actualId.compareAndSet(-1, route.id)) {
                    status = "Android output: ${route.outputLabel()}"
                    changed()
                }
            }
        }

        fun activate(): Boolean = synchronized(output) {
            if (generation.get() != epoch) return false
            try {
                track.addOnRoutingChangedListener(listener, handler)
                listening = true
                if (track.setVolume(outputGain) != AudioTrack.SUCCESS) return false
                if (track.playState != AudioTrack.PLAYSTATE_PLAYING) track.play()
                output.set(track)
                handler.post { listener.onRoutingChanged(track) }
                true
            } catch (_: IllegalStateException) {
                false
            }
        }

        override fun close() {
            synchronized(output) { output.compareAndSet(track, null) }
            if (listening) track.removeOnRoutingChangedListener(listener)
            silence(track)
            track.release()
        }
    }

    private fun play(epoch: Int, slot: Int, device: UsbDevice, mode: AudioMode, resumeRouteId: Int?,
                     glassesRetry: Boolean) {
        if (manager?.isMicrophoneMute == true || !allowed(device)) {
            end(epoch, "Muted · USB audio access unavailable")
            return
        }
        if (callInterruptsMix()) {
            end(epoch, "Muted · call in progress")
            return
        }
        val usbManager = usb
        if (usbManager == null) {
            end(epoch, "Muted · USB audio access unavailable")
            return
        }
        val source = UacCapture.open(usbManager, device, mode, allowKernelHandoff = true) {
            generation.get() == epoch && manager?.isMicrophoneMute != true
        }
        source.use {
            if (generation.get() != epoch) return
            // Resolve again after opening capture so a retry can pick up a newly exposed Aura route.
            val route = glassesTarget()
            if (route == null && (glassesRetry || isAuraAudioPuck())) {
                end(epoch, "Muted · glasses output unavailable. Check Android’s media output, then retry glasses audio.")
                return
            }
            val requiredRouteId = route?.device?.id ?: resumeRouteId
            val format = source.mode
            val outputRate = manager?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull()
                ?.takeIf { it in 32_000..96_000 } ?: format.sampleRate
            val initial = newTrack(outputRate) ?: newTrack(format.sampleRate)
            if (initial == null) {
                end(epoch, "Muted · audio output unavailable")
                return
            }
            val queueTarget = initial.sampleRate / 50
            val playback = RoutedOutput(initial, requiredRouteId, epoch)
            val input = ByteArray(maxOf(16_384, format.minimumReadBytes))
            val samples = ShortArray(input.size * 3)
            val resampler = PcmResampler(format.sampleRate, initial.sampleRate, format.channels, format.subframeBytes)
            try {
                if (generation.get() != epoch) return
                initial.setBufferSizeInFrames(queueTarget * 2)
                val preferred = route?.preferredDevice
                if (preferred != null && !initial.setPreferredDevice(preferred)) {
                    end(epoch, "Muted · Android declined the glasses output")
                    return
                }
                if (!playback.activate()) {
                    end(epoch, "Muted · audio output unavailable")
                    return
                }
                var submitted = 0L
                var lastCheck = 0L
                var lastVideoLead: Long? = null
                var correction = 0.0
                var lastSample = System.nanoTime()
                var lastSignal = 0L
                var peak = 0
                var receivedPcm = false
                var gate = requiredRouteId?.let { PlaybackRouteGate(initial, it) }
                var reportReopened = glassesRetry
                var firstWriteDeadline = Long.MAX_VALUE
                while (generation.get() == epoch) {
                    val count = source.read(input)
                    if (generation.get() != epoch) break
                    if (count < 0) {
                        end(epoch, "Muted · selected USB audio disconnected")
                        break
                    }
                    val now = System.nanoTime()
                    if (now - lastCheck >= 250_000_000L) {
                        lastCheck = now
                        if (manager?.isMicrophoneMute == true || !allowed(device)) {
                            end(epoch, "Muted · USB audio access unavailable")
                            break
                        }
                        if (callInterruptsMix()) {
                            end(epoch, "Muted · call in progress")
                            break
                        }
                        val video = frames.source(slot)?.acquire()
                        lastVideoLead = video?.use { (now - it.receivedNanos) / 1_000_000L }
                        measured = Statistics(
                            playback.track.underrunCount, (correction * 1_000_000).toInt(), lastVideoLead,
                            lastSignal != 0L && now - lastSignal < 2_000_000_000L, peak, receivedPcm, epoch,
                        )
                        peak = 0
                        receivedPcm = false
                    }
                    if (count == 0) {
                        if (now - lastSample >= 750_000_000L) {
                            end(epoch, "Muted · selected USB audio stalled")
                            break
                        }
                        continue
                    }
                    lastSample = now
                    if (gate != null) {
                        try {
                            if (!gate.poll()) continue
                        } catch (_: IllegalStateException) {
                            end(epoch, if (route == null) "Muted · previous output unavailable"
                                else "Muted · Android did not confirm ${route.device.outputLabel()}. Check the media output and retry.")
                            break
                        }
                        submitted = gate.submittedFrames
                        gate = null
                        if (reportReopened) firstWriteDeadline = now + 1_000_000_000L
                    }
                    if (reportReopened && now >= firstWriteDeadline) {
                        end(epoch, "Muted · reopened output did not accept card audio")
                        break
                    }
                    val track = playback.track
                    val queued = queuedTrackFrames(submitted, track.playbackHeadPosition).coerceAtMost(queueTarget * 5)
                    val extraMs = if (preferLipSync) (lastVideoLead ?: 0).coerceIn(0, 25) else 0
                    val target = queueTarget + extraMs * track.sampleRate / 1_000
                    val desired = ((queued - target) * 0.000003).coerceIn(-.001, .001)
                    correction += (desired - correction) * .025
                    val converted = resampler.convert(input, count, samples, correction)
                    peak = maxOf(peak, resampler.blockPeak)
                    receivedPcm = true
                    if (resampler.signalInLastBlock) lastSignal = now
                    if (converted > 0) {
                        val written = writeStereoBlock(converted, track.sampleRate, { generation.get() == epoch }) { offset, remaining ->
                            source.checkAccess()
                            track.write(samples, offset, remaining, AudioTrack.WRITE_NON_BLOCKING)
                        }
                        if (generation.get() != epoch) break
                        if (written != converted) {
                            end(epoch, "Muted · audio output stopped accepting samples")
                            break
                        }
                        submitted += written / 2
                        if (reportReopened && written > 0) {
                            reportReopened = false
                            handler.post {
                                if (generation.get() == epoch && output.get() === track) {
                                    retry.finish("Display ${slot + 1} card audio reopened on ${route?.device?.outputLabel()}. Check for sound in the glasses.")
                                }
                            }
                        }
                    }
                }
            } finally {
                playback.close()
                input.fill(0)
                samples.fill(0)
            }
        }
    }

    private fun newTrack(rate: Int): AudioTrack? {
        val minimum = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        if (minimum <= 0 || minimum > rate) return null
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(maxOf(minimum, rate / 25 * 4))
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (track.state == AudioTrack.STATE_INITIALIZED) return track
        track.release()
        return null
    }

    private fun end(epoch: Int, reason: String) {
        handler.post { if (generation.get() == epoch) mute(reason) }
    }

    // Android uses non-normal modes for ringing, calls, communication and call redirection.
    private fun callInterruptsMix() =
        mixWithOtherApps && (manager?.mode ?: AudioManager.MODE_NORMAL) != AudioManager.MODE_NORMAL

    private fun silence(track: AudioTrack) {
        try {
            track.pause()
            track.flush()
        } catch (_: IllegalStateException) {
            // The worker may already have released this track.
        }
    }

    private fun setOutputGain(gain: Float) {
        synchronized(output) {
            outputGain = gain
            try { output.get()?.setVolume(gain) } catch (_: IllegalStateException) { /* Track closed during focus change. */ }
        }
    }

    override fun close() {
        dead = true
        hide()
        context.unregisterReceiver(events)
        worker.shutdown()
    }
}

/** The outstanding queue is tiny relative to half a 32-bit AudioTrack counter cycle. */
internal fun queuedTrackFrames(submitted: Long, playbackHead: Int): Int = (submitted.toInt() - playbackHead).coerceAtLeast(0)

/** Finish this stereo block before reusing its sample buffer. Bound backpressure and observe mute between retries. */
internal inline fun writeStereoBlock(samples: Int, rate: Int, active: () -> Boolean, write: (Int, Int) -> Int): Int {
    val deadline = System.nanoTime() + samples.toLong() * 500_000_000L / rate + 100_000_000L
    var offset = 0
    while (offset < samples && active()) {
        val remaining = samples - offset
        val accepted = write(offset, remaining)
        if (accepted !in 0..remaining) break
        offset += accepted
        if (offset < samples && System.nanoTime() >= deadline) break
        if (accepted == 0) Thread.sleep(2)
    }
    return offset
}

/** Streaming PCM interpolation, with a bounded correction for slow USB/output clock drift. */
internal class PcmResampler(
    private val inputRate: Int,
    private val outputRate: Int,
    private val channels: Int,
    private val slotBytes: Int,
) {
    private var l = 0
    private var r = 0
    private var phase = 0.0
    private var ready = false
    var blockPeak = 0
        private set
    val signalInLastBlock get() = blockPeak >= 64

    init {
        require(inputRate in 32_000..96_000 && outputRate in 32_000..96_000)
        require(channels in 1..2 && slotBytes in 2..4)
    }

    fun convert(bytes: ByteArray, length: Int, out: ShortArray, correction: Double): Int {
        blockPeak = 0
        if (length !in 0..bytes.size || length % (channels * slotBytes) != 0) return 0
        require(abs(correction) <= .001)
        val step = inputRate.toDouble() / outputRate * (1 + correction)
        var offset = 0
        var written = 0
        while (offset < length) {
            val left = sample(bytes, offset)
            val right = if (channels == 2) sample(bytes, offset + slotBytes) else left
            blockPeak = maxOf(blockPeak, abs(left), abs(right))
            if (ready) {
                while (phase < 1.0) {
                    if (written + 1 < out.size) {
                        out[written++] = (l + (left - l) * phase).toInt().toShort()
                        out[written++] = (r + (right - r) * phase).toInt().toShort()
                    }
                    phase += step
                }
                phase -= 1.0
            }
            l = left
            r = right
            ready = true
            offset += channels * slotBytes
        }
        return written
    }

    private fun sample(bytes: ByteArray, at: Int): Int =
        (bytes[at + slotBytes - 1].toInt() shl 8) or (bytes[at + slotBytes - 2].toInt() and 0xff)
}
