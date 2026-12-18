// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbConfiguration
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Binder
import android.os.Bundle
import android.os.Parcel
import android.view.ViewGroup
import io.github.informaltechcode.quietview.capture.InputController
import io.github.informaltechcode.quietview.capture.InputStatus
import io.github.informaltechcode.quietview.capture.CaptureCardIdentity
import io.github.informaltechcode.quietview.capture.ModePreference
import io.github.informaltechcode.quietview.capture.ReconnectInput
import io.github.informaltechcode.quietview.capture.UsbPromptLease
import io.github.informaltechcode.quietview.capture.VideoFormat
import io.github.informaltechcode.quietview.capture.connectionKey
import io.github.informaltechcode.quietview.geometry.INPUT_LIMIT
import io.github.informaltechcode.quietview.geometry.LayoutStore
import io.github.informaltechcode.quietview.geometry.Plane
import io.github.informaltechcode.quietview.geometry.Size
import io.github.informaltechcode.quietview.peer.peerPackages
import io.github.informaltechcode.quietview.render.SceneView
import io.github.informaltechcode.quietview.setups.CardModel
import io.github.informaltechcode.quietview.setups.NamedSetup
import io.github.informaltechcode.quietview.setups.SavedInput
import io.github.informaltechcode.quietview.setups.SetupLibrary
import io.github.informaltechcode.quietview.setups.ViewerSetup
import java.util.UUID
import kotlin.math.abs
import org.json.JSONObject

// UsbDevice has a public parcel creator but no public constructor. Only identity is used by the preview.
private fun setupCard(port: Int): UsbDevice {
    val parcel = Parcel.obtain()
    try {
        parcel.writeString("/dev/bus/usb/001/$port")
        parcel.writeInt(0x1234)
        parcel.writeInt(0x5678)
        repeat(3) { parcel.writeInt(0) } // class, subclass, protocol
        parcel.writeString("Fixture")
        parcel.writeString("Card $port")
        parcel.writeString("1.0")
        parcel.writeStrongBinder(Binder())
        parcel.writeParcelableArray(emptyArray<UsbConfiguration>(), 0)
        repeat(5) { parcel.writeInt(0) } // Android's optional audio, MIDI and video capabilities
        parcel.setDataPosition(0)
        return UsbDevice.CREATOR.createFromParcel(parcel)
    } finally {
        parcel.recycle()
    }
}

internal fun ViewerInstrumentation.checkCaptureDetachKeepsAssignment() {
    checkVisibleAndHiddenDetach()
    checkUsbPermissionDialogContention()
}

private fun ViewerInstrumentation.checkVisibleAndHiddenDetach() = mainCall {
    val stopping = mutableListOf<Int>()
    val inputs = InputController(targetContext, {}, stopping::add)
    try {
        inputs.show()
        val card = setupCard(999)
        val mode = ModePreference(VideoFormat.MJPEG, 1920, 1080, 333_333)
        val identity = CaptureCardIdentity(card.vendorId, card.productId, "fixture-a", false)
        val slot = inputs.slots[1]
        fun assign(assignment: CaptureCardIdentity) {
            slot.device = card
            slot.cardIdentity = assignment
            slot.status = InputStatus.ACTIVE
            slot.preference = mode
            slot.openingMode = mode
        }
        assign(identity)
        inputs.rescan()
        val waiting = field(inputs, "disconnected") as Map<*, *>
        check(slot.status == InputStatus.DETACHED && slot.device == null && inputs.source(1) == null)
        check(stopping == listOf(1) && waiting[1] == ReconnectInput(identity, mode, mode))
        check(!inputs.saveState().containsKey("1")) { "Reconnect identity must stay in memory" }
        inputs.hide()
        inputs.show()
        check(waiting[1] == ReconnectInput(identity, mode, mode))
        inputs.stop(1)
        inputs.rescan()
        check(waiting.isEmpty() && slot.status == InputStatus.EMPTY)

        val twin = identity.copy(portPath = "hub/2").observeModel(listOf(identity.serial, identity.serial))
        assign(twin)
        inputs.hide()
        val receiver = field(inputs, "events") as BroadcastReceiver
        fun detached(device: UsbDevice) = receiver.onReceive(targetContext,
            Intent(UsbManager.ACTION_USB_DEVICE_DETACHED).putExtra(UsbManager.EXTRA_DEVICE, device))
        detached(setupCard(998))
        check(slot.status == InputStatus.PAUSED && waiting.isEmpty())
        detached(card)
        check(slot.status == InputStatus.DETACHED && slot.device == null)
        check(waiting[1] == ReconnectInput(twin, mode, mode))
        inputs.show()
        check(waiting[1] == ReconnectInput(twin, mode, mode))
    } finally {
        inputs.close()
    }
}

