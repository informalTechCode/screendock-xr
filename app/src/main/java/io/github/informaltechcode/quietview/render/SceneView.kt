// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.render

import android.content.Context
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.os.Handler
import android.os.HandlerThread
import android.view.Choreographer
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import io.github.informaltechcode.quietview.geometry.Plane
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

data class PictureClarity(val sharpness: Int = 50, val shadowContrast: Int = 50)

data class RenderScene(
    val planes: List<Plane> = emptyList(),
    val spatial: Boolean = false,
    val brightness: Int = 100,
    val pictureClarity: PictureClarity? = null,
    val move: PanelMove? = null,
)

/** Its display-paced worker owns all EGL and texture resources. */
class SceneView(
    context: Context,
    private val frames: FrameAccess,
    private val camera: (Long, Int, Int) -> CameraView = { _, _, _ -> CameraView() },
    private val queryCameraForFlat: Boolean = false,
    secure: Boolean = true,
    private val onFirstFrame: () -> Unit = {},
    private val onFailure: () -> Unit = {},
) : SurfaceView(context), SurfaceHolder.Callback {
    private val scene = AtomicReference(RenderScene())
    private var worker: RenderWorker? = null
    internal var pointer: ScenePointer? = null

    init {
        setSecure(secure)
        holder.addCallback(this)
        isFocusable = false
    }

    fun update(value: RenderScene) = scene.set(value)

    override fun surfaceCreated(holder: SurfaceHolder) {
        lateinit var current: RenderWorker
        current = RenderWorker(holder.surface, frames, scene, camera, queryCameraForFlat, pointer) { failed ->
            post { if (worker === current) { if (failed) onFailure() else onFirstFrame() } }
        }
        worker = current
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        worker?.resize(width, height)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        worker?.close()
        worker = null
    }
}

private class RenderWorker(
    private val surface: Surface,
    private val frames: FrameAccess,
    private val scene: AtomicReference<RenderScene>,
    private val camera: (Long, Int, Int) -> CameraView,
    private val queryCameraForFlat: Boolean,
    private val pointer: ScenePointer?,
    private val renderState: (failed: Boolean) -> Unit,
) {
    private val thread = HandlerThread("ScreenDock XR display").apply { start() }
    private val handler = Handler(thread.looper)
    private var width = 0
    private var height = 0
    private var eglDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface = EGL14.EGL_NO_SURFACE
    private var renderer: SceneRenderer? = null
    private var choreographer: Choreographer? = null
    @Volatile private var closing = false
    private var failed = false
    private var presented = false
    private val frameCallback = Choreographer.FrameCallback(::draw)

    init {
        handler.post {
            if (closing) return@post
            try {
                initialize()
                if (!closing) choreographer = Choreographer.getInstance().also { it.postFrameCallback(frameCallback) }
            } catch (_: IllegalStateException) {
                fail()
            }
        }
    }

    fun resize(width: Int, height: Int) = handler.post {
        this.width = width
        this.height = height
    }

    fun close() {
        closing = true
        val released = CountDownLatch(1)
        handler.post {
            try {
                release()
            } finally {
                thread.quitSafely()
                released.countDown()
            }
        }
        released.await(400, TimeUnit.MILLISECONDS)
    }

    private fun initialize() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(eglDisplay != EGL14.EGL_NO_DISPLAY)
        check(EGL14.eglInitialize(eglDisplay, IntArray(2), 0, IntArray(2), 0))
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        val requirements = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, 0x40,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_DEPTH_SIZE, 16, EGL14.EGL_NONE,
        )
        check(EGL14.eglChooseConfig(eglDisplay, requirements, 0, configs, 0, configs.size, count, 0) && count[0] > 0)
        val config = checkNotNull(configs[0])
        eglContext = EGL14.eglCreateContext(
            eglDisplay, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0,
        )
        check(eglContext != EGL14.EGL_NO_CONTEXT && !closing && surface.isValid)
        eglSurface = try {
            EGL14.eglCreateWindowSurface(eglDisplay, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
        } catch (_: IllegalArgumentException) {
            // Android can revoke a presentation surface between isValid and the native EGL call.
            EGL14.EGL_NO_SURFACE
        }
        check(eglSurface != EGL14.EGL_NO_SURFACE)
        check(EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext))
        EGL14.eglSwapInterval(eglDisplay, 1)
        renderer = SceneRenderer(frames, pointer)
    }

    private fun draw(frameTimeNanos: Long) {
        if (closing || failed) return
        val current = scene.get()
        val engine = renderer ?: return
        val canDraw = width > 0 && height > 0 && engine.ready()
        if (canDraw) {
            val pose = if (current.spatial || queryCameraForFlat) camera(System.nanoTime(), width, height) else CameraView()
            if (engine.draw(current, width, height, pose)) {
                EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, frameTimeNanos)
                if (!EGL14.eglSwapBuffers(eglDisplay, eglSurface)) {
                    fail()
                    return
                }
                if (!presented) {
                    presented = true
                    renderState(false)
                }
            }
        }
        choreographer?.postFrameCallback(frameCallback)
    }

    private fun fail() {
        failed = true
        release()
        renderState(true)
    }

    private fun release() {
        choreographer?.removeFrameCallback(frameCallback)
        choreographer = null
        renderer?.close()
        renderer = null
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, eglSurface)
            if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
            EGL14.eglTerminate(eglDisplay)
            EGL14.eglReleaseThread()
            eglDisplay = EGL14.EGL_NO_DISPLAY
        }
    }
}
