// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.capture

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.util.Log
import java.io.Closeable
import java.io.IOException

object UacCapture {
    /** Run on the audio worker. A separate authorized open has a completion queue distinct from video. */
    fun open(
        manager: UsbManager, device: UsbDevice, requested: AudioMode, allowKernelHandoff: Boolean = false,
        audioAllowed: () -> Boolean = { true },
    ): UacSession {
        val permission = { manager.hasPermission(device) && audioAllowed() }
        if (!UvcDescriptors.isCameraDevice(device) || !permission()) throw audioError(13)
        val connection = manager.openDevice(device) ?: throw audioError(13)
        try {
            val configuration = activeConfiguration(connection)
            val descriptors = connection.rawDescriptors
            if (UvcDescriptors.parse(descriptors, configuration).isEmpty() ||
                requested !in UacDescriptors.parse(descriptors, configuration)
            ) throw audioError(71)
            val allowHandoff = allowKernelHandoff && canHandOffAudio(device, configuration, requested)
            if (!permission()) throw audioError(13)
            val handle = NativePcm.openAudio(
                connection.fileDescriptor, requested.interfaceId, requested.alternate, requested.endpoint,
                requested.packetBytes, requested.serviceInterval, requested.bytesPerSampleFrame,
                requested.sampleRate, requested.rateControl, requested.clockId, requested.controlInterfaceId,
                allowHandoff,
            )
            if (isUsbError(handle)) throw audioError(-handle.toInt())
            try {
                if (!permission()) throw audioError(13)
                val mode = requested.copy(sampleRate = NativePcm.audioRate(handle))
                return UacSession(handle, mode, NativePcm.audioKernelHandoff(handle), permission)
            } catch (error: Throwable) {
                NativePcm.closeAudio(handle)
                throw error
            }
        } finally {
            connection.close()
        }
    }

    private fun canHandOffAudio(device: UsbDevice, configurationId: Int, mode: AudioMode): Boolean {
        val configuration = (0 until device.configurationCount)
            .map(device::getConfiguration).singleOrNull { it.id == configurationId } ?: return false

        // snd-usb-audio may tear down its whole ALSA card on a streaming-interface detach.
        // Only allow handoff for a capture-only audio function with no other audio stream or MIDI.
        return (0 until configuration.interfaceCount).all { index ->
            val usbInterface = configuration.getInterface(index)
            if (usbInterface.interfaceClass != UsbConstants.USB_CLASS_AUDIO) return@all true
            when (usbInterface.interfaceSubclass) {
                1 -> usbInterface.id == mode.controlInterfaceId
                2 -> usbInterface.id == mode.interfaceId && (0 until usbInterface.endpointCount).all {
                    usbInterface.getEndpoint(it).direction == UsbConstants.USB_DIR_IN
                }
                else -> false
            }
        }
    }
}

internal interface PcmInput {
    val mode: AudioMode
    fun read(destination: ByteArray): Int
    fun checkAccess(force: Boolean = false)
    fun stallReason(): String
}