private fun ViewerInstrumentation.checkUsbPermissionDialogContention() {
    val packages = listOf(targetContext.packageName) + peerPackages(targetContext.packageName)
    val testUser = System.nanoTime()
    val addresses = packages.map { UsbPromptLease.address(it, testUser) }
    check(addresses.size == 3 && addresses.distinct().size == 1)
    val controllers = mainCall {
        List(3) { index ->
            InputController(targetContext, {}, {}).apply {
                show()
                slots[0].device = setupCard(990 + index)
                slots[0].status = InputStatus.PERMISSION
            }
        }
    }
    val slots = controllers.map { it.slots[0] }
    fun acquire(index: Int) = slots[index].tryAcquirePermissionLease(addresses[index])
    try {
        mainCall {
            check(acquire(0) && !acquire(1) && !acquire(2))
            val first = slots[0]
            val action = field(controllers[0], "permissionAction") as String
            val result = Intent(action).setPackage(targetContext.packageName).putExtra("slot", 0)
            first.permissionIntent = PendingIntent.getBroadcast(targetContext, 0, result, PendingIntent.FLAG_IMMUTABLE)
            val receiver = field(controllers[0], "permissions") as BroadcastReceiver
            receiver.onReceive(targetContext, result.putExtra("generation", first.generation - 1))
            check(first.permissionIntent != null && !acquire(1))
            receiver.onReceive(targetContext, result.putExtra("generation", first.generation))
            check(first.permissionIntent == null && !acquire(1)) { "Another prompt could open before SystemUI finishes" }
        }
        await { acquire(1) }
        mainCall {
            check(!acquire(2))
            controllers[1].stop(0)
            check(acquire(2)) { "Stopping the owner left the third requester blocked" }
            val receiver = field(controllers[2], "events") as BroadcastReceiver
            receiver.onReceive(targetContext, Intent(UsbManager.ACTION_USB_DEVICE_DETACHED)
                .putExtra(UsbManager.EXTRA_DEVICE, checkNotNull(slots[2].device)))
            check(slots[2].status == InputStatus.DETACHED && acquire(0)) { "Detach left the prompt lease held" }
        }
    } finally {
        mainCall {
            slots.forEach { it.releasePermissionRequest() }
            controllers.forEach { it.close() }
        }
    }
}

