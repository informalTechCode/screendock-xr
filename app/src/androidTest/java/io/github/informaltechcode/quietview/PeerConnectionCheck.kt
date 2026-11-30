// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview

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
import io.github.informaltechcode.quietview.geometry.Plane
import io.github.informaltechcode.quietview.peer.PROTOCOL
import io.github.informaltechcode.quietview.peer.PeerLink
import io.github.informaltechcode.quietview.peer.ViewerPeerService
import io.github.informaltechcode.quietview.peer.peerUid
import io.github.informaltechcode.quietview.setups.NamedSetup
import io.github.informaltechcode.quietview.setups.SavedInput
import io.github.informaltechcode.quietview.setups.SetupLibrary
import io.github.informaltechcode.quietview.setups.ViewerSetup
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

private const val PRIMARY = "io.github.informaltechcode.quietview"

/** Opt-in checks orchestrated on an emulator with known installed packages by check_viewer_pair.py. */
internal fun ViewerInstrumentation.checkPeerConnection(case: String) {
    if (case == "shared-audio" || case == "shared-audio-mute") return checkPairedAudioFocus(case == "shared-audio-mute")
    val context = targetContext
    check(context.packageName == "$PRIMARY.companion.debug")
    val activity = startActivitySync(Intent(context, ViewerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    val connected = CountDownLatch(1)
    lateinit var link: PeerLink
    mainCall {
        link = PeerLink(activity) { if (link.connected) connected.countDown() }
        link.start()
    }
    fun request(action: String, data: JSONObject = JSONObject()): JSONObject? {
        val latch = CountDownLatch(1)
        var result: JSONObject? = null
        mainCall { link.request(action, data) { result = it; latch.countDown() } }
        check(latch.await(10, TimeUnit.SECONDS)) { "Timed out waiting for $action" }
        return result
    }
    try {
        check(link.sibling == "$PRIMARY.debug")
        if (case == "standalone") {
            check(context.peerUid() == null)
            check(!mainCall { link.connected || link.launch() })
            check(request("status") == null)
            check(!activity.isFinishing)
            return
        }
        check(connected.await(8, TimeUnit.SECONDS)) { "Trusted peer did not reply" }
        check(context.peerUid() != null && context.peerUid() != Process.myUid())
        check(request("status") != null)
        when (case) {
            "restore" -> checkRestoredViewers(activity as ViewerActivity, ::request)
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