class UacSession internal constructor(
    private var handle: Long,
    override val mode: AudioMode,
    val kernelHandoff: Boolean,
    private val permission: () -> Boolean,
) : Closeable, PcmInput {
    private val time = LongArray(1)
    private var checkAtNanos = 0L
    private var firstReadNanos = 0L
    private val recovery = PcmRecoveryBudget()
    private var gapDetail: String? = null

    @Volatile var lastReadNanos: Long = 0L
        private set

    /** The returned bytes are little-endian PCM. The caller owns and clears its sample buffer. */
    @Synchronized override fun read(destination: ByteArray): Int {
        require(destination.size >= mode.minimumReadBytes)
        if (handle == 0L) return 0
        checkAccess()
        if (firstReadNanos == 0L) firstReadNanos = System.nanoTime()
        val bytes = try {
            val result = NativePcm.readAudio(handle, destination, time)
            when (result) {
                MISSING_ENDPOINT, NO_VALID_PCM -> recoverRead(result, destination)
                -110 -> {
                    recordRecovery("timeout", 110, -1, "stopped")
                    result
                }
                else -> result
            }
        } catch (failure: IOException) {
            close()
            throw failure
        }
        try {
            checkAccess()
        } catch (failure: UsbStreamException) {
            if (bytes > 0) destination.fill(0, 0, bytes)
            throw failure
        }
        if (bytes < 0) {
            close()
            throw pcmReadFailure(-bytes, gapDetail.takeIf { bytes == -110 })
        }
        if (bytes > 0) {
            lastReadNanos = time[0]
            recovery.receivedPcm(time[0] / 1_000_000L)
            gapDetail = null
        }
        return bytes
    }

    private fun recoverRead(fault: Int, destination: ByteArray): Int {
        val missing = fault == MISSING_ENDPOINT
        val error = if (missing) 2 else 110
        if (!missing && !recovery.firstProbeForGap()) return 0

        if (missing) {
            if (!recovery.begin(System.nanoTime() / 1_000_000L)) {
                failRecovery(error, "The endpoint disappeared again before recovery was available.", "limit", -1)
            }
            // Let an endpoint transition already in progress finish without changing any interface.
            val result = passiveReads(destination)
            if (result > 0 || (result < 0 && result != MISSING_ENDPOINT)) {
                if (result < 0) failRecovery(-result, "USB submission initially reported error 2.", "submit", -1)
                recordRecovery("submit", error, -1, "pcm")
                return result
            }
        }

        checkAccess(force = true)
        var active = NativePcm.activeAudioAlternate(handle)
        if (active < 0) {
            if (!missing && active !in OWNERSHIP_ERRORS) {
                gapDetail = "The streaming alternate could not be read."
                return 0
            }
            failRecovery(error, "The streaming alternate could not be read (USB error ${-active}).", "query", -1, -active)
        }
        if (active != 0 && active != mode.alternate) {
            failRecovery(error, "The card selected a different streaming alternate ($active).", "alternate", active)
        }
        if (!missing && active != 0) {
            gapDetail = "The selected alternate remained active without delivering PCM."
            return 0
        }

        if (active == 0) {
            if (!missing && !recovery.begin(System.nanoTime() / 1_000_000L)) {
                gapDetail = "The card returned to idle before another recovery was available."
                return 0
            }
            checkAccess(force = true)
            val drained = NativePcm.drainAudioRequests(handle)
            if (drained < 0) failRecovery(error, "USB requests could not be drained (USB error ${-drained}).", "drain", active, -drained)
            checkAccess(force = true)
            active = NativePcm.restoreIdleAlternate(handle)
            if (active < 0) failRecovery(error, "The idle streaming interface could not be restored (USB error ${-active}).", "select", -1, -active)
            if (active != 0 && active != mode.alternate) {
                failRecovery(error, "The card changed streaming alternate during recovery ($active).", "recheck", active)
            }
            if (active == 0) {
                checkAccess(force = true)
                val rate = NativePcm.restoreAudioRate(handle)
                if (rate < 0) failRecovery(error, "The negotiated sample rate could not be restored (USB error ${-rate}).", "rate", active, -rate)
            }
        }

        val stage = if (active == 0) "reselected" else "active"
        gapDetail = if (active == 0) "The restored streaming alternate did not deliver PCM."
            else "The selected alternate remained active without delivering PCM."
        val result = confirmPcm(destination)
        if (result == MISSING_ENDPOINT) failRecovery(2, "The endpoint was still unavailable after recovery.", stage, active)
        if (result < 0) {
            val detail = if (missing) "${gapDetail.orEmpty()} USB submission initially reported error 2." else gapDetail.orEmpty()
            recordRecovery(stage, -result, active, "stopped")
            throw pcmReadFailure(-result, detail)
        }
        recordRecovery(stage, error, active, "pcm")
        return result
    }

    private fun passiveReads(destination: ByteArray): Int {
        var missing = true
        for (delay in PASSIVE_RETRY_MS) {
            when (val result = retryRead(delay, destination)) {
                0, NO_VALID_PCM -> missing = false
                MISSING_ENDPOINT -> Unit
                else -> return result
            }
        }
        return if (missing) MISSING_ENDPOINT else 0
    }

    private fun confirmPcm(destination: ByteArray): Int {
        val deadline = (lastReadNanos.takeIf { it != 0L } ?: firstReadNanos) + 750_000_000L
        return confirmAudioPcm(deadline, System::nanoTime) { delay -> retryRead(delay, destination) }
    }

    private fun retryRead(delayMs: Long, destination: ByteArray): Int {
        checkAccess(force = true)
        if (delayMs > 0) Thread.sleep(delayMs)
        checkAccess(force = true)
        return NativePcm.readAudio(handle, destination, time)
    }

    override fun stallReason(): String {
        recordRecovery("timeout", 110, -1, "stopped")
        return gapDetail?.let { "selected USB audio stalled. $it" } ?: "selected USB audio stalled"
    }

    private fun failRecovery(error: Int, detail: String, stage: String, alternate: Int, usbError: Int = error): Nothing {
        recordRecovery(stage, usbError, alternate, "stopped")
        throw UsbStreamException(error, "${audioError(error, reading = true).message} $detail")
    }

    private fun recordRecovery(stage: String, error: Int, alternate: Int, outcome: String) {
        Log.i("ScreenDockUsbAudio", "stage=$stage errno=$error alt=$alternate outcome=$outcome")
    }

    @Synchronized override fun close() {
        if (handle != 0L) {
            NativePcm.closeAudio(handle)
            handle = 0L
        }
    }

    override fun checkAccess(force: Boolean) {
        val now = System.nanoTime()
        if (!force && now < checkAtNanos) return
        // On Android versions with microphone privacy, USB permission for audio-capture devices
        // incorporates that privacy state. An already-open FD must not outlive its grant.
        val allowed = try { permission() } catch (_: RuntimeException) { false }
        if (!allowed) {
            close()
            throw audioError(13)
        }
        checkAtNanos = now + 50_000_000L
    }
}

