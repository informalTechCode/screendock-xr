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
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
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
import android.util.Log
import androidx.lifecycle.MutableLiveData
import io.github.informaltechcode.quietview.R
import kotlin.concurrent.thread

internal enum class RecoveryStatus(val message: String) {
    READY("Captures the screen, device audio and microphone for 10 seconds after all three start. Nothing is saved."),
    STARTING("Waiting for the first screen frame, device audio and microphone samples…"),
    RECORDING("Recording screen, device audio and microphone for 10 seconds…"),
    FINISHED("Recording stopped. Check whether you can hear audio in the glasses."),
    CANCELLED("Screen recording was cancelled."),
    MIC_REQUIRED("Microphone access is needed for this retry. You can allow it in Android app permissions."),
    MIC_UNAVAILABLE("Recording stopped because Android could not keep the microphone active."),
    AURA_MIC_UNAVAILABLE("Android could not route recording to the Aura microphone. Check the glasses connection and try again."),
    DEVICE_AUDIO_UNAVAILABLE("Recording stopped because Android could not capture device audio."),
    UNAVAILABLE("Android could not start screen recording with device audio and microphone."),
    TIMED_OUT("Recording stopped before all three inputs delivered data.");

    val active get() = this == STARTING || this == RECORDING
}

internal class RecoveryCaptureWindow(private val startedAt: Long) {
    private var hasFrame = false
    private var hasDeviceAudio = false
    private var hasMicrophone = false
    private var recordingSince: Long? = null

    fun update(now: Long, frame: Boolean, deviceAudio: Boolean, microphone: Boolean): RecoveryStatus {
        recordingSince?.let { since ->
            return if (now - since >= 10_000L) RecoveryStatus.FINISHED else RecoveryStatus.RECORDING
        }
        if (now - startedAt >= 30_000L) return RecoveryStatus.TIMED_OUT
        hasFrame = hasFrame || frame
        hasDeviceAudio = hasDeviceAudio || deviceAudio
        hasMicrophone = hasMicrophone || microphone
        if (!(hasFrame && hasDeviceAudio && hasMicrophone)) return RecoveryStatus.STARTING
        recordingSince = now
        return RecoveryStatus.RECORDING
    }
}

class AudioRecoveryService : Service() {
    companion object {
        private const val TAG = "ScreenDockRecovery"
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
        } catch (failure: RuntimeException) {
            Log.w(TAG, "Could not enter foreground recording", failure)
            outcome = RecoveryStatus.UNAVAILABLE
            stopSelf()
            return START_NOT_STICKY
        }

