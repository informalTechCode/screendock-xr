// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.peer

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import android.os.SystemClock
import io.github.informaltechcode.quietview.R
import org.json.JSONObject

internal class PeerLink(
    private val activity: Activity,
    val sibling: String = peerPackage(activity.packageName),
    private val changed: () -> Unit,
) : ServiceConnection {
    private val handler = Handler(Looper.getMainLooper())
    private var target: Messenger? = null
    private var trustedUid: Int? = null
    private var bound = false
    private var nextLookup = 0L
    private var sequence = 0
    private val requests = mutableMapOf<Int, (JSONObject?) -> Unit>()
    private var waitingForConnection: ((Boolean) -> Unit)? = null
    private val connectionTimeout = Runnable { finishConnectionWait(false) }
    val name: String
        get() = activity.getString(when {
            isSecondCompanion(sibling) -> R.string.companion2_app_name
            isCompanion(sibling) -> R.string.companion_app_name
            else -> R.string.primary_app_name
        })
    val openLabel: String
        get() = when {
            isSecondCompanion(sibling) -> activity.getString(R.string.open_companion2)
            isCompanion(sibling) -> activity.getString(R.string.open_companion)
            else -> activity.getString(R.string.open_primary, name)
        }
    val connected get() = target != null
    var status = JSONObject()
        private set
    private var polling = false
    private val receiver = Messenger(Handler(Looper.getMainLooper()) { message ->
        if (message.what == PROTOCOL && message.sendingUid == trustedUid) {
            val json = message.data.getString("json")?.let { runCatching { JSONObject(it) }.getOrNull() }
            requests.remove(message.arg1)?.invoke(json)
        }
        true
    })

    fun start() {
        if (bound) return
        nextLookup = SystemClock.elapsedRealtime() + 5_000L
        trustedUid = activity.peerUid(sibling) ?: return
        val intent = Intent().setComponent(ComponentName(sibling, ViewerPeerService::class.java.name))
        bound = try { activity.bindService(intent, this, Context.BIND_AUTO_CREATE) }
            catch (_: SecurityException) { false }
    }

    fun launch(): Boolean {
        if (activity.peerUid(sibling) == null) return false
        start()
        val intent = activity.packageManager.getLaunchIntentForPackage(sibling) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        return try { activity.startActivity(intent); true } catch (_: android.content.ActivityNotFoundException) { false }
    }

    fun poll() {
        // A companion can be installed while the current viewer remains in Home Space.
        if (!bound && SystemClock.elapsedRealtime() >= nextLookup) start()
        if (!connected || polling) return
        polling = true
        request("status") { response ->
            polling = false
            val next = response ?: JSONObject()
            // The status payload has stable field and slot order in every suite viewer.
            if (status.toString() != next.toString()) {
                status = next
                changed()
            }
        }
    }

    fun closeForWorkspace(requestedAt: Long, complete: (Boolean) -> Unit) {
        // An absent (or differently signed) package cannot be a member of this suite.
        if (activity.peerUid(sibling) == null) {
            clearOwnerStatus()
            complete(true)
            return
        }
        fun send() = request(CLOSE_FOR_WORKSPACE, JSONObject().put("requestedAt", requestedAt)) { result ->
            val released = result?.optBoolean("released") == true
            if (released) clearOwnerStatus()
            complete(released)
        }
        if (connected) { send(); return }
        start()
        if (!bound || waitingForConnection != null) { complete(false); return }
        waitingForConnection = { ready -> if (ready) send() else complete(false) }
        handler.postDelayed(connectionTimeout, 5_000L)
    }

    private fun clearOwnerStatus() {
        status = JSONObject().put("visible", false)
        changed()
    }

    private fun finishConnectionWait(ready: Boolean) {
        val waiting = waitingForConnection
        waitingForConnection = null
        handler.removeCallbacks(connectionTimeout)
        waiting?.invoke(ready)
    }

    fun request(action: String, data: JSONObject = JSONObject(), complete: (JSONObject?) -> Unit) {
        val remote = target
        if (remote == null) { complete(null); return }
        val id = ++sequence
        requests[id] = complete
        val message = Message.obtain(null, PROTOCOL, id, 0).apply {
            replyTo = receiver
            this.data = Bundle().apply { putString("action", action); putString("json", data.toString()) }
        }
        try {
            remote.send(message)
            handler.postDelayed({ requests.remove(id)?.invoke(null) }, 8_000L)
        } catch (_: RemoteException) { requests.remove(id)?.invoke(null) }
    }

    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        if (!bound || name.packageName != sibling || activity.peerUid(sibling) != trustedUid) return
        target = Messenger(binder)
        finishConnectionWait(true)
        poll()
        changed()
    }

    override fun onServiceDisconnected(name: ComponentName) = reset()
    override fun onBindingDied(name: ComponentName) { stop(); start() }
    override fun onNullBinding(name: ComponentName) = stop()

    private fun reset() {
        target = null
        status = JSONObject()
        val pending = requests.values.toList()
        requests.clear()
        handler.removeCallbacksAndMessages(null)
        finishConnectionWait(false)
        pending.forEach { it(null) }
        polling = false
        changed()
    }

    fun stop() {
        if (bound) activity.unbindService(this)
        bound = false
        trustedUid = null
        reset()
    }

    fun owner(key: String): Boolean = status.optJSONObject("held")?.has(key) == true
}
