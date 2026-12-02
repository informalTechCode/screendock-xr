// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.capture

import org.junit.Assert.assertEquals
import org.junit.Test

class CaptureAspectTest {
    @Test fun resolutionLabelsRepresentTheCardPictureIncludingUnusualAndAnamorphicShapes() {
        fun label(w: Int, h: Int, pixelAspect: Float = 1f) = CaptureResolution(w, h, pixelAspect, emptyList()).label
        assertEquals("3440 × 1440 · 43:18", label(3440, 1440))
        assertEquals("1024 × 1024 · 1:1", label(1024, 1024))
        assertEquals("1200 × 1920 · 10:16", label(1200, 1920))
        assertEquals("1920 × 1080 · 16:9", label(1920, 1080))
        assertEquals("640 × 480 · 4:3 grid · 16:9 picture", label(640, 480, 4f / 3f))
        assertEquals("720 × 576 · 5:4 grid · 16:9 picture", label(720, 576, 64f / 45f))
        assertEquals("720 × 480 · 3:2 grid · 4:3 picture", label(720, 480, 8f / 9f))
        assertEquals("720 × 480 · 3:2 grid · 16:9 picture", label(720, 480, 32f / 27f))
    }
}
