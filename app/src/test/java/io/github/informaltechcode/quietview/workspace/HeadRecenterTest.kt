// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.workspace

import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import io.github.informaltechcode.quietview.geometry.CENTERED_ROW_DEPTH
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class HeadRecenterTest {
    private fun near(expected: Vector3, actual: Vector3) = assertTrue(
        "Expected $expected, got $actual", (expected - actual).length < .0001f,
    )

    @Test fun projectsTheWearersTranslatedEyePositionAlongYawAndPitch() {
        val eye = Vector3(.64f, 1.45f, -.82f)
        val tilt = Quaternion.fromAxisAngle(Vector3.Right, 30f)
        for (sign in listOf(-1f, 1f)) {
            val yaw = Quaternion.fromAxisAngle(Vector3.Up, 90f * sign)
            val head = Pose(eye, yaw * tilt)
            val target = rowTargetFromHead(head)
            val direction = Vector3(-sign * .8660254f, .5f, 0f)
            near(eye + direction * CENTERED_ROW_DEPTH, target.translation)
            near(direction, target.forward)
        }
    }

    @Test fun lookingDownWithHeadRolledStillProducesALevelRow() {
        val view = Quaternion.fromAxisAngle(Vector3.Up, -32f) * Quaternion.fromAxisAngle(Vector3.Right, -23f)
        val leaned = Pose(Vector3(.2f, .8f, 1f), view * Quaternion.fromAxisAngle(Vector3.Forward, 38f))
        val target = rowTargetFromHead(leaned)
        near(leaned.forward, target.forward)
        assertEquals(0f, target.right.y, .0001f)
        assertTrue(target.up.y > 0f)
        near(leaned.translation + leaned.forward * CENTERED_ROW_DEPTH, target.translation)
    }

    @Test fun lookingStraightUpOrDownKeepsTheWearersHorizontalAxis() {
        for (pitch in listOf(-90f, 90f)) {
            val head = Pose(Vector3(0f, 1.5f, 0f),
                Quaternion.fromAxisAngle(Vector3.Up, 50f) * Quaternion.fromAxisAngle(Vector3.Right, pitch))
            val target = rowTargetFromHead(head)
            near(head.forward, target.forward)
            near(head.right, target.right)
            assertTrue(abs(target.translation.y - head.translation.y) > 2f)
        }
    }

    @Test fun aLateActivityOriginChangeReprojectsTheSameWorldTargetUntilTheDeadline() {
        val head = Pose(Vector3(.4f, .85f, -.2f), Quaternion.fromAxisAngle(Vector3.Right, 23f))
        val target = SettlingHeadTarget(head, deadline = 1_700)
        val first = checkNotNull(target.project(1_000) { it })
        val movedOrigin = Pose(Vector3(.8f, -.31f, 1.1f), Quaternion.fromAxisAngle(Vector3.Up, -38f))
        val second = checkNotNull(target.project(1_150) { movedOrigin.inverse.compose(it) })
        assertTrue((first.translation - second.translation).length > .25f)
        val world = movedOrigin.compose(second)
        near(first.translation, world.translation)
        near(first.forward, world.forward)
        assertNull(target.project(1_700) { error("Should discard the sampled target") })
    }
}
