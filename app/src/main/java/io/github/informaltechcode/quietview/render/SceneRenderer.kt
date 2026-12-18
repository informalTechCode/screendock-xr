// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.render

import android.opengl.GLES30.*
import android.opengl.GLUtils
import android.opengl.Matrix
import io.github.informaltechcode.quietview.geometry.Aspect
import io.github.informaltechcode.quietview.geometry.INPUT_LIMIT
import io.github.informaltechcode.quietview.geometry.Plane
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

internal class SceneRenderer(private val frames: FrameAccess, private val pointer: ScenePointer? = null) : AutoCloseable {
    private val program = link()
    private val matrixLocation = glGetUniformLocation(program, "mvp")
    private val fitLocation = glGetUniformLocation(program, "fit")
    private val cropWidthLocation = glGetUniformLocation(program, "cropWidth")
    private val rotationLocation = glGetUniformLocation(program, "rotation")
    private val kindLocation = glGetUniformLocation(program, "kind")
    private val brightnessLocation = glGetUniformLocation(program, "brightness")
    private val workspaceBrightnessLocation = glGetUniformLocation(program, "workspaceBrightness")
    private val clarityLocation = glGetUniformLocation(program, "pictureClarity")
    private val handlesLocation = glGetUniformLocation(program, "handles")
    private val dimensionsLocation = glGetUniformLocation(program, "dimensions")
    private val rangeLocation = glGetUniformLocation(program, "fullRange")
    private val matrix709Location = glGetUniformLocation(program, "bt709")
    private val vertexBuffer = IntArray(1)
    private val vertexArray = IntArray(1)
    private val textures = IntArray(INPUT_LIMIT)
    private val feeds = Array(INPUT_LIMIT) { Texture() }
    private val model = FloatArray(16)
    private val view = FloatArray(16)
    private val projection = FloatArray(16)
    private val viewProjection = FloatArray(16)
    private val transform = FloatArray(16)
    private val perPlaneTransform = Array(INPUT_LIMIT) { FloatArray(16) }
    private val perPlaneVisible = BooleanArray(INPUT_LIMIT)
    private var previous: RenderScene? = null
    private var previousWidth = 0
    private var previousHeight = 0
    private var previousBlank = false
    private var previousStereo = false
    private var previousPointer: PointerPosition? = null
    private var fence = 0L