internal fun ViewerInstrumentation.checkSetupHotplug() {
    val activity = startActivitySync(Intent(targetContext, ViewerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    val dialogs = mainCall { ViewerDialogs(activity) }
    try {
        mainCall {
            val first = setupCard(11)
            val second = setupCard(12)
            val model = CardModel(first.vendorId, first.productId, "Card", false)
            val setup = ViewerSetup(listOf(SavedInput(Plane(0), model, null)), null, false)
            val named = NamedSetup(UUID.randomUUID().toString(), "Hot-plug fixture", setup)
            var available = emptyList<UsbDevice>()
            var applied: JSONObject? = null
            val menus = SetupMenus(dialogs, SetupLibrary(activity), emptyList(), activity.packageName,
                { true }, { true }, { setup }, { available }, { it.productName.orEmpty() }, { local, _ -> applied = local })
            fun preview() = SetupMenus::class.java.getDeclaredMethod("preview", NamedSetup::class.java)
                .apply { isAccessible = true }.invoke(menus, named)
            fun panel() = (field(dialogs, "current") as AlertDialog).window!!.decorView
            fun load() = checkNotNull(find(panel(), "Load setup"))

            preview()
            check(find(panel(), "Display 1 · Missing · Card") != null)
            available = listOf(first)
            check(load().performClick() && applied == null)
            check(find(panel(), "Display 1 · Card 11") != null)
            check(load().performClick())
            check(applied?.getJSONObject("keys")?.getString("0") == first.connectionKey)

            applied = null
            preview()
            check(find(panel(), "Display 1 · Card 11") != null)
            available = listOf(first, second)
            check(load().performClick() && applied == null)
            check(find(panel(), "Display 1 · Choose which card") != null && !load().isEnabled)
        }
    } finally {
        mainCall { dialogs.dismissCurrent(); activity.finish() }
    }
}

internal fun ViewerInstrumentation.checkViewerStateRecovery() {
    var activity = startActivitySync(Intent(targetContext, ViewerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    val initialLayout = mainCall { field(activity, "layout") as LayoutStore }
    val visible = mainCall { initialLayout.visible }
    val planes = mainCall { (0 until INPUT_LIMIT).map(initialLayout::get) }
    val monitor = addMonitor(ViewerActivity::class.java.name, null, false)
    try {
        val selection = 1 to "/dev/bus/usb/001/missing/4660/22136"
        mainCall {
            check((field(activity, "inputs") as InputController).devices.isEmpty())
            initialLayout.replace(listOf(Plane(0), Plane(1, size = Size(1.5f, 1f), locked = true)))
            activity.javaClass.getDeclaredField("pending").apply { isAccessible = true }.set(activity, selection)
            val state = Bundle()
            callActivityOnSaveInstanceState(activity, state)
            check(state.getInt("pendingCameraSlot", -1) == selection.first && state.getString("pendingCameraCard") == selection.second)
            activity.recreate()
        }
        val old = activity
        activity = checkNotNull(waitForMonitorWithTimeout(monitor, 10_000)) { "Viewer activity did not recreate" }
        check(activity !== old)
        waitForIdleSync()
        mainCall {
            if (activity.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                val picker = field(activity, "captureDialog") as AlertDialog
                check(picker.window?.attributes?.title == "Capture for Display 2")
                picker.dismiss()
            } else {
                check(field(activity, "pending") == selection)
            }
            activity.javaClass.getDeclaredField("pending").apply { isAccessible = true }.set(activity, null)
            checkLockedSteppers(activity)
        }

        val scene = mainCall { field(activity, "preview") as SceneView }
        await { field(scene, "worker")?.let { field(it, "presented") == true } == true }
        mainCall {
            val parent = scene.parent as ViewGroup
            val index = parent.indexOfChild(scene)
            val params = scene.layoutParams
            @Suppress("UNCHECKED_CAST")
            (field(scene, "onFailure") as () -> Unit)()
            check(field(activity, "renderFailed") == true)
            parent.removeView(scene)
            parent.addView(scene, index, params)
        }
        await { field(activity, "renderFailed") == false }
    } finally {
        removeMonitor(monitor)
        mainCall {
            val layout = field(activity, "layout") as LayoutStore
            layout.replace(visible)
            layout.update(planes)
            activity.finish()
        }
    }
}

private fun ViewerInstrumentation.checkLockedSteppers(activity: Activity) {
    val layout = field(activity, "layout") as LayoutStore
    activity.javaClass.getDeclaredMethod("editPlane", Int::class.javaPrimitiveType).apply { isAccessible = true }
        .invoke(activity, 1)
    val dialog = actionWindow(activity, "Done")
    try {
        val before = layout[1].size
        for (label in listOf("Width Larger", "Height Smaller")) {
            val previous = layout[1].size
            val button = views(dialog).single { it.contentDescription == label }
            check(button.performClick())
            val size = layout[1].size
            check(size != previous && abs(size.width / size.height - before.width / before.height) < .001f)
        }
    } finally {
        checkNotNull(find(dialog, "Done")).performClick()
    }
}
