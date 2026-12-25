package com.wolfcodes.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The shot's small motions (Mostafa, 25/12): the interior segment must not read as a still.
 *
 * Both functions are what the renderer puts on the figure's transform and on the camera, so a
 * frame of the shot is never the previous frame's picture.
 */
class WolfShotMotionTest {

    @Test
    fun theIdleMovesTheBodyOnEveryFrameOfTheShot() {
        val fps = 24
        val frames = 540
        val poses = (0 until frames).map { WolfShotMotion.idlePose(it.toDouble() / fps) }
        // No two frames share a pose: the three periods are incommensurate by construction.
        val distinct = poses.map { "${it[0]}|${it[1]}|${it[2]}" }.distinct().size
        assertEquals("كل فريم لازم يكون له وضعية مختلفة", frames, distinct)
        // And the body never settles: the breath keeps a measurable amplitude late in the shot.
        val late = poses.drop(frames - 48)
        assertTrue(late.any { it[0] > 0.004f })
        assertTrue(late.any { kotlin.math.abs(it[1]) > 0.004f })
        assertTrue(late.any { kotlin.math.abs(it[2]) > 0.04f })
    }

    @Test
    fun theIdleNeverPushesTheFeetThroughTheFloor() {
        // A bob that swings below zero is a foot under the ground: the framing gate counted 128
        // such frames of 540 before the breath became a raised cosine.
        for (frame in 0 until 540) {
            val pose = WolfShotMotion.idlePose(frame / 24.0)
            assertTrue("النَفَس مينزلش تحت الأرض عند الفريم $frame", pose[0] >= 0f)
            assertTrue(pose[0] <= WolfShotMotion.IDLE_BOB_METRES.toFloat() + 0.0001f)
            assertTrue(kotlin.math.abs(pose[1]) <= WolfShotMotion.IDLE_SWAY_METRES.toFloat() + 0.0001f)
            assertTrue(kotlin.math.abs(pose[2]) <= WolfShotMotion.IDLE_YAW_RADIANS.toFloat() + 0.0001f)
        }
    }

    @Test
    fun theStandingBodyMovesEnoughToReadAndNotEnoughToStep() {
        // The framing gate's band: a step moves the vertices by centimetres per frame, and a
        // frozen body does not move at all. The idle has to land between the two.
        val frames = (0 until 540).map { WolfShotMotion.idlePose(it / 24.0) }
        val perFrame = (1 until frames.size).map { index ->
            val a = frames[index - 1]
            val b = frames[index]
            kotlin.math.abs(b[0] - a[0]) + kotlin.math.abs(b[1] - a[1])
        }
        assertTrue("الإيدل مبياخدش خطوة", perFrame.max() < 0.010f)
        val travel = frames.maxOf { it[0] } - frames.minOf { it[0] }
        assertTrue("النَفَس لازم يبان", travel > 0.006f)
        // The turn is what carries the visible idle, and it never stops either.
        val yawTravel = frames.maxOf { it[2] } - frames.minOf { it[2] }
        assertTrue("اللفة لازم تبان", yawTravel > 0.15f)
    }

    @Test
    fun theCameraNeverStopsDriftingIncludingOnTheLastFrame() {
        val first = WolfShotMotion.cameraDrift(0f)
        val last = WolfShotMotion.cameraDrift(1f)
        val lastButOne = WolfShotMotion.cameraDrift(1f - 1f / 539f)
        assertTrue(kotlin.math.abs(last[0] - first[0]) > 0.001f || kotlin.math.abs(last[1] - first[1]) > 0.001f)
        assertTrue(kotlin.math.abs(last[0] - lastButOne[0]) > 0.00001f)
        for (frame in 0..539) {
            val drift = WolfShotMotion.cameraDrift(frame / 539f)
            assertTrue(kotlin.math.abs(drift[0]) <= WolfShotMotion.CAMERA_DRIFT_METRES.toFloat() + 0.0001f)
            assertTrue(kotlin.math.abs(drift[1]) <= WolfShotMotion.CAMERA_DRIFT_LIFT_METRES.toFloat() + 0.0001f)
        }
    }
}
