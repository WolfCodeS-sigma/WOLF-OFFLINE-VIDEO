package com.wolfcodes.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R-10.28: the door leaf's opening is baked into the shot's own clock.
 *
 * The angle has to be the same on every render, it has to stay shut until the shot is under way,
 * and it must not swing past its stop. These are the numbers the renderer reads.
 */
class WolfDoorActionTest {

    @Test
    fun `the leaf is shut until the action starts`() {
        val start = WolfDoorAction.startFrame(540)
        assertEquals(0.0, WolfDoorAction.angleDegrees(0, start), 1e-9)
        assertEquals(0.0, WolfDoorAction.angleDegrees(start, start), 1e-9)
    }

    @Test
    fun `it opens smoothly and stops at its own limit`() {
        val start = WolfDoorAction.startFrame(540)
        val quarter = WolfDoorAction.angleDegrees(start + WolfDoorAction.OPEN_FRAMES / 4, start)
        val half = WolfDoorAction.angleDegrees(start + WolfDoorAction.OPEN_FRAMES / 2, start)
        val done = WolfDoorAction.angleDegrees(start + WolfDoorAction.OPEN_FRAMES, start)
        assertTrue("a quarter of the swing is under a half", quarter < half)
        assertTrue("the swing passes its midpoint", half > WolfDoorAction.MAX_ANGLE_DEGREES * 0.4)
        assertEquals(WolfDoorAction.MAX_ANGLE_DEGREES, done, 1e-9)
        // Past the end it holds; it never swings back or further.
        assertEquals(
            WolfDoorAction.MAX_ANGLE_DEGREES,
            WolfDoorAction.angleDegrees(start + WolfDoorAction.OPEN_FRAMES * 3, start),
            1e-9
        )
    }

    @Test
    fun `the action fits inside the shot it is baked into`() {
        listOf(48, 120, 300, 540).forEach { frames ->
            val start = WolfDoorAction.startFrame(frames)
            assertTrue("start $start is inside a $frames-frame shot", start >= 0)
            assertTrue(
                "the swing ends inside a $frames-frame shot",
                start + WolfDoorAction.OPEN_FRAMES <= frames
            )
        }
    }

    @Test
    fun `the creak lands on the frame the leaf starts moving`() {
        val start = WolfDoorAction.startFrame(540)
        assertEquals(start * 1000 / 24, WolfDoorAction.creakStartMs(start, 24))
    }

    @Test
    fun `only the plan's own word asks for the action`() {
        assertTrue(WolfDoorAction.requested("open"))
        assertTrue(WolfDoorAction.requested(" OPEN "))
        assertTrue(!WolfDoorAction.requested(""))
        assertTrue(!WolfDoorAction.requested("closed"))
    }
}