// JNI read results specific to a validated UAC1 kernel handoff.
internal const val MISSING_ENDPOINT = -2003
internal const val NO_VALID_PCM = -2004
private val PASSIVE_RETRY_MS = longArrayOf(4, 12, 32)
private val OWNERSHIP_ERRORS = setOf(-1, -13, -16, -19, -61, -108)

/** Only a read that ran out of time waiting for PCM may reopen the selected input. */
internal class PcmReadTimeout(message: String) : IOException(message)

internal fun pcmReadFailure(error: Int, detail: String? = null): IOException {
    val failure = audioError(error, reading = true)
    val message = listOfNotNull(failure.message, detail).joinToString(" ")
    return if (error == 110) PcmReadTimeout(message) else UsbStreamException(error, message)
}

/** A temporarily accepted submit without PCM belongs to the same recovery until actual data or the deadline. */
internal inline fun confirmAudioPcm(deadline: Long, nowNanos: () -> Long, readAfterMs: (Long) -> Int): Int {
    while (true) {
        val remaining = (deadline - nowNanos()).coerceAtLeast(0)
        val result = readAfterMs(minOf(8L, (remaining + 999_999L) / 1_000_000L))
        if (result != MISSING_ENDPOINT && result != NO_VALID_PCM && result != 0) return result
        if (nowNanos() >= deadline) return if (result == MISSING_ENDPOINT) MISSING_ENDPOINT else -110
    }
}

/** A short gap can be probed once; only actual endpoint loss or an idle alternate spends an episode. */
internal class PcmRecoveryBudget {
    private var probed = false
    private var awaitingHealthyPcm = false
    private var firstHealthyMs = -1L
    private var lastPcmMs = -1L
    private var olderEpisodeMs = -1L
    private var latestEpisodeMs = -1L

    fun firstProbeForGap(): Boolean {
        if (probed) return false
        probed = true
        return true
    }

    fun receivedPcm(nowMs: Long) {
        probed = false
        if (!awaitingHealthyPcm) return
        if (lastPcmMs < 0 || nowMs - lastPcmMs >= 250) firstHealthyMs = nowMs
        lastPcmMs = nowMs
        if (nowMs - firstHealthyMs >= 5_000) awaitingHealthyPcm = false
    }

    fun begin(nowMs: Long): Boolean {
        if (awaitingHealthyPcm || (olderEpisodeMs >= 0 && nowMs - olderEpisodeMs < 60_000)) return false
        olderEpisodeMs = latestEpisodeMs
        latestEpisodeMs = nowMs
        awaitingHealthyPcm = true
        lastPcmMs = -1
        return true
    }
}

private fun audioError(error: Int, reading: Boolean = false): UsbStreamException = UsbStreamException(error, when (error) {
    1, 13 -> "USB audio access was denied by Android or microphone privacy."
    2 -> if (reading) "The selected USB audio endpoint became unavailable while reading (error 2)."
        else "The selected USB audio interface or endpoint was unavailable during setup (error 2)."
    16 -> "USB audio is busy or reserved by the Android audio driver."
    19, 108 -> "The selected USB audio device was disconnected."
    28 -> "There is insufficient USB bandwidth for this audio mode."
    34 -> "The selected card could not provide 44.1 or 48 kHz PCM."
    110 -> "The selected USB audio input timed out."
    2002 -> "The Android USB audio driver owns this card’s audio interface."
    else -> if (reading) "The selected card could not read direct USB audio (error $error)."
        else "The selected card could not start direct USB audio (error $error)."
})

internal object NativePcm {
    init { System.loadLibrary("screendock_xr_usb") }

    external fun openAudio(
        fd: Int, interfaceId: Int, alternate: Int, endpoint: Int, packetBytes: Int, serviceInterval: Int,
        sampleFrame: Int, rate: Int, rateControl: Boolean, clockId: Int, controlInterfaceId: Int,
        allowKernelHandoff: Boolean,
    ): Long
    external fun audioRate(handle: Long): Int
    external fun audioKernelHandoff(handle: Long): Boolean
    external fun readAudio(handle: Long, destination: ByteArray, timestamp: LongArray): Int
    external fun activeAudioAlternate(handle: Long): Int
    external fun drainAudioRequests(handle: Long): Int
    external fun restoreIdleAlternate(handle: Long): Int
    external fun restoreAudioRate(handle: Long): Int
    external fun closeAudio(handle: Long)
}
