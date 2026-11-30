// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.audio

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.RemoteException
import io.github.informaltechcode.quietview.peer.PROTOCOL
import io.github.informaltechcode.quietview.peer.ViewerPeerService
import io.github.informaltechcode.quietview.peer.isCompanion
import io.github.informaltechcode.quietview.peer.peerPackage
import io.github.informaltechcode.quietview.peer.peerUid

internal const val VIEWER_FOCUS = "viewerAudioFocus"
private const val JOIN = 1
private const val LEAVE = 2
private const val REPORT = 3
private const val RETIRE = 4
private const val JOINED = 100
private const val REQUEST_SYSTEM_FOCUS = 101
private const val FOCUS_CHANGED = 102

/** Each request has its own reply binder so a late grant cannot restart a stopped stream. Main thread only. */
internal class ViewerAudioFocus(
    context: Context,
    private val attributes: AudioAttributes,
    private val gain: Int = AudioManager.AUDIOFOCUS_GAIN,
) : AutoCloseable {
    private val app = context.applicationContext
    private val manager = app.getSystemService(AudioManager::class.java)
    private val ui = Handler(Looper.getMainLooper())
    private var current: Lease? = null
    private var custodian: Lease? = null

    fun request(mixWithOtherApps: Boolean = false, changed: (Int) -> Unit) {
        if (mixWithOtherApps) {
            // Release even an old lease held on behalf of the other viewer. Android applies
            // focus fades to a whole UID, including tracks that did not ask for focus.
            close()
            changed(AudioManager.AUDIOFOCUS_GAIN)
            return
        }
        release()
        val lease = Lease(changed)
        current = lease
        lease.connect()
    }

    fun release() {
        val lease = current ?: return
        current = null
        if (lease.holdsSystemFocus) {
            // Muting this visible viewer should not require the other window to be the top app.
            custodian = lease
            lease.retire()
        } else lease.close()
    }

    override fun close() {
        val active = current
        val retired = custodian
        current = null
        custodian = null
        active?.close()
        retired?.close()
    }

    private inner class Lease(val changed: (Int) -> Unit) : ServiceConnection {
        private var remote: Messenger? = null
        private var bound = false
        private var local = false
        private var brokerUid = Process.myUid()
        private var systemFocus: AudioFocusRequest? = null
        val holdsSystemFocus get() = systemFocus != null
        private val live get() = current === this || custodian === this
        private val timeout = Runnable { finish(AudioManager.AUDIOFOCUS_REQUEST_FAILED) }
        private val replies = Messenger(Handler(Looper.getMainLooper()) { message ->
            if (live && message.sendingUid == brokerUid) {
                when (message.what) {
                    JOINED -> ui.removeCallbacks(timeout)
                    REQUEST_SYSTEM_FOCUS -> requestSystemFocus(message.arg1)
                    FOCUS_CHANGED -> when (val state = message.arg2) {
                        AudioManager.AUDIOFOCUS_LOSS -> finish(state)
                        else -> if (current === this) changed(state)
                    }
                    // An older signed Primary explicitly answered that it doesn't implement this command.
                    PROTOCOL -> if (bound) {
                        unbind()
                        joinLocally()
                    }
                }
            }
            true
        })

        fun connect() {
            val uid = if (isCompanion(app.packageName)) app.peerUid() else null
            if (uid == null) return joinLocally()
            brokerUid = uid
            val service = ComponentName(peerPackage(app.packageName), ViewerPeerService::class.java.name)
            bound = try { app.bindService(Intent().setComponent(service), this, Context.BIND_AUTO_CREATE) }
                catch (_: SecurityException) { false }
            if (bound) ui.postDelayed(timeout, 5_000) else finish(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        }

        private fun joinLocally() {
            brokerUid = Process.myUid()
            local = true
            send(JOIN)
        }

        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            if (current !== this || !bound) return
            if (name.packageName != peerPackage(app.packageName) || app.peerUid() != brokerUid) {
                finish(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
                return
            }
            remote = Messenger(service)
            send(JOIN)
        }

        override fun onServiceDisconnected(name: ComponentName) = finish(AudioManager.AUDIOFOCUS_LOSS)
        override fun onBindingDied(name: ComponentName) = finish(AudioManager.AUDIOFOCUS_LOSS)
        override fun onNullBinding(name: ComponentName) = finish(AudioManager.AUDIOFOCUS_REQUEST_FAILED)

        private fun send(operation: Int, term: Int = 0, state: Int = 0) {
            if (local) {
                ViewerFocusBroker.apply(operation, replies, term, state)
                return
            }
            val server = remote ?: return
            val packet = Message.obtain(null, PROTOCOL, term, state).apply {
                replyTo = replies
                data = Bundle().apply { putString("action", VIEWER_FOCUS); putInt("operation", operation) }
            }
            try { server.send(packet) } catch (_: RemoteException) { finish(AudioManager.AUDIOFOCUS_LOSS) }
        }

        private fun requestSystemFocus(term: Int) {
            val audio = manager
            lateinit var request: AudioFocusRequest
            request = AudioFocusRequest.Builder(gain)
                .setAudioAttributes(attributes)
                // Get the duck callback so both package UIDs follow the same volume change.
                .setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener({ state ->
                    if (live && systemFocus === request) send(REPORT, term, state)
                }, ui)
                .build()
            val granted = audio?.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (granted) systemFocus = request
            send(REPORT, term, if (granted) AudioManager.AUDIOFOCUS_GAIN else AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        }

        private fun finish(state: Int) {
            if (!live) return
            val audible = current === this
            if (audible) current = null
            if (custodian === this) custodian = null
            close()
            if (audible) changed(state)
        }

        private fun unbind() {
            if (bound) app.unbindService(this)
            bound = false
            remote = null
        }

        fun retire() = send(RETIRE)

        fun close() {
            ui.removeCallbacks(timeout)
            val request = systemFocus
            systemFocus = null
            if (request != null) manager?.abandonAudioFocusRequest(request)
            send(LEAVE)
            unbind()
        }
    }
}

/** Primary arbitrates both independent viewers. The elected viewer requests focus under its own UID. */
internal object ViewerFocusBroker {
    private val ui = Handler(Looper.getMainLooper())
    private val members = linkedMapOf<IBinder, Member>()
    private var owner: Member? = null
    private var term = 0
    private var state: Int? = null

    private class Member(val client: Messenger) : IBinder.DeathRecipient {
        var denied = false
        var retired = false
        override fun binderDied() { ui.post { leave(this) } }

        fun send(what: Int, state: Int = 0) {
            try { client.send(Message.obtain(null, what, term, state)) }
            catch (_: RemoteException) { binderDied() }
        }
    }

    fun receive(packet: Message) {
        val client = packet.replyTo ?: return
        apply(packet.data.getInt("operation"), client, packet.arg1, packet.arg2)
    }

    fun apply(operation: Int, client: Messenger, reportTerm: Int, report: Int) {
        val key = client.binder
        when (operation) {
            JOIN -> {
                if (members.containsKey(key)) return
                val member = Member(client)
                try { key.linkToDeath(member, 0) } catch (_: RemoteException) { return }
                members[key] = member
                member.send(JOINED)
                if (owner == null) elect() else state?.let { member.send(FOCUS_CHANGED, it) }
            }
            LEAVE -> members[key]?.let(::leave)
            RETIRE -> {
                val member = members[key] ?: return
                member.retired = true
                if (members.values.all { it.retired }) finish(AudioManager.AUDIOFOCUS_LOSS)
            }
            REPORT -> {
                val member = members[key] ?: return
                if (owner !== member || reportTerm != term) return
                when (report) {
                    AudioManager.AUDIOFOCUS_REQUEST_FAILED -> { member.denied = true; elect() }
                    AudioManager.AUDIOFOCUS_LOSS -> finish(report)
                    AudioManager.AUDIOFOCUS_GAIN, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                        state = report
                        if (report == AudioManager.AUDIOFOCUS_GAIN) members.values.forEach { it.denied = false }
                        members.values.forEach { it.send(FOCUS_CHANGED, report) }
                    }
                }
            }
        }
    }

    private fun elect() {
        state = null
        owner = members.values.firstOrNull { !it.denied && !it.retired }
        term++
        val next = owner
        if (next == null) {
            // Keep a visible, denied selection silent. A later top-window peer can still acquire
            // a real grant for both. Nothing retries the OS request until another caller joins.
            members.values.forEach { it.send(FOCUS_CHANGED, AudioManager.AUDIOFOCUS_REQUEST_FAILED) }
        } else next.send(REQUEST_SYSTEM_FOCUS)
    }

    private fun leave(member: Member) {
        if (members.remove(member.client.binder) !== member) return
        member.client.binder.unlinkToDeath(member, 0)
        if (owner !== member) {
            if (members.values.all { it.retired }) finish(AudioManager.AUDIOFOCUS_LOSS)
            return
        }
        // Don't reacquire over another app that currently holds transient focus.
        if (state != null && state != AudioManager.AUDIOFOCUS_GAIN) {
            finish(AudioManager.AUDIOFOCUS_LOSS)
            return
        }
        members.values.forEach { it.send(FOCUS_CHANGED, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) }
        elect()
    }

    private fun finish(reason: Int) {
        owner = null
        state = null
        for (member in members.values) {
            member.client.binder.unlinkToDeath(member, 0)
            member.send(FOCUS_CHANGED, reason)
        }
        members.clear()
    }
}
