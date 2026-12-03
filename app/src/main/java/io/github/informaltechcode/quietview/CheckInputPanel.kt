// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import android.Manifest
import android.app.AlertDialog
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import io.github.informaltechcode.quietview.audio.AudioPlayback
import io.github.informaltechcode.quietview.capture.FrameRateMeter
import io.github.informaltechcode.quietview.capture.InputController
import io.github.informaltechcode.quietview.capture.UsbSpeed
import io.github.informaltechcode.quietview.capture.VideoMode
import java.util.Locale
import kotlin.math.log10
import kotlin.math.roundToInt

internal class CheckInputPanel(
    private val context: Context, private val dialogs: ViewerDialogs,
    private val inputs: InputController, private val audio: AudioPlayback,
) {
    private val style = ViewerStyle(context)
    private val timer = Handler(Looper.getMainLooper())
    private var current: AlertDialog? = null

    fun show(index: Int, onBack: () -> Unit) {
        dismiss()
        val slot = inputs.slots[index]
        val body = dialogs.body()
        fun field(parent: LinearLayout, title: String): TextView {
            parent.addView(style.label(title, 12f, style.muted))
            return style.label("", 15f, style.ink, true).also {
                it.setPadding(0, 0, 0, style.dp(8))
                parent.addView(it)
            }
        }
        dialogs.section(body, "USB input")
        val detection = field(body, "Android device list")
        val grant = field(body, "Access")
        val state = field(body, "Capture")
        val mode = field(body, "Video mode and USB speed")
        val video = field(body, "Frames")
        val lower = style.action("Try lower-bandwidth mode")
        body.addView(lower)
        val trial = field(body, "Mode trial")
        dialogs.section(body, "Audio")
        val source = field(body, "Input signal")
        val meter = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 60
            contentDescription = "Incoming audio peak"
        }
        body.addView(meter)
        val output = field(body, "Playback route")
        val tone = style.action("Play test tone")
        body.addView(tone)
        val toneInfo = style.label("", 14f, style.muted)
        body.addView(toneInfo)
        tone.setOnClickListener { audio.playTestTone() }
        val frameRates = FrameRateMeter()
        val dialog = dialogs.panel("Check input · Display ${index + 1}", body, onBack = onBack)
        current = dialog
        dialog.setOnDismissListener { if (current === dialog) clear() }
        val refresh = object : Runnable {
            override fun run() {
                if (current !== dialog || !dialog.isShowing) return
                val device = slot.device
                val play = slot.play
                val stats = play?.statistics()
                detection.text = when {
                    !inputs.hostAvailable -> "USB host unavailable"
                    device != null -> inputs.name(device)
                    inputs.devices.isNotEmpty() -> "${inputs.devices.size} capture card(s) available"
                    inputs.attachedDeviceCount == 0 -> "Android lists no USB devices"
                    else -> "Android lists USB devices without a recognized video input"
                }
                val camera = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                val usb = when {
                    device == null -> "Choose a card"
                    inputs.hasUsbPermission(device) -> "Granted"
                    else -> "Awaiting grant"
                }
                grant.text = "Camera · ${if (camera) "Granted" else "Required"}   USB · $usb"
                state.text = listOfNotNull(slot.status.label, slot.detail, slot.mjpegSuggestion).joinToString(" · ")
                mode.text = play?.let { "${it.mode.label()} · ${it.speed.label()}" } ?: "Awaiting negotiation"
                val rates = stats?.let { frameRates.update(slot.generation, SystemClock.elapsedRealtime(), it.assembledFrames, it.decodedFrames) }
                val firstFrame = when {
                    stats == null || stats.decodedFrames == 0L -> "Waiting for first picture"
                    play.hasRecentFrame() -> "Receiving picture"
                    else -> "First picture received · waiting for fresh frames"
                }
                video.text = if (rates == null) firstFrame else String.format(Locale.ROOT,
                    "%s · %.1f incoming / %.1f decoded fps", firstFrame, rates.first, rates.second)
                val candidate = inputs.suggestedMode(index)
                val restoring = slot.trial != null
                lower.visibility = if (restoring || candidate != null) View.VISIBLE else View.GONE
                lower.text = if (restoring) "Restore previous mode" else "Try lower-bandwidth mode"
                trial.text = when {
                    restoring -> "Previous mode can be restored"
                    candidate != null -> listOfNotNull(slot.trialMessage, "Suggested · ${candidate.label()}").joinToString("\n")
                    else -> slot.trialMessage ?: "No lower-bandwidth mode available"
                }
                lower.setOnClickListener {
                    if (restoring) inputs.restoreMode(index) else candidate?.let { inputs.tryMode(index, it) }
                }
                val active = audio.selected == index
                val pcm = audio.statistics
                val db = if (active && pcm.peak > 0) (20 * log10(pcm.peak / 32768.0)).roundToInt() else -60
                meter.progress = if (active) (60 + db).coerceIn(0, 60) else 0
                source.text = when {
                    !active && (slot.play == null || slot.audioChoices.isEmpty()) -> "Audio unavailable"
                    !active -> "Muted for this display"
                    audio.pausedForFocus -> "Paused · temporary audio focus loss"
                    !pcm.receivingPcm -> "Waiting for USB audio samples"
                    pcm.peak == 0 -> "Receiving silence"
                    else -> "$db dBFS peak"
                }
                output.text = audio.routeName?.let { "$it · ${pcm.underruns} underruns" } ?: audio.status
                tone.isEnabled = !audio.testTone.playing && !audio.pausedForFocus
                toneInfo.text = audio.testTone.status
                timer.postDelayed(this, 250)
            }
        }
        refresh.run()
    }

    fun dismiss() {
        val previous = current ?: return
        clear()
        previous.dismiss()
    }

    private fun clear() {
        current = null
        timer.removeCallbacksAndMessages(null)
        audio.testTone.stop()
    }
}

internal fun VideoMode.label() = String.format(Locale.ROOT, "%s · %d × %d · %.2f fps", format.name, width, height, frameRate)

internal fun UsbSpeed.label() = when (this) {
    UsbSpeed.UNKNOWN -> "Unknown USB speed"
    UsbSpeed.LOW -> "USB Low Speed"
    UsbSpeed.FULL -> "USB Full Speed"
    UsbSpeed.HIGH -> "USB 2 High Speed"
    UsbSpeed.WIRELESS -> "Wireless USB"
    UsbSpeed.SUPER -> "USB SuperSpeed"
    UsbSpeed.SUPER_PLUS -> "USB SuperSpeedPlus"
}
