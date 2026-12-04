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
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.lifecycle.MutableLiveData
import io.github.informaltechcode.quietview.R
import kotlin.concurrent.thread

internal enum class RecoveryStatus(val message: String) {
    READY("Briefly captures the screen, device audio and microphone with your approval. Nothing is saved."),
    STARTING("Waiting for the first screen frame, device audio and microphone samples…"),
    FINISHED("Recording stopped. Check whether you can hear audio in the glasses."),
    CANCELLED("Screen recording was cancelled."),
    MIC_REQUIRED("Microphone access is needed for this retry. You can allow it in Android app permissions."),
    UNAVAILABLE("Android could not start screen recording with device audio and microphone."),
    TIMED_OUT("Recording stopped before all three inputs delivered data."),
}

class AudioRecoveryService : Service() {
    companion object {
        private const val CHANNEL = "audio_recovery"
        private const val GRANT = "projection_grant"
        internal val status = MutableLiveData(RecoveryStatus.READY)

        internal fun start(context: Context, grant: Intent) {
            if (status.value == RecoveryStatus.STARTING) return
            status.value = RecoveryStatus.STARTING
            try {
                context.startForegroundService(Intent(context, AudioRecoveryService::class.java).putExtra(GRANT, grant))
            } catch (_: RuntimeException) {
                status.value = RecoveryStatus.UNAVAILABLE
            }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var interrupted = false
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
        } catch (_: RuntimeException) {
            outcome = RecoveryStatus.UNAVAILABLE
            stopSelf()
            return START_NOT_STICKY
        }

        thread(name = "Audio recovery capture") {
            val result = try {
                captureUntilStarted(grant)
            } catch (_: RuntimeException) {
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
        interrupted = true
        stopForeground(STOP_FOREGROUND_REMOVE)
        status.value = outcome
        super.onDestroy()
    }

    private fun captureUntilStarted(grant: Intent): RecoveryStatus {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return RecoveryStatus.MIC_REQUIRED
        }
        val projection = getSystemService(MediaProjectionManager::class.java)
            .getMediaProjection(Activity.RESULT_OK, grant) ?: return RecoveryStatus.UNAVAILABLE
        val callback = object : MediaProjection.Callback() {
            override fun onStop() { interrupted = true }
        }
        var device: AudioRecord? = null
        var mic: AudioRecord? = null
        try {
            projection.registerCallback(callback, main)
            val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO).setSampleRate(48000).build()
            val playback = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build()
            device = AudioRecord.Builder().setAudioFormat(format).setAudioPlaybackCaptureConfig(playback).build()
            mic = AudioRecord.Builder().setAudioFormat(format).setAudioSource(MediaRecorder.AudioSource.MIC).build()
            // A tiny surface is sufficient to confirm that the compositor delivered a frame.
            ImageReader.newInstance(64, 64, PixelFormat.RGBA_8888, 2).use { frames ->
                val display = projection.createVirtualDisplay("Audio troubleshooting", frames.width, frames.height,
                    resources.displayMetrics.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    frames.surface, null, null) ?: return RecoveryStatus.UNAVAILABLE
                try {
                    device.startRecording()
                    mic.startRecording()
                    check(device.recordingState == AudioRecord.RECORDSTATE_RECORDING &&
                        mic.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                    return waitForCapture(frames, device, mic)
                } finally {
                    display.release()
                }
            }
        } finally {
            mic?.release()
            device?.release()
            projection.unregisterCallback(callback)
            projection.stop()
        }
    }

    private fun waitForCapture(frames: ImageReader, device: AudioRecord, mic: AudioRecord): RecoveryStatus {
        val deadline = SystemClock.elapsedRealtime() + 8000
        val buffer = ShortArray(1024)
        var gotFrame = false
        var gotDevice = false
        var gotMic = false
        fun receivedSamples(record: AudioRecord): Boolean {
            val count = record.read(buffer, 0, buffer.size, AudioRecord.READ_NON_BLOCKING)
            check(count >= 0)
            return count > 0
        }
        while (!interrupted && SystemClock.elapsedRealtime() < deadline) {
            if (!gotFrame) frames.acquireLatestImage()?.use { gotFrame = true }
            if (!gotDevice) gotDevice = receivedSamples(device)
            if (!gotMic) gotMic = receivedSamples(mic)
            if (gotFrame && gotDevice && gotMic && !interrupted) return RecoveryStatus.FINISHED
            SystemClock.sleep(20)
        }
        return if (interrupted) RecoveryStatus.CANCELLED else RecoveryStatus.TIMED_OUT
    }
}
