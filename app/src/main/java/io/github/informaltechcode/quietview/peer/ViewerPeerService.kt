// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.peer

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import android.os.SystemClock
import io.github.informaltechcode.quietview.audio.VIEWER_FOCUS
import io.github.informaltechcode.quietview.audio.ViewerFocusBroker
import io.github.informaltechcode.quietview.setups.NamedSetup
import io.github.informaltechcode.quietview.setups.SetupLibrary
import io.github.informaltechcode.quietview.setups.ViewerSetup
import org.json.JSONArray
import org.json.JSONObject

private const val BASE = "io.github.informaltechcode.quietview"
internal const val PROTOCOL = 1
internal fun isCompanion(id: String) = id.removeSuffix(".debug") == "$BASE.companion"
internal fun peerPackage(id: String): String {
    val other = if (isCompanion(id)) BASE else "$BASE.companion"
    return other + if (id.endsWith(".debug")) ".debug" else ""
}

internal fun Context.peerUid(): Int? {
    val other = peerPackage(packageName)
    return try {
        if (packageManager.checkSignatures(packageName, other) != PackageManager.SIGNATURE_MATCH) null
        else packageManager.getApplicationInfo(other, 0).uid
    } catch (_: PackageManager.NameNotFoundException) { null }
}

internal interface PeerHost {
    fun availableForRestore(): Boolean
    fun status(): JSONObject
    fun snapshot(): JSONObject
    fun prepareRestore(data: JSONObject, ready: () -> Unit)
    fun applyRestore(data: JSONObject)
}

/** Accessed on the main looper only. USB attachment keys live only in this short-lived transaction. */
internal object PeerSession {
    var host: PeerHost? = null
    private var restore: JSONObject? = null
    private var deadline = 0L
    private var committed = false
    private var applying = false
    val pendingRestore get() = pending() != null

    private fun pending(): JSONObject? {
        if (SystemClock.elapsedRealtime() >= deadline) clear()
        return restore
    }

    fun stage(data: JSONObject): Boolean {
        if (pending() != null) return false
        restore = data
        deadline = SystemClock.elapsedRealtime() + 45_000
        committed = false
        return true
    }

    fun commit(id: String, reply: (Boolean) -> Unit) {
        if (pending()?.getString("transaction") != id || committed) { reply(false); return }
        committed = true
        if (host == null) reply(true) else deliver(reply)
    }

    fun deliver(reply: (Boolean) -> Unit = {}) {
        val target = host ?: return
        val data = pending() ?: return
        if (committed && !applying) {
            applying = true
            target.prepareRestore(data) {
                if (host === target && pending() === data) {
                    clear()
                    target.applyRestore(data)
                    reply(true)
                } else reply(false)
            }
        }
    }

    fun clear() { restore = null; committed = false; applying = false }
}

class ViewerPeerService : Service() {
    private val server = Messenger(Handler(Looper.getMainLooper()) { message ->
        if (message.what == PROTOCOL && message.sendingUid == peerUid()) {
            if (message.data.getString("action") == VIEWER_FOCUS && !isCompanion(packageName)) {
                ViewerFocusBroker.receive(message)
                return@Handler true
            }
            val reply = message.replyTo
            // Message objects are pooled. Capture the request id before any asynchronous response.
            val id = message.arg1
            val respond: (JSONObject?) -> Unit = { result ->
                val response = Message.obtain(null, PROTOCOL, id, 0)
                response.data = Bundle().apply { putString("json", result?.toString()) }
                try { reply?.send(response) } catch (_: RemoteException) { }
            }
            try {
                val raw = message.data.getString("json") ?: "{}"
                require(raw.length <= 64_000)
                dispatch(message.data.getString("action").orEmpty(), JSONObject(raw), respond)
            } catch (_: RuntimeException) { respond(null) }
              catch (_: org.json.JSONException) { respond(null) }
        }
        true
    })

    override fun onBind(intent: Intent): IBinder = server.binder

    private fun dispatch(action: String, data: JSONObject, reply: (JSONObject?) -> Unit) {
        val host = PeerSession.host
        val ok = JSONObject()
        when (action) {
            "status" -> reply(host?.status() ?: JSONObject().put("visible", false))
            "snapshot" -> reply(host?.snapshot())
            "stage" -> {
                ViewerSetup.decode(data.getJSONObject("setup"))
                data.getJSONObject("keys")
                java.util.UUID.fromString(data.getString("transaction"))
                reply(if (host?.availableForRestore() != false && PeerSession.stage(data)) ok else null)
            }
            "commit" -> PeerSession.commit(data.getString("transaction")) { reply(if (it) ok else null) }
            else -> {
                require(!isCompanion(packageName))
                val library = SetupLibrary(this)
                when (action) {
                    "list" -> reply(JSONObject().put("rows", JSONArray().apply {
                        for (s in library.list().filter { it.paired }) put(JSONObject().put("id", s.id).put("name", s.name))
                    }))
                    "read" -> reply(library.list().find { it.paired && it.id == data.getString("id") }?.encode())
                    "save" -> {
                        val setup = NamedSetup.decode(data)
                        require(setup.paired && library.list().none { it.id == setup.id && !it.paired })
                        library.save(setup)
                        reply(ok)
                    }
                    "delete" -> {
                        val id = data.getString("id")
                        require(library.list().any { it.paired && it.id == id })
                        library.delete(id)
                        reply(ok)
                    }
                    else -> reply(null)
                }
            }
        }
    }
}
