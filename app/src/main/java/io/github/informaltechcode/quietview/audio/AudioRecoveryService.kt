// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.audio

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.ImageReader
import android.media.MediaActionSound
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.MutableLiveData
import io.github.informaltechcode.quietview.R
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

internal enum class RecoveryStatus(val message: String) {
    READY("Requests device audio and microphone, then records for 3 seconds after the first screen frame. Nothing is saved."),
    COUNTDOWN("Screen recording starts in 3 seconds…"),
    STARTING("Starting device audio and microphone and waiting for a screen frame…"),
    RECORDING("Screen recording is active for 3 seconds…"),
    FINISHED("Recording stopped. Check whether you can hear audio in the glasses."),
    FINISHED_DEVICE_ONLY("Recording stopped. Only device audio was available at the end. Check for sound in the glasses."),
    FINISHED_MIC_ONLY("Recording stopped. Only the microphone was available at the end. Check for sound in the glasses."),
    FINISHED_SCREEN_ONLY("Recording stopped. Both audio inputs were unavailable at the end. Check for sound in the glasses."),
    CANCELLED("Screen recording was cancelled."),
    MIC_REQUIRED("Microphone access is needed for this retry. You can allow it in Android app permissions."),
    UNAVAILABLE("Android could not start screen recording."),
    TIMED_OUT("Recording stopped before Android delivered a screen frame.");

    val active get() = this == COUNTDOWN || this == STARTING || this == RECORDING
}

internal class RecoveryCaptureWindow(private val startedAt: Long) {
    private var recordingSince: Long? = null

    fun update(now: Long, frame: Boolean): RecoveryStatus {
        recordingSince?.let { since ->
            return if (now - since >= 3_000L) RecoveryStatus.FINISHED else RecoveryStatus.RECORDING
        }
        if (now - startedAt >= 30_000L) return RecoveryStatus.TIMED_OUT
        if (!frame) return RecoveryStatus.STARTING
        recordingSince = now
        return RecoveryStatus.RECORDING
    }
}

internal fun recoveryResult(deviceAudio: Boolean, microphone: Boolean): RecoveryStatus = when {
    deviceAudio && microphone -> RecoveryStatus.FINISHED
    deviceAudio -> RecoveryStatus.FINISHED_DEVICE_ONLY
    microphone -> RecoveryStatus.FINISHED_MIC_ONLY
    else -> RecoveryStatus.FINISHED_SCREEN_ONLY
}

private const val TAG = "ScreenDockRecovery"
private const val SAMPLE_RATE = 44_100

