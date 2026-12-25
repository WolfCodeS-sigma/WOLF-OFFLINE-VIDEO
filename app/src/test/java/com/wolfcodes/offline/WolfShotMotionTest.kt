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
        assertTrue(late.any { kotlin.math.abs(it[0]) > 0.004f })
        assertTrue(late.any { kotlin.math.abs(it[1]) > 0.003f })
        assertTrue(late.any { kotlin.math.abs(it[2]) > 0.015f })
    }

    @Test
    fun theIdleStaysInsideTheFiguresOwnFootprint() {
        for (frame in 0 until 540) {
            val pose = WolfShotMotion.idlePose(frame / 24.0)
            assertTrue(kotlin.math.abs(pose[0]) <= WolfShotMotion.IDLE_BOB_METRES.toFloat() + 0.0001f)
            assertTrue(kotlin.math.abs(pose[1]) <= WolfShotMotion.IDLE_SWAY_METRES.toFloat() + 0.0001f)
            assertTrue(kotlin.math.abs(pose[2]) <= WolfShotMotion.IDLE_YAW_RADIANS.toFloat() + 0.0001f)
        }
    }

    @Test
    fun theCameraNeverStopsDriftingIncludingOnTheLastFrame() {
        val first = WolfShotMotion.cameraDrift(0f)
        val last = WolfShotMotion.cameraDrift(1f)
        val lastButOne = WolfShotMotion.cameraDrift(1f - 1f / 539f)
        // The last frame is not the first one, and it is not a held frame either.
        assertTrue(kotlin.math.abs(last[0] - first[0]) > 0.001f || kotlin.math.abs(last[1] - first[1]) > 0.001f)
        assertTrue(kotlin.math.abs(last[0] - lastButOne[0]) > 0.00001f)
        // Centimetres, not metres: the drift must not walk the camera through a wall.
        for (frame in 0..539) {
            val drift = WolfShotMotion.cameraDrift(frame / 539f)
            assertTrue(kotlin.math.abs(drift[0]) <= WolfShotMotion.CAMERA_DRIFT_METRES.toFloat() + 0.0001f)
            assertTrue(kotlin.math.abs(drift[1]) <= WolfShotMotion.CAMERA_DRIFT_LIFT_METRES.toFloat() + 0.0001f)
        }
    }
}
