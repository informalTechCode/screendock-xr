// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import android.app.AlertDialog
import androidx.core.view.isVisible
import io.github.informaltechcode.quietview.render.ScenePointer
import io.github.informaltechcode.quietview.tracking.GlassesDisplayMode
import io.github.informaltechcode.quietview.tracking.GlassesTracking
import io.github.informaltechcode.quietview.workspace.ExternalWorkspace

/** Phone controls for the currently open external presentation. */
internal class GlassesDisplaySettings(
    private val dialogs: ViewerDialogs,
    private val external: ExternalWorkspace,
    private val tracking: GlassesTracking,
    private val redraw: () -> Unit,
) {
    var brightness = 100
        private set
    private var session: ScenePointer? = null
    private var dialog: AlertDialog? = null
    private var refreshReadings: (() -> Unit)? = null

    fun update() {
        if (session !== external.pointer) {
            session = external.pointer
            brightness = 100
            dialog?.dismiss()
        }
        if (dialog?.isShowing == true) refreshReadings?.invoke()
    }

    fun show(message: String? = null) {
        val opened = external.pointer ?: return
        val pane = dialogs.body()
        dialogs.section(pane, external.status)
        val output = dialogs.note(pane, "")
        val refresh = dialogs.action(pane, "Refresh rate") {
            val rates = external.refreshRates() ?: return@action
            val choices = listOf("Automatic") + rates.modes.map { it.rateLabel }
            val ids = listOf(0) + rates.modes.map { it.id }
            watch(dialogs.picker("Refresh rate", choices, ids.indexOf(rates.preferredModeId)) { index ->
                val accepted = external.requestRefreshRate(rates, ids[index])
                if (external.pointer === opened) show(if (accepted) null else "The available refresh rates changed. Choose again.")
            })
        }
        dialogs.section(pane, "Workspace brightness")
        dialogs.note(pane, "Dims every video feed in the glasses for this workspace.")
        dialogs.brightnessSlider(pane, "Workspace brightness", brightness) { value ->
            if (external.pointer === opened) {
                brightness = value
                redraw()
            }
        }
        if (external.status.contains("aura", ignoreCase = true)) {
            dialogs.note(pane, "For Aura hardware brightness, press + or − under the right temple. For color, open Display in the glasses’ menu.")
        }
        val aura = dialogs.action(pane, "Aura input mode") {
            val token = tracking.auraInputSession ?: return@action
            val modes = listOf(GlassesDisplayMode.MONO, GlassesDisplayMode.SIDE_BY_SIDE)
            watch(dialogs.picker("Aura input mode", listOf("2D", "Side-by-side")) { index ->
                val queued = tracking.requestAuraInput(modes[index], token)
                if (external.pointer === opened) show(if (queued) null else "The glasses are busy or disconnected.")
            })
        }
        val inputMode = dialogs.note(pane, "")
        val hardwareBrightness = dialogs.action(pane, "Glasses brightness") {
            val device = tracking.rokidBrightness() ?: return@action
            val levels = device.choices.toList()
            watch(dialogs.picker("${device.modelName} brightness", levels.map(device::label), levels.indexOf(device.value)) { index ->
                if (external.pointer !== opened) return@picker
                show("Requesting glasses brightness…")
                val resultPanel = dialog
                tracking.setRokidBrightness(device, levels[index]) { verified ->
                    if (dialog === resultPanel && resultPanel?.isShowing == true && external.pointer === opened) {
                        show(if (verified) null else "The glasses did not confirm the requested brightness.")
                    }
                }
            })
        }
        val hardwareLevel = dialogs.note(pane, "")
        if (message != null) dialogs.note(pane, message)
        watch(dialogs.panel(TITLE, pane)) {
            val rates = external.refreshRates()
            val active = rates?.active
            val preference = rates?.modes?.find { it.id == rates.preferredModeId }?.rateLabel ?: "Automatic"
            val summary = if (active == null) "Waiting for Android display information." else
                "Active Android output · ${active.width} × ${active.height} · ${active.rateLabel}\nRequested refresh rate · $preference"
            if (output.text != summary) output.text = summary
            refresh.isEnabled = rates?.modes?.isNotEmpty() == true
            aura.isVisible = tracking.auraInputSession != null
            val mode = active?.let { tracking.auraInputStatus(it.width, it.height) }
            inputMode.isVisible = mode != null
            if (mode != null && inputMode.text != mode) inputMode.text = mode
            val rokid = tracking.rokidBrightness()
            hardwareBrightness.isVisible = rokid != null
            hardwareLevel.isVisible = rokid != null
            if (rokid != null) {
                val level = "${rokid.modelName} · ${rokid.label(rokid.value)}"
                if (hardwareLevel.text != level) hardwareLevel.text = level
            }
        }
    }

    private fun watch(next: AlertDialog, readings: (() -> Unit)? = null) {
        dialog?.dismiss()
        dialog = next
        refreshReadings = readings
        next.setOnDismissListener {
            if (dialog === next) {
                dialog = null
                refreshReadings = null
            }
        }
        readings?.invoke()
    }

    companion object {
        const val TITLE = "Glasses display settings"
    }
}
