// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Bundle
import android.os.SystemClock
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import io.github.informaltechcode.quietview.audio.AudioPlayback
import io.github.informaltechcode.quietview.audio.glassesAudioTarget
import io.github.informaltechcode.quietview.audio.isAuraAudioPuck
import io.github.informaltechcode.quietview.audio.outputLabel
import io.github.informaltechcode.quietview.capture.InputController
import io.github.informaltechcode.quietview.capture.UvcSession
import io.github.informaltechcode.quietview.capture.VideoFormat
import io.github.informaltechcode.quietview.capture.VideoMode
import io.github.informaltechcode.quietview.capture.connectionKey
import java.util.concurrent.atomic.AtomicReference

/** Opt-in live fixture. The supplied card must already have USB permission in Companion 2. */
internal fun ViewerInstrumentation.checkPhysicalAuraCardRetry(cardPath: String, modeArg: String?, secondsArg: String?) {
    require(modeArg == null || modeArg == "mjpeg1080p30") { "Supported auraRetryMode is mjpeg1080p30" }
    val seconds = secondsArg?.let { checkNotNull(it.toIntOrNull()) { "auraRetrySeconds must be an integer" } } ?: 0
    require(seconds in 0..120) { "auraRetrySeconds must be between 0 and 120" }
    check(isAuraAudioPuck() && targetContext.packageName.removeSuffix(".debug") ==
        "io.github.informaltechcode.quietview.companion2") { "This fixture requires Companion 2 on axrpuck" }
    require(Regex("/dev/bus/usb/[0-9]+/[0-9]+").matches(cardPath)) { "Supply the exact USB device path" }
    val usb = checkNotNull(targetContext.getSystemService(UsbManager::class.java))
    val card = checkNotNull(usb.deviceList[cardPath]) { "Card is not attached at $cardPath" }
    check(targetContext.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED &&
        usb.hasPermission(card)) { "Companion 2 needs its existing camera and USB grants for $cardPath" }
    val manager = checkNotNull(targetContext.getSystemService(AudioManager::class.java))
    val activity = startActivitySync(Intent(targetContext, ViewerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    try {
        val inputs = field(activity, "inputs") as InputController
        val pairing = field(activity, "pairing") as ViewerPairing
        val available = ViewerActivity::class.java.getDeclaredMethod("availableCards", Int::class.javaPrimitiveType)
            .apply { isAccessible = true }
        fun availableCards() = (available.invoke(activity, 0) as List<*>).filterIsInstance<UsbDevice>()
        val slot = inputs.slots.first()
        val audio = field(activity, "audio") as AudioPlayback
        val output = field(audio, "output") as AtomicReference<*>
        fun track() = output.get() as? AudioTrack
        var report = ""
        var observed: UvcSession? = null
        var requiredMode: VideoMode? = null
        fun snapshot(): String {
            val session = observed ?: slot.play
            val mode = session?.mode ?: slot.attemptedMode
            return "card=${slot.device?.deviceName} video=${slot.status} detail=${slot.detail} " +
                "failure=${session?.failure} mode=${mode?.format} ${mode?.width}x${mode?.height} " +
                "interval100ns=${mode?.interval100ns} interface=${mode?.interfaceNumber} " +
                "formatIndex=${mode?.formatIndex} frameIndex=${mode?.frameIndex} USB=${session?.speed} " +
                "stats=${session?.statistics()} audio=${audio.status} " +
                "route=${audio.routeName} pcm=${audio.statistics.receivingPcm} report=$report " +
                "visible=${field(activity, "visible")} screenAvailable=${field(activity, "screenAvailable")} " +
                "windowFocus=${activity.hasWindowFocus()} granted=${inputs.stillGranted(card)} " +
                "inventory=${inputs.devices.map { it.deviceName }} available=${availableCards().map { it.deviceName }} " +
                "peerOwner=${pairing.owner(card.connectionKey)?.name} " +
                "peers=${pairing.peers.associate { it.name to it.status.toString() }}"
        }
        fun observe(description: String, ready: () -> Boolean) {
            val deadline = SystemClock.uptimeMillis() + 25_000
            while (SystemClock.uptimeMillis() < deadline) {
                if (mainCall {
                    if (observed?.failure != null) error("Capture failed waiting for $description. ${snapshot()}")
                    ready()
                }) return
                SystemClock.sleep(80)
            }
            error("Timed out waiting for $description. ${mainCall { snapshot() }}")
        }
        observe("visible viewer with an available, granted $cardPath") {
            if (field(activity, "visible") != true || field(activity, "screenAvailable") != true ||
                !inputs.stillGranted(card) || availableCards().none { it.connectionKey == card.connectionKey }) return@observe false
            (field(activity, "captureDialog") as? AlertDialog)?.dismiss()
            if (slot.device?.deviceName != cardPath || slot.play == null) {
                // Enter at the same selection handler as the capture picker, with its exact device.
                ViewerActivity::class.java.getDeclaredMethod("requestCapture", Int::class.javaPrimitiveType, UsbDevice::class.java)
                    .apply { isAccessible = true }.invoke(activity, 0, card)
            }
            if (field(activity, "desiredAudioSlot") != 0) {
                pairing.changeAudio(0)
            }
            true
        }
        if (modeArg != null) {
            observe("descriptors for $cardPath") { slot.device?.deviceName == cardPath && slot.choices.isNotEmpty() }
            mainCall {
                val mode = checkNotNull(slot.choices.singleOrNull {
                    it.format == VideoFormat.MJPEG && it.width == 1920 && it.height == 1080 && it.interval100ns == 333333
                }) { "No unique MJPEG 1920x1080 descriptor at 333333 on $cardPath" }
                check(slot.device?.deviceName == cardPath && usb.hasPermission(card))
                requiredMode = mode
                if (slot.requested != mode || slot.play?.mode != mode) inputs.selectMode(0, mode)
            }
        }
        observe("live Display 1 card audio before stopping it") {
            val playing = slot.play
            if (playing != null && (requiredMode == null || playing.mode == requiredMode)) observed = playing
            observed != null && playing === observed && slot.device?.deviceName == cardPath && playing?.hasRecentFrame() == true &&
                audio.selected == 0 && audio.statistics.receivingPcm && track()?.playState == AudioTrack.PLAYSTATE_PLAYING
        }
        val session = mainCall { checkNotNull(slot.play) }
        val original = mainCall { checkNotNull(track()) }
        var releasedAt = 0L
        var reopenedAt = 0L
        mainCall {
            val chrome = field(activity, "chrome") as ViewerControls
            chrome.showMenu()
            check(chrome.audio.performClick())
        }
        waitForIdleSync()
        val initialFrames = mainCall {
            val picker = actionWindow(activity, "Retry glasses audio")
            val message = views(picker).filterIsInstance<TextView>().single {
                it.text.startsWith("Retry pauses this card")
            }
            message.doAfterTextChanged {
                report = it.toString()
                if (report.startsWith("Card audio released.")) releasedAt = SystemClock.uptimeMillis()
                if (report.startsWith("Display 1 card audio reopened on ")) reopenedAt = SystemClock.uptimeMillis()
            }
            audio.mute()
            check(field(activity, "desiredAudioSlot") == 0 && audio.selected == null && track() == null)
            val frames = session.statistics().decodedFrames
            check(checkNotNull(find(picker, "Retry glasses audio")).performClick())
            frames
        }
        observe("video advancing during the released-audio interval") {
            releasedAt > 0 && track() == null && slot.play === session && session.statistics().decodedFrames > initialFrames
        }
        val duringFrames = mainCall { session.statistics().decodedFrames }
        observe("the retry button to report reopened audio on the same card") {
            reopenedAt > 0 && slot.device?.deviceName == cardPath && slot.play === session &&
                audio.selected == 0 && audio.statistics.receivingPcm && session.hasRecentFrame()
        }
        val fresh = mainCall { checkNotNull(track()) }
        val firstPosition = mainCall { fresh.playbackHeadPosition }
        observe("the reopened AudioTrack to consume card PCM") {
            track() === fresh && fresh.playState == AudioTrack.PLAYSTATE_PLAYING && fresh.playbackHeadPosition != firstPosition
        }
        val details = mainCall {
            check(fresh !== original && reopenedAt - releasedAt >= 5_000) { "Invalid retry timing: ${reopenedAt - releasedAt} ms" }
            val target = checkNotNull(glassesAudioTarget(manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)))
            val actual = checkNotNull(fresh.routedDevice)
            check(actual.id == target.device.id && fresh.preferredDevice?.id == target.preferredDevice?.id)
            check(report.contains(actual.outputLabel()) && audio.routeName == actual.outputLabel())
            val afterFrames = session.statistics().decodedFrames
            check(afterFrames > duringFrames && slot.play === session && slot.device?.deviceName == cardPath)
            "Display 1 ${card.productName} $cardPath; video frames $initialFrames -> $duringFrames -> $afterFrames; " +
                "released to reopened ${reopenedAt - releasedAt} ms; current ${actual.outputLabel()} " +
                "type=${actual.type} id=${actual.id}, preferred=${fresh.preferredDevice?.id ?: "none"}; " +
                "track head $firstPosition -> ${fresh.playbackHeadPosition}, sample rate ${fresh.sampleRate}, " +
                "PCM=${audio.statistics.receivingPcm}, signal=${audio.statistics.signalPresent}, " +
                "underruns=${fresh.underrunCount}; $report"
        }
        sendStatus(0, Bundle().apply { putString("stream", details) })
        val routeId = mainCall { checkNotNull(fresh.routedDevice).id }
        val observationStart = SystemClock.uptimeMillis()
        val deadline = observationStart + seconds * 1_000L
        var lastFrames = mainCall { session.statistics().decodedFrames }
        var lastHead = firstPosition
        var lastVideoAt = observationStart
        var lastAudioAt = observationStart
        var lastPcmAt = observationStart
        while (SystemClock.uptimeMillis() < deadline) {
            SystemClock.sleep(minOf(500L, (deadline - SystemClock.uptimeMillis()).coerceAtLeast(0L)))
            mainCall {
                val now = SystemClock.uptimeMillis()
                fun failed(why: String): Nothing = error("$why at ${now - reopenedAt} ms after reopen. ${snapshot()}")
                if (slot.device?.deviceName != cardPath || slot.play !== session || session.failure != null) {
                    failed("Video capture stopped or changed")
                }
                if (track() !== fresh || audio.selected != 0 || fresh.playState != AudioTrack.PLAYSTATE_PLAYING ||
                    fresh.routedDevice?.id != routeId) failed("Audio track stopped or changed route")
                val frames = session.statistics().decodedFrames
                if (frames > lastFrames) lastVideoAt = now
                lastFrames = frames
                val head = fresh.playbackHeadPosition
                if (head != lastHead) lastAudioAt = now
                lastHead = head
                if (audio.statistics.receivingPcm) lastPcmAt = now
                if (now - lastVideoAt > maxOf(2_500L, session.mode.frameIntervalNanos * 4 / 1_000_000L)) failed("Video stalled")
                if (now - lastAudioAt > 2_500 || now - lastPcmAt > 2_500) failed("Audio stalled")
            }
        }
        val finalState = mainCall {
            "Observed ${SystemClock.uptimeMillis() - observationStart} ms; routeId=$routeId " +
                "head=$firstPosition->${fresh.playbackHeadPosition} underruns=${fresh.underrunCount}. ${snapshot()}"
        }
        sendStatus(0, Bundle().apply { putString("stream", finalState) })
    } finally {
        mainCall { activity.finish() }
    }
}
