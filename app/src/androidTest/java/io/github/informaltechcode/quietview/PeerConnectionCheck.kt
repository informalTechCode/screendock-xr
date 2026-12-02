// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

import android.app.Activity
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.SystemClock
import android.view.KeyEvent
import android.view.WindowManager
import android.view.inspector.WindowInspector
import android.widget.TextView
import io.github.informaltechcode.quietview.capture.InputController
import io.github.informaltechcode.quietview.geometry.Plane
import io.github.informaltechcode.quietview.peer.PROTOCOL
import io.github.informaltechcode.quietview.peer.PeerLink
import io.github.informaltechcode.quietview.peer.PeerSession
import io.github.informaltechcode.quietview.peer.ViewerRole
import io.github.informaltechcode.quietview.peer.ViewerPeerService
import io.github.informaltechcode.quietview.peer.WorkspaceHandoff
import io.github.informaltechcode.quietview.peer.peerUid
import io.github.informaltechcode.quietview.setups.NamedSetup
import io.github.informaltechcode.quietview.setups.SavedInput
import io.github.informaltechcode.quietview.setups.SetupLibrary
import io.github.informaltechcode.quietview.setups.ViewerSetup
import io.github.informaltechcode.quietview.workspace.AuraWorkspace
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

private const val PRIMARY = "io.github.informaltechcode.quietview"

/** Opt-in checks orchestrated on an emulator with known installed packages by check_viewer_pair.py. */
internal fun ViewerInstrumentation.checkPeerConnection(case: String) {
    if (case == "shared-audio" || case == "shared-audio-mute") return checkPairedAudioFocus(case == "shared-audio-mute")
    if (case == "suite") return checkViewerSuite()
    if (case == "setup-host") return runSetupHost()
    val context = targetContext
    check(context.packageName == "$PRIMARY.companion.debug" ||
        case in setOf("restore", "restore-all", "cross-build") && context.packageName == "$PRIMARY.companion2.debug")
    val activity = startActivitySync(Intent(context, ViewerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    val connected = CountDownLatch(1)
    lateinit var link: PeerLink
    mainCall {
        link = PeerLink(activity) { if (link.connected) connected.countDown() }
        link.start()
    }
    fun request(action: String, data: JSONObject = JSONObject()) = peerRequest(link, action, data)
    try {
        check(link.sibling == "$PRIMARY.debug")
        if (case == "standalone") {
            check(context.peerUid() == null)
            check(!mainCall { link.connected || link.launch() })
            check(request("status") == null)
            check(!activity.isFinishing)
            val workspace = field(activity, "xr") as? AuraWorkspace
            if (workspace != null) {
                await { workspace.available }
                showWorkspaceConfirmation(activity)
                selectWorkspaceAction("Enter Workspace")
                await { workspace.active }
            }
            return
        }
        check(connected.await(8, TimeUnit.SECONDS)) { "Trusted peer did not reply" }
        check(context.peerUid() != null && context.peerUid() != Process.myUid())
        check(request("status") != null)
        when (case) {
            "restore" -> checkRestoredViewers(activity as ViewerActivity, ::request)
            "restore-all" -> checkRestoredViewers(activity as ViewerActivity, ::request, allViewers = true)
            "cross-build" -> {
                // The driver independently verifies the release package/service is installed first.
                check(context.checkSelfPermission("$PRIMARY.PEER_ACCESS") == PackageManager.PERMISSION_DENIED)
                val connection = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName, service: IBinder) = Unit
                    override fun onServiceDisconnected(name: ComponentName) = Unit
                }
                val intent = Intent().setComponent(ComponentName(PRIMARY, ViewerPeerService::class.java.name))
                val bound = mainCall {
                    try { context.bindService(intent, connection, Context.BIND_AUTO_CREATE) }
                    catch (_: SecurityException) { false }
                }
                if (bound) mainCall { context.unbindService(connection) }
                check(!bound) { "Debug Companion was able to bind to Release ScreenDock XR" }
            }
            "paired" -> {
                val first = ViewerSetup(listOf(SavedInput(Plane(0, label = "Laptop"), null, null)), 0, false)
                val second = ViewerSetup(listOf(SavedInput(Plane(0, brightness = 35, label = "Console"), null, null)), null, false)
                val pair = NamedSetup(UUID.randomUUID().toString(), "Instrumentation pair", first, second)
                val id = JSONObject().put("id", pair.id)
                try {
                    check(request("save", pair.copy(companion = null).encode()) == null)
                    check(request("save", pair.encode()) != null)
                    check(NamedSetup.decode(checkNotNull(request("read", id))) == pair)
                    val renamed = pair.copy(name = "Renamed pair")
                    check(request("save", renamed.encode()) != null)
                    check(NamedSetup.decode(checkNotNull(request("read", id))) == renamed)
                    val rows = checkNotNull(request("list")).getJSONArray("rows")
                    check((0 until rows.length()).any { rows.getJSONObject(it).getString("id") == pair.id })
                    check(SetupLibrary(context).list().none { it.id == pair.id }) { "Paired setup leaked into Companion storage" }
                } finally {
                    check(request("delete", id) != null) { "Could not delete paired fixture" }
                }
                check(request("read", id) == null)
                ownPackageCannotActAsPeer(context)
                check(mainCall { link.launch() }) { "Could not launch the other viewer" }
                val deadline = SystemClock.elapsedRealtime() + 6_000
                while (request("status")?.optBoolean("visible") != true) {
                    check(SystemClock.elapsedRealtime() < deadline) { "Launched peer did not become visible" }
                    SystemClock.sleep(100)
                }
            }
            else -> error("Unknown peer test case $case")
        }
    } finally {
        mainCall { link.stop(); activity.finish() }
    }
}

