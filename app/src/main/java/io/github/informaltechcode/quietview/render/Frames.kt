// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.render

import android.graphics.Bitmap
import java.nio.ByteBuffer

interface RenderFrame : AutoCloseable {
    val width: Int
    val height: Int
    val sequence: Long
    val receivedNanos: Long
    val bitmap: Bitmap?
    val yuy2: ByteBuffer?
    val pixelAspect: Float get() = 1f
    val rotation: Int get() = 0
    val fullRange: Boolean get() = false
    val bt709: Boolean get() = height >= 720
}

fun interface RenderSource {
    fun acquire(): RenderFrame?
}

fun interface FrameAccess {
    fun source(slot: Int): RenderSource?
}

data class CameraView(
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = 0f,
    val w: Float = 1f,
    val verticalFov: Float = 32f,
    val sideBySide: Boolean = false,
    val blank: Boolean = false,
)
