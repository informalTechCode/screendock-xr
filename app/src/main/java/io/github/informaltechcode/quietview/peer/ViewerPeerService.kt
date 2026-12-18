// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.peer

import android.app.ActivityManager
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
import io.github.informaltechcode.quietview.R
import io.github.informaltechcode.quietview.audio.VIEWER_FOCUS
import io.github.informaltechcode.quietview.audio.ViewerFocusBroker
import io.github.informaltechcode.quietview.setups.NamedSetup
import io.github.informaltechcode.quietview.setups.SetupLibrary
import io.github.informaltechcode.quietview.setups.ViewerSetup
import org.json.JSONArray
import org.json.JSONObject

private const val BASE = "io.github.informaltechcode.quietview"
private const val COMPANION = "$BASE.companion"
private const val COMPANION2 = "$BASE.companion2"
internal enum class ViewerRole(val packageId: String, val appName: Int, val setupName: String) {
    PRIMARY(BASE, R.string.primary_app_name, "Primary"),
    COMPANION("$BASE.companion", R.string.companion_app_name, "Companion"),
    COMPANION2("$BASE.companion2", R.string.companion2_app_name, "Companion 2");

    companion object {
        fun of(id: String) = entries.first { it.packageId == id.removeSuffix(".debug") }
    }
}
internal const val PROTOCOL = 1
internal const val CLOSE_FOR_WORKSPACE = "closeForWorkspace"
internal fun isSecondCompanion(id: String) = id.removeSuffix(".debug") == COMPANION2
internal fun isCompanion(id: String) = id.removeSuffix(".debug") == COMPANION || isSecondCompanion(id)

internal fun peerPackages(id: String): List<String> {
    val base = id.removeSuffix(".debug")
    val viewers = ViewerRole.entries.map { it.packageId }
    if (base !in viewers) return emptyList()
    val suffix = id.removePrefix(base)
    return viewers.filter { it != base }.map { it + suffix }
}

/** Both companions use Primary for audio focus and the shared setup library. */
internal fun peerPackage(id: String): String = peerPackages(id).first()

internal fun Context.peerUid(other: String = peerPackage(packageName)): Int? {
    if (other !in peerPackages(packageName)) return null
    return try {
        if (packageManager.checkSignatures(packageName, other) != PackageManager.SIGNATURE_MATCH) null
        else packageManager.getApplicationInfo(other, 0).uid
    } catch (_: PackageManager.NameNotFoundException) { null }
}

internal interface PeerHost {
    fun availableForRestore(): Boolean
    fun availableForRecovery(): Boolean = availableForRestore()
    fun status(): JSONObject
    fun snapshot(): JSONObject
    fun restorePoint(): JSONObject
    fun prepareRestore(data: JSONObject, ready: () -> Unit)
    fun applyRestore(data: JSONObject)
    fun restorePrevious(data: JSONObject) = applyRestore(data)
}

/** Accessed on the main looper only. USB attachment keys live only in this short-lived transaction. */
internal object PeerSession {
    private data class Preparation(val host: PeerHost, val before: JSONObject, var ready: Boolean = false)

    var host: PeerHost? = null
    private var restore: JSONObject? = null
    private var coordinator: String? = null
    private var deadline = 0L
    private var committed = false
    private var applying = false
    private var preparation: Preparation? = null
    private var draining: Preparation? = null
    private val handler = Handler(Looper.getMainLooper())
    private val expiry = Runnable { abort() }
    val pendingRestore get() = pending() != null
    val restoring get() = pendingRestore || draining != null

    private fun pending(): JSONObject? {
        if (restore != null && SystemClock.elapsedRealtime() >= deadline) abort()
        return restore
    }

    fun stage(sender: String, data: JSONObject, timeoutMs: Long = RESTORE_TIMEOUT_MS): Boolean {
        if (pending() != null || draining != null) return false
        restore = data
        coordinator = sender
        deadline = SystemClock.elapsedRealtime() + timeoutMs
        handler.postDelayed(expiry, timeoutMs)
        committed = false
        return true
    }

    fun commit(sender: String, id: String, reply: (Boolean) -> Unit) {
        if (!matches(sender, id) || committed || preparation?.ready == false) { reply(false); return }
        committed = true
        if (host == null) reply(true) else deliver(reply)
    }

    fun prepare(sender: String, id: String, reply: (Boolean) -> Unit) {
        if (!matches(sender, id) || committed || preparation != null) { reply(false); return }
        val target = host ?: return reply(true)
        if (!target.availableForRestore()) return reply(false)
        val current = Preparation(target, target.restorePoint())
        preparation = current
        target.prepareRestore(requireNotNull(restore)) {
            reply(finishPreparation(current))
        }
    }

    private fun finishPreparation(current: Preparation): Boolean {
        val active = pending() != null && preparation === current && host === current.host
        if (active) current.ready = true
        else if (draining === current) {
            draining = null
            current.host.restorePrevious(current.before)
        }
        return active
    }

    fun deliver(reply: (Boolean) -> Unit = {}) {
        val target = host ?: return
        val data = pending() ?: return
        if (committed && !applying) {
            if (preparation?.ready == true) {
                clear()
                target.applyRestore(data)
                reply(true)
                return
            }
            applying = true
            val current = Preparation(target, target.restorePoint())
            preparation = current
            target.prepareRestore(data) {
                if (finishPreparation(current)) {
                    clear()
                    target.applyRestore(data)
                    reply(true)
                } else reply(false)
            }
        }
    }