class AudioRecoveryService : Service() {
    companion object {
        private const val CHANNEL = "audio_recovery"
        private const val GRANT = "projection_grant"
        internal val status = MutableLiveData(RecoveryStatus.READY)

        internal fun start(context: Context, grant: Intent) {
            if (status.value?.active == true) return
            status.value = RecoveryStatus.STARTING
            try {
                context.startForegroundService(Intent(context, AudioRecoveryService::class.java).putExtra(GRANT, grant))
            } catch (failure: RuntimeException) {
                Log.w(TAG, "Could not start the recovery service", failure)
                status.value = RecoveryStatus.UNAVAILABLE
            }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val stopped = CountDownLatch(1)
    private val interrupted get() = stopped.count == 0L
    private var running = false
    private var outcome = RecoveryStatus.CANCELLED

    override fun onBind(intent: Intent?): IBinder? = null

    @Suppress("DEPRECATION")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (running) return START_NOT_STICKY
        running = true
        val grant = intent?.getParcelableExtra<Intent>(GRANT)
        try {
            val notifications = getSystemService(NotificationManager::class.java)
            notifications.createNotificationChannel(NotificationChannel(CHANNEL, "Audio troubleshooting", NotificationManager.IMPORTANCE_LOW))
            val notification = Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_viewer)
                .setContentTitle("Trying screen recording to restore audio")
                .setContentText("Screen, device audio and microphone capture will stop automatically.")
                .setOngoing(true)
            if (Build.VERSION.SDK_INT >= 31) notification.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            if (Build.VERSION.SDK_INT >= 30) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            startForeground(1, notification.build(), types)
            requireNotNull(grant)
        } catch (failure: RuntimeException) {
            Log.w(TAG, "Could not enter foreground recording", failure)
            outcome = RecoveryStatus.UNAVAILABLE
            stopSelf()
            return START_NOT_STICKY
        }

        thread(name = "Audio recovery capture") {
            val result = try {
                captureForRecovery(grant)
            } catch (failure: RuntimeException) {
                Log.w(TAG, "Screen capture failed", failure)
                if (interrupted) RecoveryStatus.CANCELLED else RecoveryStatus.UNAVAILABLE
            }
            main.post {
                outcome = result
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopped.countDown()
        stopForeground(STOP_FOREGROUND_REMOVE)
        status.value = outcome
        super.onDestroy()
    }

    private fun captureForRecovery(grant: Intent): RecoveryStatus {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return RecoveryStatus.MIC_REQUIRED
        }
        val projection = getSystemService(MediaProjectionManager::class.java)
            .getMediaProjection(Activity.RESULT_OK, grant) ?: return RecoveryStatus.UNAVAILABLE
        val callback = object : MediaProjection.Callback() {
            override fun onStop() { stopped.countDown() }
        }
        val sounds = try { MediaActionSound() } catch (failure: RuntimeException) {
            Log.w(TAG, "Recording cues unavailable", failure)
            null
        }
        var playedCue = false
        try {
            projection.registerCallback(callback, main)
            main.post { if (!interrupted) status.value = RecoveryStatus.COUNTDOWN }
            sounds?.withCue {
                load(MediaActionSound.START_VIDEO_RECORDING)
                load(MediaActionSound.STOP_VIDEO_RECORDING)
            }
            try {
                if (stopped.await(3, TimeUnit.SECONDS)) return RecoveryStatus.CANCELLED
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return RecoveryStatus.CANCELLED
            }
            main.post { if (!interrupted) status.value = RecoveryStatus.STARTING }
            val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO).setSampleRate(SAMPLE_RATE).build()
            // A tiny surface is sufficient to confirm that the compositor delivered a frame.
            ImageReader.newInstance(64, 64, PixelFormat.RGBA_8888, 2).use { frames ->
                val display = projection.createVirtualDisplay("Audio troubleshooting", frames.width, frames.height,
                    resources.displayMetrics.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    frames.surface, null, null) ?: return RecoveryStatus.UNAVAILABLE
                try {
                    val timing = RecoveryCaptureWindow(SystemClock.elapsedRealtime())
                    // Prepare both recorders before starting either, so Android negotiates the pair together.
                    RecoveryAudioInput("Device audio") {
                        val playback = AudioPlaybackCaptureConfiguration.Builder(projection)
                            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                            .addMatchingUsage(AudioAttributes.USAGE_GAME)
                            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build()
                        AudioRecord.Builder().setAudioFormat(format).setAudioPlaybackCaptureConfig(playback).build()
                    }.use { device ->
                        RecoveryAudioInput("Microphone") {
                            val minimum = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                                AudioFormat.ENCODING_PCM_16BIT)
                            check(minimum > 0) { "Invalid microphone buffer size: $minimum" }
                            AudioRecord.Builder().setAudioFormat(format).setBufferSizeInBytes(minimum * 2)
                                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION).build()
                        }.use { mic ->
                            if (interrupted) return RecoveryStatus.CANCELLED
                            device.start()
                            if (interrupted) return RecoveryStatus.CANCELLED
                            mic.start()
                            if (interrupted) return RecoveryStatus.CANCELLED
                            sounds?.withCue { play(MediaActionSound.START_VIDEO_RECORDING) }
                            playedCue = true
                            try {
                                return runCapture(frames, device, mic, timing)
                            } finally {
                                sounds?.withCue { play(MediaActionSound.STOP_VIDEO_RECORDING) }
                            }
                        }
                    }
                } finally {
                    display.release()
                }
            }
        } finally {
            if (sounds != null) {
                // MediaActionSound plays asynchronously and has no completion callback.
                if (playedCue) main.postDelayed({ sounds.withCue { release() } }, 2_000)
                else sounds.withCue { release() }
            }
            projection.unregisterCallback(callback)
            projection.stop()
        }
    }

    private fun runCapture(frames: ImageReader, device: RecoveryAudioInput, mic: RecoveryAudioInput,
                           timing: RecoveryCaptureWindow): RecoveryStatus {
        val buffer = ShortArray(4096)
        var previous = RecoveryStatus.STARTING
        while (!interrupted) {
            val frame = frames.acquireLatestImage()?.use { true } ?: false
            val state = timing.update(SystemClock.elapsedRealtime(), frame)
            when (state) {
                RecoveryStatus.FINISHED -> return recoveryResult(device.hasSamples, mic.hasSamples)
                RecoveryStatus.TIMED_OUT -> return state
                else -> if (state != previous) {
                    Log.i(TAG, "Screen frame received, starting three-second recovery window")
                    main.post { if (!interrupted) status.value = state }
                }
            }
            previous = state
            device.read(buffer)
            if (interrupted) break
            mic.read(buffer)
            SystemClock.sleep(20)
        }
        return RecoveryStatus.CANCELLED
    }
}

private inline fun MediaActionSound.withCue(action: MediaActionSound.() -> Unit) {
    try { action() } catch (failure: RuntimeException) { Log.w(TAG, "Recording cue unavailable", failure) }
}

/** An individual audio failure leaves the approved projection and the other recorder running. */
private class RecoveryAudioInput(private val name: String, create: () -> AudioRecord) : AutoCloseable {
    private var loggedFailure = false
    private val record = try {
        create()
    } catch (failure: RuntimeException) {
        reportFailure("build", failure)
        null
    }
    private var canRead = false
    private var nextRead = 0L
    var hasSamples = false
        private set

    fun start() {
        val input = record ?: return
        try {
            input.startRecording()
            check(input.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord lost initialization" }
            // A failed native start can return normally with the Java recorder still stopped.
            // Reading that same handle gives Android a chance to restore its invalidated input.
            canRead = true
            if (input.recordingState == AudioRecord.RECORDSTATE_STOPPED) {
                Log.i(TAG, "$name remained stopped after start; attempting nonblocking reads")
            }
        } catch (failure: RuntimeException) {
            reportFailure("start", failure)
        }
    }

    fun read(buffer: ShortArray) {
        val input = record ?: return
        if (!canRead || SystemClock.elapsedRealtime() < nextRead) return
        try {
            val count = input.read(buffer, 0, buffer.size, AudioRecord.READ_NON_BLOCKING)
            check(count >= 0) { "AudioRecord.read returned $count" }
            if (count > 0) hasSamples = true
        } catch (failure: RuntimeException) {
            hasSamples = false
            nextRead = SystemClock.elapsedRealtime() + 250
            reportFailure("read", failure)
        }
    }

    private fun reportFailure(operation: String, failure: RuntimeException) {
        if (!loggedFailure) Log.w(TAG, "$name $operation failed; continuing screen capture", failure)
        loggedFailure = true
    }

    override fun close() {
        record?.release()
    }
}