        thread(name = "Audio recovery capture") {
            val result = try {
                captureForRecovery(grant)
            } catch (failure: InputFailure) {
                Log.w(TAG, failure.status.name, failure.cause)
                if (interrupted) RecoveryStatus.CANCELLED else failure.status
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
        interrupted = true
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
            // A tiny surface is sufficient to confirm that the compositor delivered a frame.
            ImageReader.newInstance(64, 64, PixelFormat.RGBA_8888, 2).use { frames ->
                val display = projection.createVirtualDisplay("Audio troubleshooting", frames.width, frames.height,
                    resources.displayMetrics.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    frames.surface, null, null) ?: return RecoveryStatus.UNAVAILABLE
                try {
                    val timing = RecoveryCaptureWindow(SystemClock.elapsedRealtime())
                    val deviceAudio = withInput(RecoveryStatus.DEVICE_AUDIO_UNAVAILABLE) {
                        AudioRecord.Builder().setAudioFormat(format).setAudioPlaybackCaptureConfig(playback).build().also {
                            device = it
                            startRecord(it)
                        }
                    }
                    // Starting playback capture changes the puck's audio routes. Resolve the mic afterwards.
                    val target = if (isAuraAudioPuck()) {
                        val microphone = awaitAuraMicrophone()
                        if (interrupted) return RecoveryStatus.CANCELLED
                        if (microphone == null && hasUsbAudio()) return RecoveryStatus.AURA_MIC_UNAVAILABLE
                        microphone
                    } else null
                    val microphone = withInput(RecoveryStatus.MIC_UNAVAILABLE) {
                        val micFormat = if (target != null && AURA_MIC_RATE in target.sampleRates && AURA_MIC_CHANNELS in target.channelIndexMasks) {
                            AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(AURA_MIC_RATE).setChannelIndexMask(AURA_MIC_CHANNELS).build()
                        } else format
                        AudioRecord.Builder().setAudioFormat(micFormat)
                            .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION).build().also {
                                mic = it
                                if (target != null && !it.setPreferredDevice(target)) return RecoveryStatus.AURA_MIC_UNAVAILABLE
                                startRecord(it)
                            }
                    }
                    return runCapture(frames, deviceAudio, microphone, target, timing)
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

    private fun awaitAuraMicrophone(): AudioDeviceInfo? {
        val manager = getSystemService(AudioManager::class.java)
        val deadline = SystemClock.elapsedRealtime() + 2_000
        while (!interrupted && SystemClock.elapsedRealtime() < deadline) {
            recoveryMicrophone(manager.getDevices(AudioManager.GET_DEVICES_INPUTS))?.let { return it }
            SystemClock.sleep(100)
        }
        return null
    }

    private fun hasUsbAudio() = getSystemService(UsbManager::class.java).deviceList.values.any { device ->
        (0 until device.interfaceCount).any { device.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_AUDIO }
    }

    private fun runCapture(frames: ImageReader, device: AudioRecord, mic: AudioRecord, target: AudioDeviceInfo?,
                           timing: RecoveryCaptureWindow): RecoveryStatus {
        val buffer = ShortArray(4096)
        var previous = RecoveryStatus.STARTING
        fun receivedSamples(record: AudioRecord, failure: RecoveryStatus): Boolean = withInput(failure) {
            val count = record.read(buffer, 0, buffer.size, AudioRecord.READ_NON_BLOCKING)
            check(count >= 0) { "AudioRecord.read returned $count" }
            count > 0
        }
        while (!interrupted) {
            val frame = frames.acquireLatestImage()?.use { true } ?: false
            val deviceAudio = receivedSamples(device, RecoveryStatus.DEVICE_AUDIO_UNAVAILABLE)
            val microphone = receivedSamples(mic, RecoveryStatus.MIC_UNAVAILABLE)
            val routed = if (target != null && microphone) mic.routedDevice else null
            if (routed != null && routed.id != target?.id) return RecoveryStatus.AURA_MIC_UNAVAILABLE
            val state = timing.update(SystemClock.elapsedRealtime(), frame, deviceAudio, microphone && (target == null || routed != null))
            if (interrupted) break
            if (!state.active) return state
            if (state != previous) {
                Log.i(TAG, "Screen frame, device audio and microphone samples received")
                main.post { if (!interrupted) status.value = state }
            }
            previous = state
            SystemClock.sleep(20)
        }
        return RecoveryStatus.CANCELLED
    }
}

private class InputFailure(val status: RecoveryStatus, cause: RuntimeException) : RuntimeException(cause)

private inline fun <T> withInput(status: RecoveryStatus, block: () -> T): T = try {
    block()
} catch (failure: RuntimeException) {
    throw InputFailure(status, failure)
}

private fun startRecord(record: AudioRecord) {
    record.startRecording()
    check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "AudioRecord did not enter recording state" }
}

internal fun recoveryMicrophone(inputs: Array<AudioDeviceInfo>): AudioDeviceInfo? {
    val named = inputs.filter { it.isSource && isAuraUsbPort(it.type, it.productName.toString()) }
    if (named.isNotEmpty()) return named.singleOrNull()
    // The puck masks both USB microphones. Its Aura input keeps the native four-channel, 16 kHz profile.
    return inputs.singleOrNull {
        it.isSource && isMaskedAuraMic(it.type, it.productName.toString(), it.sampleRates, it.channelIndexMasks)
    }
}

private const val AURA_MIC_RATE = 16_000
private const val AURA_MIC_CHANNELS = 0b1111

internal fun isMaskedAuraMic(type: Int, name: String, rates: IntArray, indexMasks: IntArray) =
    type == AudioDeviceInfo.TYPE_BUILTIN_MIC && name == "Android XR Puck" &&
        rates.singleOrNull() == AURA_MIC_RATE && indexMasks.singleOrNull() == AURA_MIC_CHANNELS
