// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.workspace

import android.app.Activity
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import io.github.informaltechcode.quietview.geometry.CENTERED_ROW_DEPTH
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs

internal const val HEAD_TRACKING_PERMISSION = "android.permission.HEAD_TRACKING"

internal object NativeHeadPose {
    init { System.loadLibrary("screendock_xr_head") }
    external fun open(activity: Activity): Long
    external fun poll(handle: Long): Boolean
    external fun read(handle: Long, out: FloatArray): Boolean
    external fun close(handle: Long)
}

/** OpenXR VIEW and SceneCore poses both look along local -Z. Keep the display row level while looking sideways. */
internal fun rowTargetFromHead(head: Pose): Pose {
    val forward = head.forward
    val center = head.translation + forward * CENTERED_ROW_DEPTH
    // At either pole there is no world-up horizon. The wearer's current up resolves the roll there.
    val up = if (abs(forward.y) > .9999f) head.up else Vector3.Up
    return Pose.fromLookAt(center, center + forward, up)
}

/** A single recenter can span the headset callback and its asynchronous ActivitySpace origin update. */
internal class SettlingHeadTarget(head: Pose, private val deadline: Long) {
    private val worldTarget = rowTargetFromHead(head)

    fun project(now: Long, toActivity: (Pose) -> Pose): Pose? {
        if (now >= deadline) return null
        return try {
            toActivity(worldTarget)
        } catch (_: RuntimeException) {
            null
        } catch (_: LinkageError) {
            null
        }
    }
}

/** Main-thread lifecycle, with all native session calls serialized off the UI thread. */
internal class RecenterHeadTracking(private val activity: Activity) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadScheduledExecutor()
    @Volatile private var generation = 0L
    @Volatile private var request = 0L
    private var enabled = false
    private var closed = false
    // Only the worker accesses the handle.
    private var handle = 0L

    fun setEnabled(value: Boolean) {
        if (closed || value == enabled) return
        enabled = value
        val current = ++generation
        worker.execute {
            if (!value) release()
            else open(current)
        }
    }

    private fun open(current: Long) {
        if (current != generation || handle != 0L || !permitted()) return
        handle = safely { NativeHeadPose.open(activity) } ?: 0L
        if (handle != 0L) poll(current)
    }

    private fun poll(current: Long) {
        if (generation != current || handle == 0L) return
        if (!permitted() || safely { NativeHeadPose.poll(handle) } != true) {
            release()
            return
        }
        worker.schedule({ poll(current) }, 200, TimeUnit.MILLISECONDS)
    }

    /** Sample only for a recenter, allowing a newly focused session a short time to acquire tracking. */
    fun sample(consume: (Pose?) -> Unit) {
        if (!enabled || !permitted()) {
            consume(null)
            return
        }
        val current = generation
        val sequence = ++request
        val deadline = SystemClock.uptimeMillis() + 300L
        fun read() {
            if (generation != current || request != sequence) return
            val values = FloatArray(7)
            val available = handle != 0L && permitted()
            val tracked = available && safely { NativeHeadPose.read(handle, values) } == true
            val pose = if (tracked && values.all(Float::isFinite)) {
                Pose(Vector3(values[0], values[1], values[2]), Quaternion(values[3], values[4], values[5], values[6]))
            } else null
            if (available && pose == null && SystemClock.uptimeMillis() < deadline) {
                worker.schedule({ read() }, 24, TimeUnit.MILLISECONDS)
            } else main.post {
                if (generation == current && request == sequence) {
                    consume(pose.takeIf { permitted() && SystemClock.uptimeMillis() <= deadline })
                }
            }
        }
        worker.execute {
            if (sequence == request) open(current)
            read()
        }
    }

    private fun permitted() = activity.checkSelfPermission(HEAD_TRACKING_PERMISSION) == PackageManager.PERMISSION_GRANTED

    private inline fun <T> safely(block: () -> T): T? = try {
        block()
    } catch (_: RuntimeException) {
        null
    } catch (_: LinkageError) {
        null
    }

    private fun release() {
        if (handle != 0L) safely { NativeHeadPose.close(handle) }
        handle = 0L
    }

    override fun close() {
        if (closed) return
        closed = true
        enabled = false
        generation++
        worker.execute { release(); worker.shutdown() }
    }
}
