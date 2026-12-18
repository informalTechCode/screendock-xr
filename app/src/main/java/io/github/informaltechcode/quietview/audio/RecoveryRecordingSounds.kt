// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.audio

import android.media.AudioAttributes
import android.media.MediaActionSound
import android.media.MediaPlayer
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import java.io.File

internal class RecoveryRecordingSounds : AutoCloseable {
    private val thread = HandlerThread("ScreenDock recorder sounds").apply { start() }
    private val handler = Handler(thread.looper)
    private val players = mutableMapOf<Int, MediaPlayer>()
    private var fallback: MediaActionSound? = null

    init {
        handler.post {
            prepare(MediaActionSound.START_VIDEO_RECORDING, "SysUI_Recording_Start.ogg")
            prepare(MediaActionSound.STOP_VIDEO_RECORDING, "SysUI_Recording_Stop.ogg")
        }
    }

    fun start() = play(MediaActionSound.START_VIDEO_RECORDING)

    fun stop() = play(MediaActionSound.STOP_VIDEO_RECORDING)

    private fun prepare(cue: Int, filename: String) {
        var player: MediaPlayer? = null
        try {
            val file = File("/product/media/audio/ui", filename)
            if (!file.canRead()) return
            player = MediaPlayer()
            player.setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            player.setDataSource(file.path)
            player.prepare()
            players[cue] = player
        } catch (failure: Exception) {
            player?.release()
            Log.w("ScreenDockRecovery", "Unable to prepare recorder sound $filename", failure)
        }
    }

    private fun play(cue: Int) {
        handler.post {
            val player = players[cue] ?: return@post playDefault(cue)
            try {
                player.setOnCompletionListener { players.remove(cue)?.release() }
                player.setOnErrorListener { _, what, extra ->
                    Log.w("ScreenDockRecovery", "Recorder sound failed ($what, $extra)")
                    useFallback(cue)
                    true
                }
                player.start()
                Log.i("ScreenDockRecovery", "Started system recorder sound (cue $cue)")
            } catch (failure: RuntimeException) {
                Log.w("ScreenDockRecovery", "Unable to play recorder sound", failure)
                useFallback(cue)
            }
        }
    }

    private fun useFallback(cue: Int) {
        val player = players.remove(cue) ?: return
        player.release()
        playDefault(cue)
    }

    private fun playDefault(cue: Int) {
        try {
            val sounds = fallback ?: MediaActionSound().also { fallback = it }
            sounds.play(cue)
        } catch (failure: RuntimeException) {
            Log.w("ScreenDockRecovery", "Default recording sound unavailable", failure)
        }
    }

    override fun close() {
        // The puck's stop cue lasts 375 ms. Allow it and the asynchronous fallback to finish.
        handler.postDelayed({
            try {
                players.values.forEach { it.release() }
                players.clear()
                fallback?.release()
            } finally {
                thread.quitSafely()
            }
        }, 2_000)
    }
}