    init {
        val quad = ByteBuffer.allocateDirect(8 * Float.SIZE_BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer()
        quad.put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).flip()
        glGenVertexArrays(1, vertexArray, 0)
        glGenBuffers(1, vertexBuffer, 0)
        glBindVertexArray(vertexArray[0])
        glBindBuffer(GL_ARRAY_BUFFER, vertexBuffer[0])
        glBufferData(GL_ARRAY_BUFFER, quad.remaining() * Float.SIZE_BYTES, quad, GL_STATIC_DRAW)
        glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, 0)
        glEnableVertexAttribArray(0)
        glGenTextures(INPUT_LIMIT, textures, 0)
        for (id in textures) {
            glBindTexture(GL_TEXTURE_2D, id)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        }
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1)
        glUseProgram(program)
        glUniform1i(glGetUniformLocation(program, "pixels"), 0)
        fun setHandle(name: String, handle: PanelHandle) {
            glUniform4f(glGetUniformLocation(program, name), handle.centerX, handle.centerY, handle.halfWidth, handle.halfHeight)
        }
        setHandle("moveTab", PanelHandle.MOVE)
        setHandle("resizeTab", PanelHandle.RESIZE)
        glClearColor(0f, 0f, 0f, 1f)
    }

    fun ready(): Boolean {
        if (fence == 0L) return true
        if (glClientWaitSync(fence, 0, 0) == GL_TIMEOUT_EXPIRED) return false
        glDeleteSync(fence)
        fence = 0
        return true
    }

    fun draw(scene: RenderScene, width: Int, height: Int, camera: CameraView): Boolean {
        val cursor = pointer?.position
        var updated = previous != scene || previousWidth != width || previousHeight != height ||
            previousBlank != camera.blank || previousStereo != camera.sideBySide || previousPointer != cursor
        previous = scene
        previousWidth = width
        previousHeight = height
        previousBlank = camera.blank
        previousStereo = camera.sideBySide
        previousPointer = cursor
        val stereo = camera.sideBySide && width % 2 == 0
        val eyeWidth = if (stereo) width / 2 else width
        perPlaneVisible.fill(false)
        var inverse: FloatArray? = null
        if (scene.spatial) {
            val angle = camera.verticalFov.coerceIn(15f, 80f)
            Matrix.perspectiveM(projection, 0, angle, eyeWidth.toFloat() / height, .1f, 25f)
            rotationView(camera)
            Matrix.multiplyMM(viewProjection, 0, projection, 0, view, 0)
            if (pointer != null && !camera.blank) {
                inverse = FloatArray(16).takeIf { Matrix.invertM(it, 0, viewProjection, 0) }
            }
            // A stationary finger still moves through world space when the viewer turns.
            val move = scene.move
            for (plane in scene.planes) {
                model(if (move?.slot == plane.slot) move.position(plane, PointerHits(inverseViewProjection = inverse)) else plane)
                val clip = perPlaneTransform[plane.slot]
                Matrix.multiplyMM(clip, 0, viewProjection, 0, model, 0)
                perPlaneVisible[plane.slot] = inFrustum(clip)
            }
        } else {
            scene.planes.forEach { perPlaneVisible[it.slot] = true }
        }

        for (slot in feeds.indices) {
            val texture = feeds[slot]
            val input = frames.source(slot)
            if (texture.source !== input) {
                discard(slot)
                texture.source = input
                texture.aspect = DEFAULT_ASPECT
                updated = true
            }
            if (perPlaneVisible[slot] && !camera.blank) {
                updated = latch(slot) || updated
            } else if (camera.blank ||
                (texture.valid && System.nanoTime() - texture.receivedNanos > 350_000_000L)
            ) {
                discard(slot)
            }
        }
        if (!updated && !scene.spatial) return false

        glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
        glUniform1f(workspaceBrightnessLocation, scene.brightness.coerceIn(10, 100) / 100f)
        val clarity = scene.pictureClarity
        glUniform2f(clarityLocation, (clarity?.sharpness ?: 0) / 100f, (clarity?.shadowContrast ?: 0) / 100f)
        if (camera.blank) {
            pointer?.hits = PointerHits()
            fence = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
            return true
        }
        val tiles = if (scene.spatial) emptyList() else gridCells(scene.planes, eyeWidth, height)
        val hover = if (pointer != null && cursor != null) {
            val hits = if (scene.spatial) {
                PointerHits(panels = scene.planes.filter { perPlaneVisible[it.slot] }.map {
                    PointerHits.Panel(it.slot, perPlaneTransform[it.slot].copyOf())
                }, inverseViewProjection = inverse)
            } else {
                PointerHits(tiles = tiles.map {
                    PointerHits.Tile(it.plane.slot, it.x.toFloat() / eyeWidth, 1f - (it.y + it.height).toFloat() / height,
                        (it.x + it.width).toFloat() / eyeWidth, 1f - it.y.toFloat() / height)
                })
            }
            pointer.hits = hits
            hits.hitAt(cursor)
        } else null
        if (scene.spatial) {
            glEnable(GL_DEPTH_TEST)
            glDepthFunc(GL_LEQUAL)
            drawEye(scene, 0, eyeWidth, height, hover)
            if (stereo) drawEye(scene, eyeWidth, eyeWidth, height, hover)
        } else {
            glDisable(GL_DEPTH_TEST)
            glUniform1i(handlesLocation, -1)
            drawGrid(tiles, 0)
            if (stereo) drawGrid(tiles, eyeWidth)
        }
        if (cursor != null) {
            glDisable(GL_DEPTH_TEST)
            drawPointer(cursor, hover, 0, eyeWidth, height)
            if (stereo) drawPointer(cursor, hover, eyeWidth, eyeWidth, height)
        }
        fence = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
        return true
    }

    private fun latch(slot: Int): Boolean {
        val texture = feeds[slot]
        val frame = texture.source?.acquire()
        if (frame == null) {
            return texture.valid && discard(slot)
        }
        frame.use {
            if (texture.valid && texture.sequence == frame.sequence) return false
            val sourceRatio = Aspect.ratio(frame.width, frame.height, frame.pixelAspect, frame.rotation)
                ?: return discard(slot)
            val bitmap = frame.bitmap
            val yuy2 = frame.yuy2
            val kind = if (bitmap != null) 1 else 2
            if (bitmap == null && (yuy2 == null || frame.width % 2 != 0 ||
                    yuy2.remaining().toLong() < frame.width.toLong() * frame.height * 2)
            ) return discard(slot)
            glBindTexture(GL_TEXTURE_2D, textures[slot])
            val replace = texture.width != frame.width || texture.height != frame.height || texture.kind != kind
            if (replace) {
                val filter = if (kind == 1) GL_LINEAR else GL_NEAREST
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, filter)
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, filter)
            }
            if (bitmap != null) {
                if (replace) GLUtils.texImage2D(GL_TEXTURE_2D, 0, bitmap, 0)
                else GLUtils.texSubImage2D(GL_TEXTURE_2D, 0, 0, 0, bitmap)
            } else {
                if (replace) {
                    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, frame.width / 2, frame.height, 0, GL_RGBA, GL_UNSIGNED_BYTE, yuy2)
                } else {
                    glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, frame.width / 2, frame.height, GL_RGBA, GL_UNSIGNED_BYTE, yuy2)
                }
            }
            if (glGetError() != GL_NO_ERROR) return discard(slot)
            texture.valid = true
            texture.sequence = frame.sequence
            texture.receivedNanos = frame.receivedNanos
            texture.kind = kind
            texture.aspect = sourceRatio
            texture.width = frame.width
            texture.height = frame.height
            texture.rotation = Math.floorMod(frame.rotation, 360) / 90
            texture.fullRange = frame.fullRange
            texture.bt709 = frame.bt709
        }
        return true
    }

    private fun discard(slot: Int): Boolean {
        val texture = feeds[slot]
        if (texture.width != 0) {
            glBindTexture(GL_TEXTURE_2D, textures[slot])
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 1, 1, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
        }
        texture.valid = false
        texture.width = 0
        texture.height = 0
        texture.kind = 0
        return true
    }

    private fun drawEye(scene: RenderScene, left: Int, width: Int, height: Int, hover: PointerHits.Hit?) {
        glViewport(left, 0, width, height)
        for (plane in scene.planes) {
            if (!perPlaneVisible[plane.slot]) continue
            val handles = when {
                pointer == null -> -1
                hover?.slot != plane.slot -> 0
                hover.handle == PanelHandle.MOVE -> 1
                hover.handle == PanelHandle.RESIZE -> 2
                else -> 0
            }
            glUniform1i(handlesLocation, handles)
            picture(plane, plane.size.width / plane.size.height, perPlaneTransform[plane.slot])
        }
    }

    private fun gridColumns(planes: List<Plane>, width: Int, height: Int): Int {
        val count = planes.size
        if (count <= 1) return 1

        // Keep the familiar grid on visual ties. Change it when another arrangement
        // fits more of the actual pictures into the available window.
        val preferred = if (count == INPUT_LIMIT && width > height) 3 else 2
        var best = preferred
        var bestArea = fittedGridArea(planes, width, height, preferred)
        for (columns in 1..count) {
            if (columns == preferred) continue
            val area = fittedGridArea(planes, width, height, columns)
            if (area > bestArea * 1.000001) {
                best = columns
                bestArea = area
            }
        }
        return best
    }

    private fun fittedGridArea(planes: List<Plane>, width: Int, height: Int, columns: Int): Double {
        val rows = (planes.size + columns - 1) / columns
        val cellWidth = (width / columns).toDouble()
        var area = 0.0
        for (index in planes.indices) {
            val row = index / columns
            val cellHeight = (row + 1) * height / rows - row * height / rows
            val plane = planes[index]
            val aspect = plane.pictureRatio(feeds[plane.slot].aspect).toDouble()
            val pictureWidth = min(cellWidth, cellHeight * aspect)
            area += pictureWidth * (pictureWidth / aspect)
        }
        return area
    }

    private data class GridCell(val plane: Plane, val x: Int, val y: Int, val width: Int, val height: Int)

    private fun gridCells(planes: List<Plane>, width: Int, height: Int): List<GridCell> {
        val count = planes.size
        if (count == 0) return emptyList()
        val columns = gridColumns(planes, width, height)
        val rows = (count + columns - 1) / columns
        return planes.mapIndexedNotNull { index, plane ->
            val column = index % columns
            val row = index / columns
            val cellsThisRow = min(columns, count - row * columns)
            val cellWidth = width / columns
            val start = (width - cellWidth * cellsThisRow) / 2
            val bottom = height - (row + 1) * height / rows
            val cellHeight = height - row * height / rows - bottom
            if (cellWidth < 1 || cellHeight < 1) null
            else GridCell(plane, start + column * cellWidth, bottom, cellWidth, cellHeight)
        }
    }

    private fun drawGrid(cells: List<GridCell>, left: Int) {
        Matrix.setIdentityM(transform, 0)
        for (cell in cells) {
            glViewport(left + cell.x, cell.y, cell.width, cell.height)
            picture(cell.plane, cell.width.toFloat() / cell.height, transform)
        }
    }

    private fun drawPointer(point: PointerPosition, hover: PointerHits.Hit?, left: Int, width: Int, height: Int) {
        glViewport(left, 0, width, height)
        Matrix.setIdentityM(transform, 0)
        Matrix.translateM(transform, 0, point.clipX, point.clipY, 0f)
        Matrix.scaleM(transform, 0, .027f * height / width, .027f, 1f)
        glUniformMatrix4fv(matrixLocation, 1, false, transform, 0)
        glUniform1i(kindLocation, when {
            hover?.handle != null -> 5
            hover != null -> 4
            else -> 3
        })
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun picture(plane: Plane, aspect: Float, matrix: FloatArray) {
        val t = feeds[plane.slot]
        val displayRatio = plane.pictureRatio(t.aspect)
        glBindTexture(GL_TEXTURE_2D, textures[plane.slot])
        glUniform1f(brightnessLocation, plane.brightness.coerceIn(10, 100) / 100f)
        glUniformMatrix4fv(matrixLocation, 1, false, matrix, 0)
        glUniform2f(fitLocation, min(1f, displayRatio / aspect), min(1f, aspect / displayRatio))
        glUniform1f(cropWidthLocation, displayRatio / plane.pictureRotation.orient(t.aspect))
        glUniform1i(kindLocation, if (t.valid) t.kind else 0)
        glUniform1i(rotationLocation, (t.rotation + plane.pictureRotation.clockwiseDegrees / 90) % 4)
        glUniform2i(dimensionsLocation, t.width, t.height)
        glUniform1i(rangeLocation, if (t.fullRange) 1 else 0)
        glUniform1i(matrix709Location, if (t.bt709) 1 else 0)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun model(plane: Plane) {
        Matrix.setIdentityM(model, 0)
        Matrix.translateM(model, 0, plane.x, plane.y, -plane.depth)
        Matrix.rotateM(model, 0, plane.yaw, 0f, 1f, 0f)
        Matrix.scaleM(model, 0, plane.size.width / 2, plane.size.height / 2, 1f)
    }

    private fun rotationView(pose: CameraView) {
        val norm = sqrt(pose.x * pose.x + pose.y * pose.y + pose.z * pose.z + pose.w * pose.w)
        Matrix.setIdentityM(view, 0)
        if (norm < .5f || !norm.isFinite()) return
        val x = -pose.x / norm
        val y = -pose.y / norm
        val z = -pose.z / norm
        val w = pose.w / norm
        view[0] = 1f - 2f * (y * y + z * z)
        view[1] = 2f * (x * y + z * w)
        view[2] = 2f * (x * z - y * w)
        view[4] = 2f * (x * y - z * w)
        view[5] = 1f - 2f * (x * x + z * z)
        view[6] = 2f * (y * z + x * w)
        view[8] = 2f * (x * z + y * w)
        view[9] = 2f * (y * z - x * w)
        view[10] = 1f - 2f * (x * x + y * y)
    }

    private fun inFrustum(m: FloatArray): Boolean {
        for (axis in 0..2) {
            for (sign in -1..1 step 2) {
                val center = m[15] + sign * m[12 + axis]
                val radius = abs(m[3] + sign * m[axis]) + abs(m[7] + sign * m[4 + axis])
                if (center + radius < 0f) return false
            }
        }
        return true
    }

    override fun close() {
        if (fence != 0L) glDeleteSync(fence)
        glDeleteTextures(textures.size, textures, 0)
        glDeleteBuffers(1, vertexBuffer, 0)
        glDeleteVertexArrays(1, vertexArray, 0)
        glDeleteProgram(program)
    }

    private class Texture {
        var source: RenderSource? = null
        var valid = false
        var sequence = 0L
        var receivedNanos = 0L
        var width = 0
        var height = 0
        // Use the last known aspect through frame gaps. Assume widescreen until the first frame.
        var aspect = DEFAULT_ASPECT
        var kind = 0
        var rotation = 0
        var fullRange = false
        var bt709 = false
    }

    private companion object {
        const val DEFAULT_ASPECT = 16f / 9f
        const val VERTEX = """#version 300 es
layout(location = 0) in vec2 xy;
uniform mat4 mvp;
out vec2 uv;
void main() {
    gl_Position = mvp * vec4(xy, 0.0, 1.0);
    uv = vec2(xy.x, -xy.y);
}
"""
        const val FRAGMENT = """#version 300 es
precision highp float;
in vec2 uv;
uniform sampler2D pixels;
uniform vec2 fit;
uniform float cropWidth;
uniform int rotation;
uniform int kind;
uniform ivec2 dimensions;
uniform bool fullRange;
uniform bool bt709;
uniform float brightness;
uniform float workspaceBrightness;
uniform vec2 pictureClarity;
uniform int handles;
uniform vec4 moveTab;
uniform vec4 resizeTab;
out vec4 color;

const vec3 luminance = vec3(0.2126, 0.7152, 0.0722);

float packedLuma(vec4 pair, int x) {
    return (x % 2 == 0) ? pair.r : pair.b;
}

float lumaAt(ivec2 point) {
    point = clamp(point, ivec2(0), dimensions - 1);
    return packedLuma(texelFetch(pixels, ivec2(point.x / 2, point.y), 0), point.x);
}

vec3 enhancePicture(vec3 rgb, float detail) {
    // Ignore low-contrast noise and cap the sharpening correction to limit halos.
    float extraStrength = max(pictureClarity.x - 0.60, 0.0);
    float gain = 1.25 * pictureClarity.x + 1.5 * extraStrength;
    float limit = 0.11 * pictureClarity.x + 0.05 * extraStrength;
    float sharpen = sign(detail) * min(max(abs(detail) - 0.012, 0.0) * gain, limit);
    vec3 sharpened = clamp(rgb + sharpen, 0.0, 1.0);
    // Smoothly dim near-black tones without shifting the black point.
    float shadowWeight = 1.0 - smoothstep(0.0, 0.12, dot(rgb, luminance));
    float shadowGain = 1.0 - 0.75 * pictureClarity.y * shadowWeight;
    return sharpened * shadowGain;
}

void main() {
    if (kind >= 3) {
        float r = length(uv);
        if (r > 1.0 || (r < 0.48 && r > 0.25)) discard;
        vec3 ink = kind == 5 ? vec3(1.0, 0.81, 0.38) : kind == 4 ? vec3(0.63, 1.0, 0.86) : vec3(1.0);
        color = vec4(r > 0.82 ? vec3(0.04) : ink, 1.0);
        return;
    }
    if (handles >= 0) {
        // Use the same local bounds as CPU hit testing. Each tab shares its picture's depth.
        vec2 local = vec2(uv.x, -uv.y);
        vec2 grip = (local - moveTab.xy) / moveTab.zw;
        vec2 corner = (local - resizeTab.xy) / resizeTab.zw;
        bool move = all(lessThanEqual(abs(grip), vec2(1.0)));
        bool resize = all(lessThanEqual(abs(corner), vec2(1.0)));
        if (move || resize) {
            bool focused = move ? handles == 1 : handles == 2;
            vec3 ink = focused ? vec3(1.0, 0.81, 0.38) : vec3(0.84, 0.94, 0.98);
            bool mark;
            if (move) {
                vec2 pill = vec2(max(abs(grip.x) - 0.58, 0.0) * 3.0, grip.y);
                mark = length(pill) < 0.21;
            } else {
                float stripe = corner.x - corner.y;
                mark = max(abs(corner.x), abs(corner.y)) < 0.73 &&
                    (abs(stripe - 0.14) < 0.11 || abs(stripe - 0.82) < 0.11);
            }
            color = vec4(mark ? ink : vec3(0.08, 0.13, 0.16), 1.0);
            return;
        }
    }
    if (kind == 0 || any(greaterThan(abs(uv), fit))) {
        color = vec4(0.0, 0.0, 0.0, 1.0);
        return;
    }
    // Crop around the upright image center, then map back to the stored texture.
    vec2 p = (uv / fit) * vec2(cropWidth, 1.0) * 0.5 + 0.5;
    if (rotation == 1) p = vec2(p.y, 1.0 - p.x);
    if (rotation == 2) p = 1.0 - p;
    if (rotation == 3) p = vec2(1.0 - p.y, p.x);
    if (kind == 1) {
        vec3 rgb = texture(pixels, p).rgb;
        float detail = 0.0;
        if (pictureClarity.x > 0.0) {
            // Reach past the linear gray ramp along an antialiased text stroke.
            // RGB textures have linear filtering, including between the first and second neighbors.
            vec2 radius = 1.5 / vec2(dimensions);
            vec2 dx = vec2(radius.x, 0.0);
            vec2 dy = vec2(0.0, radius.y);
            vec3 neighbors = texture(pixels, p - dx).rgb + texture(pixels, p + dx).rgb
                           + texture(pixels, p - dy).rgb + texture(pixels, p + dy).rgb;
            detail = dot(rgb - 0.25 * neighbors, luminance);
        }
        if (any(greaterThan(pictureClarity, vec2(0.0)))) rgb = enhancePicture(rgb, detail);
        color = vec4(rgb * brightness * workspaceBrightness, 1.0);
        return;
    }
    ivec2 sampleAt = clamp(ivec2(p * vec2(dimensions)), ivec2(0), dimensions - 1);
    vec4 pair = texelFetch(pixels, ivec2(sampleAt.x / 2, sampleAt.y), 0);
    float y = packedLuma(pair, sampleAt.x);
    float detail = 0.0;
    if (pictureClarity.x > 0.0) {
        ivec2 dx = ivec2(1, 0);
        ivec2 dy = ivec2(0, 1);
        // Packed YUY2 needs explicit interpolation between the one- and two-pixel luma samples.
        float nearSum = lumaAt(sampleAt - dx) + lumaAt(sampleAt + dx)
                      + lumaAt(sampleAt - dy) + lumaAt(sampleAt + dy);
        float farSum = lumaAt(sampleAt - 2 * dx) + lumaAt(sampleAt + 2 * dx)
                     + lumaAt(sampleAt - 2 * dy) + lumaAt(sampleAt + 2 * dy);
        detail = y - 0.125 * (nearSum + farSum);
    }
    float u = pair.g - 128.0 / 255.0;
    float v = pair.a - 128.0 / 255.0;
    if (!fullRange) {
        y = (y - 16.0 / 255.0) * 255.0 / 219.0;
        detail *= 255.0 / 219.0;
        u *= 255.0 / 224.0;
        v *= 255.0 / 224.0;
    }
    vec3 rgb;
    if (bt709) rgb = vec3(y + 1.5748 * v, y - 0.187324 * u - 0.468124 * v, y + 1.8556 * u);
    else rgb = vec3(y + 1.402 * v, y - 0.344136 * u - 0.714136 * v, y + 1.772 * u);
    rgb = clamp(rgb, 0.0, 1.0);
    if (any(greaterThan(pictureClarity, vec2(0.0)))) rgb = enhancePicture(rgb, detail);
    color = vec4(rgb * brightness * workspaceBrightness, 1.0);
}
"""

        fun compile(type: Int, source: String): Int {
            val shader = glCreateShader(type)
            glShaderSource(shader, source)
            glCompileShader(shader)
            val status = IntArray(1)
            glGetShaderiv(shader, GL_COMPILE_STATUS, status, 0)
            check(status[0] == GL_TRUE) { glGetShaderInfoLog(shader) }
            return shader
        }

        fun link(): Int {
            val vertex = compile(GL_VERTEX_SHADER, VERTEX)
            val fragment = compile(GL_FRAGMENT_SHADER, FRAGMENT)
            val program = glCreateProgram()
            glAttachShader(program, vertex)
            glAttachShader(program, fragment)
            glLinkProgram(program)
            glDeleteShader(vertex)
            glDeleteShader(fragment)
            val result = IntArray(1)
            glGetProgramiv(program, GL_LINK_STATUS, result, 0)
            check(result[0] == GL_TRUE) { glGetProgramInfoLog(program) }
            return program
        }
    }
}
