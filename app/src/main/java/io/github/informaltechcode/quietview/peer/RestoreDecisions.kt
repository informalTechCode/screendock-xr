// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.peer

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONObject

/** A coordinator records one decision for every participant before any viewer applies it. */
internal class RestoreDecisions(context: Context) {
    private val prefs = context.getSharedPreferences("shared_restore_decisions", Context.MODE_PRIVATE)
    fun waitingFor(viewer: String) = prefs.contains(viewer)

    fun record(packets: Map<String, JSONObject>): Boolean {
        if (packets.keys.any(::waitingFor)) return false
        val edit = prefs.edit()
        for ((viewer, packet) in packets) {
            // Task/process recovery can restore the layout and model hints. USB attachment
            // addresses are valid only for the current handoff and never go into preferences.
            val persistent = JSONObject(packet.toString()).put("keys", JSONObject())
            edit.putString(viewer, persistent.toString())
        }
        if (!edit.commit()) {
            // SharedPreferences publishes edits to memory even when its disk write fails.
            prefs.edit().also { rollback -> packets.keys.forEach(rollback::remove) }.commit()
            return false
        }
        for ((viewer, packet) in packets) {
            val entry = AttachmentPacket(packet, SystemClock.elapsedRealtime() + RESTORE_TIMEOUT_MS)
            live[viewer] = entry
            handler.postDelayed({ live.remove(viewer, entry) }, RESTORE_TIMEOUT_MS)
        }
        return true
    }

    fun pending(viewer: String): JSONObject? {
        val saved = prefs.getString(viewer, null) ?: return null
        return live[viewer]?.takeIf { SystemClock.elapsedRealtime() < it.until }?.packet ?: JSONObject(saved)
    }

    fun acknowledge(viewer: String, id: String) {
        if (pending(viewer)?.getString("transaction") != id) return
        prefs.edit().remove(viewer).apply()
        live.remove(viewer)
    }

    fun applied(sender: String, id: String) = prefs.getString("applied.$sender", null) == id

    fun markApplied(sender: String, id: String): Boolean {
        val key = "applied.$sender"
        val previous = prefs.getString(key, null)
        if (prefs.edit().putString(key, id).commit()) return true
        prefs.edit().putString(key, previous).commit()
        return false
    }

    companion object {
        private class AttachmentPacket(val packet: JSONObject, val until: Long)
        private val handler = Handler(Looper.getMainLooper())
        private val live = mutableMapOf<String, AttachmentPacket>()
    }
}

internal const val RESTORE_TIMEOUT_MS = 45_000L
