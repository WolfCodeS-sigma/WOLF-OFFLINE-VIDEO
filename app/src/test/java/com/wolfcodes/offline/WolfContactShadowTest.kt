package com.wolfcodes.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The contact shadow's contract (9.7 part B): it darkens the floor under the figure's own feet
 * on this frame, it follows the box it is given, and it leaves the rest of the frame alone.
 */
class WolfContactShadowTest {

    private fun frame(width: Int, height: Int, value: Int = 100): ByteBuffer {
        val buffer = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())
        for (pixel in 0 until width * height) {
            val index = pixel * 4
            buffer.put(index, value.toByte())
            buffer.put(index + 1, value.toByte())
            buffer.put(index + 2, value.toByte())
            buffer.put(index + 3, 0xFF.toByte())
        }
        return buffer
    }

    private fun luma(buffer: ByteBuffer, width: Int, x: Int, y: Int): Int {
        val index = (y * width + x) * 4
        return buffer.get(index).toInt() and 0xFF
    }

    @Test
    fun darkensTheFloorUnderTheFeet() {
        val width = 200
        val height = 100
        val buffer = frame(width, height)
        // A figure standing in the middle of the frame with its feet at the floor line.
        WolfContactShadow.apply(buffer, width, height, floatArrayOf(0.20f, 0.90f, 0.45f, 0.55f))
        val centre = luma(buffer, width, 100, 90)
        assertTrue("the shadow must darken its centre, was $centre", centre < 100)
        // A corner of the frame is not the floor under the figure.
        assertEquals(100, luma(buffer, width, 5, 5))
    }

    @Test
    fun followsTheBoxInsteadOfAFixedSpot() {
        val width = 200
        val height = 100
        val left = frame(width, height)
        WolfContactShadow.apply(left, width, height, floatArrayOf(0.20f, 0.90f, 0.10f, 0.20f))
        val right = frame(width, height)
        WolfContactShadow.apply(right, width, height, floatArrayOf(0.20f, 0.90f, 0.80f, 0.90f))
        // The two boxes put the figure on opposite sides, so each shadow must darken its own
        // side and leave the other side alone.
        assertTrue(luma(left, width, 30, 90) < 100)
        assertEquals(100, luma(left, width, 170, 90))
        assertTrue(luma(right, width, 170, 90) < 100)
        assertEquals(100, luma(right, width, 30, 90))
    }

    @Test
    fun neverLiftsAPixel() {
        val width = 60
        val height = 40
        val buffer = frame(width, height, value = 0)
        WolfContactShadow.apply(buffer, width, height, floatArrayOf(0.1f, 0.9f, 0.4f, 0.6f))
        assertEquals(0, luma(buffer, width, 30, 36))
    }

    @Test
    fun leavesTheFrameAloneWithoutABox() {
        val width = 60
        val height = 40
        val buffer = frame(width, height)
        WolfContactShadow.apply(buffer, width, height, null)
        assertEquals(100, luma(buffer, width, 30, 36))
    }

    @Test
    fun narrowsWhenTheFigureStands() {
        val width = 200
        val height = 100
        val box = floatArrayOf(0.20f, 0.90f, 0.45f, 0.55f)
        val walking = frame(width, height)
        WolfContactShadow.apply(walking, width, height, box, standWeight = 0f)
        val standing = frame(width, height)
        WolfContactShadow.apply(standing, width, height, box, standWeight = 1f)
        // A point inside the walking shadow but outside the narrower standing one:
        // the walking radius is (bottom - top) * height * WIDTH_OF_FIGURE, the standing one is
        // that radius times (1 - STAND_NARROWS).
        val walkingRadius = (0.90f - 0.20f) * height * WolfContactShadow.WIDTH_OF_FIGURE
        val x = (100 + walkingRadius * 0.85f).toInt()
        // Sampled on the feet line itself: the shadow is an ellipse, so a point that is inside
        // it horizontally is outside it vertically once it is far enough below the feet.
        val feetLine = (0.86f * height).toInt()
        assertTrue(luma(walking, width, x, feetLine) < 100)
        assertEquals(100, luma(standing, width, x, feetLine))
    }
}