/** All three real viewers are installed by the emulator integration driver. */
private fun ViewerInstrumentation.checkViewerSuite() {
    val context = targetContext
    val labels = mapOf("$PRIMARY.debug" to "Open ScreenDock XR", "$PRIMARY.companion.debug" to "Open Companion",
        "$PRIMARY.companion2.debug" to "Open Companion 2")
    val siblings = labels.keys - context.packageName
    val activity = startActivitySync(Intent(context, ViewerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    val pairing = mainCall { field(activity, "pairing") as ViewerPairing }
    val links = pairing.peers.associateBy { it.sibling }
    try {
        check(siblings.size == 2 && links.keys == siblings)
        val ids = siblings.map { checkNotNull(context.peerUid(it)) } + Process.myUid()
        check(ids.distinct().size == 3) { "Viewers must have independent app UIDs and USB grants" }
        val dataDirs = labels.keys.map { context.packageManager.getApplicationInfo(it, 0).dataDir }
        check(dataDirs.distinct().size == 3) { "Viewers must have independent settings directories" }
        await { links.values.all { it.connected } }
        for (link in links.values) check(peerRequest(link, "status") != null)
        mainCall {
            // Exercise each sibling's ownership report in the same picker lookup used for real cards.
            for ((packageName, link) in links) {
                val held = link.status.optJSONObject("held") ?: JSONObject().also { link.status.put("held", it) }
                val key = "test-attachment/$packageName"
                held.put(key, 0)
                try { check(pairing.owner(key) === link) } finally { held.remove(key) }
            }
        }
        if (context.packageManager.hasSystemFeature("android.software.xr.api.spatial")) {
            val chrome = field(activity, "chrome") as ViewerControls
            await { PeerSession.host?.status()?.optBoolean("home") == true }
            for ((sibling, link) in links) {
                mainCall {
                    chrome.showMenu()
                    val button = checkNotNull(find(chrome.viewerLaunchers, labels.getValue(sibling)))
                    check(button.isShown && button.performClick()) { "Missing Home Space launch action for $sibling" }
                }
                await { link.poll(); link.status.optBoolean("visible") && link.status.optBoolean("home") }
            }
            for (link in links.values) {
                val status = checkNotNull(peerRequest(link, "status"))
                check(status.optBoolean("visible") && status.optBoolean("home")) { "${link.sibling} left Home Space" }
            }
            check(mainCall { PeerSession.host?.status()?.optBoolean("home") == true }) { "Initiating viewer left Home Space" }
        }
        checkSharedLibrary(links)
        ownPackageCannotActAsPeer(context)
        if (context.packageManager.hasSystemFeature("android.software.xr.api.spatial")) {
            checkWorkspaceTakeover(activity, links.values)
        }
    } finally {
        mainCall { activity.finish() }
    }
}

private fun ViewerInstrumentation.checkSharedLibrary(links: Map<String, PeerLink>) {
    val role = ViewerRole.of(targetContext.packageName)
    for (link in links.values.filter { ViewerRole.of(it.sibling) != ViewerRole.PRIMARY }) {
        check(peerRequest(link, "list") == null) { "A companion exposed its local library" }
    }
    val primary = links["$PRIMARY.debug"] ?: return
    val first = ViewerSetup(listOf(SavedInput(Plane(0, label = "Laptop"), null, null)), 0, false)
    val second = ViewerSetup(listOf(SavedInput(Plane(1, label = "Console"), null, null)), null, false)
    val third = ViewerSetup(listOf(SavedInput(Plane(2, label = "Phone"), null, null)), 2, true)
    val group = NamedSetup(UUID.randomUUID().toString(), "Instrumentation group", first, second, third)
    val excluded = if (role == ViewerRole.COMPANION) group.copy(companion = null) else group.copy(companion2 = null)
    val id = JSONObject().put("id", group.id)
    try {
        check(peerRequest(primary, "save", excluded.encode()) == null)
        check(peerRequest(primary, "save", group.encode()) != null)
        check(NamedSetup.decode(checkNotNull(peerRequest(primary, "read", id))) == group)
        val legacyRows = checkNotNull(peerRequest(primary, "list")).getJSONArray("rows")
        check((0 until legacyRows.length()).none { legacyRows.getJSONObject(it).getString("id") == group.id })
        val rows = checkNotNull(peerRequest(primary, "list", JSONObject().put("includeCompanion2", true))).getJSONArray("rows")
        val row = (0 until rows.length()).map(rows::getJSONObject).single { it.getString("id") == group.id }
        check(row.getJSONArray("viewers").length() == 3)
        check(SetupLibrary(targetContext).list().none { it.id == group.id })
    } finally {
        peerRequest(primary, "delete", id)
    }
    check(peerRequest(primary, "read", id) == null)
}

private fun ViewerInstrumentation.confirmationWindow() = WindowInspector.getGlobalWindowViews().lastOrNull { window ->
    window.isShown && views(window).filterIsInstance<TextView>().any { it.text == "Enter Workspace?" }
}

private fun ViewerInstrumentation.showWorkspaceConfirmation(activity: Activity) {
    mainCall {
        val chrome = field(activity, "chrome") as ViewerControls
        chrome.showMenu()
        check(chrome.workspace.performClick())
    }
    await { confirmationWindow()?.hasWindowFocus() == true }
    mainCall {
        val window = checkNotNull(confirmationWindow())
        checkCaptureProtection(activity, (window.layoutParams as WindowManager.LayoutParams).flags)
        check(find(window, "Enter Workspace") != null && find(window, "Cancel") != null)
        check(!(field(activity, "xr") as AuraWorkspace).active)
    }
}

private fun ViewerInstrumentation.selectWorkspaceAction(label: String) = mainCall {
    check(checkNotNull(find(checkNotNull(confirmationWindow()), label)).performClick())
}

private fun ViewerInstrumentation.checkWorkspaceTakeover(activity: Activity, links: Collection<PeerLink>) {
    val manager = activity.getSystemService(ActivityManager::class.java)
    val workspace = field(activity, "xr") as AuraWorkspace
    val siblings = links.map { it.sibling }.toSet()
    val viewers = siblings + activity.packageName
    // XR may hide Home Space windows while another app is in Full Space. Check the actual tasks.
    @Suppress("DEPRECATION")
    fun viewerTasks(): Set<String> {
        uiAutomation.adoptShellPermissionIdentity("android.permission.REAL_GET_TASKS")
        try {
            return manager.getRunningTasks(128).mapNotNull { it.baseActivity?.packageName }
                .filterTo(mutableSetOf()) { it in viewers }
        } finally {
            uiAutomation.dropShellPermissionIdentity()
        }
    }
    fun checkStillInHome() {
        await { confirmationWindow() == null && !workspace.active }
        check(viewerTasks() == viewers) { "Cancelling Workspace entry removed a Home Space task" }
        for (link in links) {
            val status = checkNotNull(peerRequest(link, "status"))
            check(status.optBoolean("visible") && status.optBoolean("home")) { "Cancelling closed ${link.name}" }
        }
    }
    mainCall { manager.appTasks.single { it.taskInfo.taskId == activity.taskId }.moveToFront() }
    await { activity.hasWindowFocus() }
    check(viewerTasks() == viewers) { "Expected a running task for every viewer" }
    showWorkspaceConfirmation(activity)
    selectWorkspaceAction("Cancel")
    checkStillInHome()
    showWorkspaceConfirmation(activity)
    sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
    checkStillInHome()
    showWorkspaceConfirmation(activity)
    selectWorkspaceAction("Enter Workspace")
    await { workspace.active && !activity.isFinishing }
    await { viewerTasks() == setOf(activity.packageName) }
    for (link in links) {
        val status = checkNotNull(peerRequest(link, "status"))
        check(!status.optBoolean("visible") && (status.optJSONObject("held")?.length() ?: 0) == 0) {
            "${link.name} still reports a window or a held card"
        }
    }
    checkWorkspaceReleaseOrder(activity, siblings.first())
}

/** Delay actual worker queues independently so a viewer can acknowledge only after both finish. */
private fun ViewerInstrumentation.checkWorkspaceReleaseOrder(activity: Activity, sibling: String) {
    val inputs = field(activity, "inputs") as InputController
    val video = inputs.slots.last().worker
    val audio = field(checkNotNull(field(activity, "audio")), "worker") as ExecutorService
    val gates = listOf(CountDownLatch(1), CountDownLatch(1))
    // Exercise each queue as the last one to drain across the three initiating flavors.
    val workers = if (activity.packageName == "$PRIMARY.debug") listOf(audio, video) else listOf(video, audio)
    val reply = CompletableFuture<Boolean>()
    try {
        workers.forEachIndexed { index, worker -> worker.execute { gates[index].await(10, TimeUnit.SECONDS) } }
        mainCall {
            WorkspaceHandoff.closeViewers(sibling, SystemClock.elapsedRealtimeNanos(), {}, reply::complete)
        }
        check(!reply.isDone && !activity.isFinishing)
        gates.first().countDown()
        workers.first().submit {}.get(3, TimeUnit.SECONDS)
        waitForIdleSync()
        check(!reply.isDone && !activity.isFinishing) { "Viewer closed before both worker queues drained" }
        gates.last().countDown()
        check(reply.get(5, TimeUnit.SECONDS) && activity.isFinishing)
    } finally {
        gates.forEach { it.countDown() }
    }
}

internal fun ViewerInstrumentation.peerRequest(link: PeerLink, action: String, data: JSONObject = JSONObject()): JSONObject? {
    val response = CompletableFuture<JSONObject?>()
    mainCall { link.request(action, data) { response.complete(it) } }
    return response.get(10, TimeUnit.SECONDS)
}

private fun ViewerInstrumentation.ownPackageCannotActAsPeer(context: Context) {
    // Even an in-package caller with a valid signer must have the expected sibling UID.
    val bound = CountDownLatch(1)
    val replied = CountDownLatch(1)
    lateinit var target: Messenger
    val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            target = Messenger(service)
            bound.countDown()
        }
        override fun onServiceDisconnected(name: ComponentName) = Unit
    }
    val intent = Intent(context, ViewerPeerService::class.java)
    check(mainCall { context.bindService(intent, connection, Context.BIND_AUTO_CREATE) })
    try {
        check(bound.await(5, TimeUnit.SECONDS))
        target.send(Message.obtain(null, PROTOCOL, 1, 0).apply {
            replyTo = Messenger(Handler(Looper.getMainLooper()) { replied.countDown(); true })
            data = Bundle().apply { putString("action", "status") }
        })
        check(!replied.await(500, TimeUnit.MILLISECONDS)) { "Non-peer UID received a peer response" }
    } finally {
        mainCall { context.unbindService(connection) }
    }
}

internal fun <T> ViewerInstrumentation.mainCall(block: () -> T): T {
    val task = FutureTask(block)
    runOnMainSync(task)
    return task.get()
}