    fun cancel(sender: String, id: String) {
        if (matches(sender, id) && !committed) abort()
    }

    fun acceptDecision(sender: String, data: JSONObject, decisions: RestoreDecisions, reply: (Boolean) -> Unit) {
        val id = data.getString("transaction")
        if (decisions.applied(sender, id)) return reply(true)
        val target = host ?: return reply(false)
        val staged = pending()
        if (preparation == null && !target.availableForRecovery()) return reply(false)
        if (staged == null && !stage(sender, data)) return reply(false)
        commit(sender, id) { applied -> reply(applied && decisions.markApplied(sender, id)) }
    }

    fun detach(target: PeerHost) {
        if (host !== target) return
        abort()
        host = null
    }

    private fun matches(sender: String, id: String) = pending()?.getString("transaction") == id && coordinator == sender

    private fun abort() {
        val prepared = preparation
        clear()
        if (prepared != null) {
            if (prepared.ready) prepared.host.restorePrevious(prepared.before)
            else draining = prepared
        }
    }

    fun clear() {
        handler.removeCallbacks(expiry)
        restore = null
        coordinator = null
        committed = false
        applying = false
        preparation = null
    }
}

class ViewerPeerService : Service() {
    private val decisions by lazy { RestoreDecisions(this) }
    private val server = Messenger(Handler(Looper.getMainLooper()) { message ->
        if (message.what == PROTOCOL) {
            val sender = peerPackages(packageName).firstOrNull { message.sendingUid == peerUid(it) }
                ?: return@Handler true
            val action = message.data.getString("action").orEmpty()
            if (action == VIEWER_FOCUS && !isCompanion(packageName)) {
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
                if (action == CLOSE_FOR_WORKSPACE) {
                    WorkspaceHandoff.closeViewers(sender, JSONObject(raw).getLong("requestedAt"), ::removeViewerTasks) { released ->
                        respond(if (released) JSONObject().put("released", true) else null)
                    }
                    return@Handler true
                }
                dispatch(sender, action, JSONObject(raw), respond)
            } catch (_: RuntimeException) { respond(null) }
              catch (_: org.json.JSONException) { respond(null) }
        }
        true
    })

    override fun onBind(intent: Intent): IBinder = server.binder

    private fun removeViewerTasks() {
        // A process reclaimed by Android can still have a resumable viewer task in Home Space.
        val manager = getSystemService(ActivityManager::class.java)
        for (task in manager.appTasks) {
            try {
                if (task.taskInfo.baseIntent.component?.packageName == packageName) task.finishAndRemoveTask()
            } catch (_: IllegalArgumentException) {
                // The activity may already have removed its task after draining its inputs.
            }
        }
    }

    private fun dispatch(sender: String, action: String, data: JSONObject, reply: (JSONObject?) -> Unit) {
        val host = PeerSession.host
        val ok = JSONObject()
        when (action) {
            "status" -> reply((host?.status() ?: JSONObject().put("visible", false)).apply {
                decisions.pending(sender)?.let { put("sharedRestore", it) }
            })
            "snapshot" -> reply(host?.snapshot())
            "stage", "stageShared", "finishRestore" -> {
                ViewerSetup.decode(data.getJSONObject("setup"))
                data.getJSONObject("keys")
                java.util.UUID.fromString(data.getString("transaction"))
                if (action == "finishRestore") {
                    PeerSession.acceptDecision(sender, data, decisions) { reply(if (it) ok else null) }
                } else {
                    reply(if (!decisions.waitingFor(sender) && !decisions.waitingFor(packageName) && host?.availableForRestore() != false &&
                        PeerSession.stage(sender, data)) ok else null)
                }
            }
            "ackRestore" -> { decisions.acknowledge(sender, data.getString("transaction")); reply(ok) }
            "commit" -> PeerSession.commit(sender, data.getString("transaction")) { reply(if (it) ok else null) }
            "prepare" -> PeerSession.prepare(sender, data.getString("transaction")) { reply(if (it) ok else null) }
            "cancel" -> {
                PeerSession.cancel(sender, data.getString("transaction"))
                reply(ok)
            }
            else -> {
                require(!isCompanion(packageName))
                val library = SetupLibrary(this)
                val role = ViewerRole.of(sender)
                val setups = library.list()
                val shared = setups.filter { role in it.sharedViewers }
                when (action) {
                    "list" -> reply(JSONObject().put("rows", JSONArray().apply {
                        val includeCompanion2 = data.optBoolean("includeCompanion2")
                        for (s in shared.filter { includeCompanion2 || it.companion2 == null }) {
                            put(JSONObject().put("id", s.id).put("name", s.name)
                                .put("viewers", JSONArray(s.sharedViewers.keys.map { it.name })))
                        }
                    }))
                    "read" -> reply(shared.find { it.id == data.getString("id") }?.encode())
                    "save" -> {
                        val setup = NamedSetup.decode(data)
                        require(role in setup.sharedViewers)
                        require(setups.none { it.id == setup.id && it.sharedViewers.keys != setup.sharedViewers.keys })
                        library.save(setup)
                        reply(ok)
                    }
                    "delete" -> {
                        val id = data.getString("id")
                        require(shared.any { it.id == id })
                        library.delete(id)
                        reply(ok)
                    }
                    else -> reply(null)
                }
            }
        }
    }
}
