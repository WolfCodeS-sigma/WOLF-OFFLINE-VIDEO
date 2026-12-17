package com.wolfcodes.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.tan

/**
 * The frame check now measures the character's projected bounds instead of a brightness mask
 * (Mostafa, 17/12 6:00 PM). These tests hold the two halves of that instrument to their jobs:
 * the projection has to be the geometry's own position in the frame, and the bounds have to
 * reject a figure that is really cropped - with the same numbers that were in force before.
 */
class CharacterFrameBoundsTest {

    /** A perspective projection in the convention Filament uses, column-major. */
    private fun perspective(fovYDegrees: Double, aspect: Double): DoubleArray {
        val f = 1.0 / tan(Math.toRadians(fovYDegrees) / 2.0)
        val m = DoubleArray(16)
        m[0] = f / aspect
        m[5] = f
        m[10] = (1000.0 + 0.1) / (0.1 - 1000.0)
        m[11] = -1.0
        m[14] = (2 * 1000.0 * 0.1) / (0.1 - 1000.0)
        return m
    }

    /** A camera at the origin looking down -Z. */
    private val view = doubleArrayOf(
        1.0, 0.0, 0.0, 0.0,
        0.0, 1.0, 0.0, 0.0,
        0.0, 0.0, 1.0, 0.0,
        0.0, 0.0, 0.0, 1.0
    )

    @Test
    fun `a figure level with the camera projects to the frame centre line`() {
        // The box's feet are on the camera's own height, so the feet land on the middle line.
        val box = CharacterFrameProjection.project(
            -0.3, 0.0, -4.2, 0.3, 1.67, -3.8, view, perspective(50.0, 16.0 / 9.0)
        )
        assertNotNull(box)
        val bottom = box!![1].toDouble()
        val top = box[0].toDouble()
        assertEquals("القدمين على خط منتصف الكادر", 0.5, bottom, 0.001)
        assertTrue("الراس فوق خط المنتصف", top < bottom)
        // x is symmetric about the camera axis, so the box is centred horizontally.
        assertEquals("المركز الأفقي", 0.5, ((box[2] + box[3]) / 2.0).toDouble(), 0.001)
    }

    @Test
    fun `the projected box grows as the figure comes closer`() {
        val far = CharacterFrameProjection.project(
            -0.3, 0.0, -4.2, 0.3, 1.67, -3.8, view, perspective(50.0, 16.0 / 9.0)
        )!!
        val near = CharacterFrameProjection.project(
            -0.3, 0.0, -3.0, 0.3, 1.67, -2.6, view, perspective(50.0, 16.0 / 9.0)
        )!!
        val farHeight = (far[1] - far[0]).toDouble()
        val nearHeight = (near[1] - near[0]).toDouble()
        assertTrue("الشخصية القريبة أكبر في الكادر ($nearHeight مقابل $farHeight)", nearHeight > farHeight)
    }

    @Test
    fun `a figure framed inside the bounds has no violations`() {
        // A box that sits where the shot directs: feet at 85% down the frame, head at 25%.
        val reasons = CharacterFrameBounds.violations(
            top = 0.25, bottom = 0.85, left = 0.58, right = 0.72
        )
        assertTrue("المفروض مفيش مخالفات: $reasons", reasons.isEmpty())
    }

    @Test
    fun `feet below the frame are rejected by the same bounds`() {
        // The deliberate crop: the box's bottom is past the bottom edge.
        val reasons = CharacterFrameBounds.violations(
            top = 0.30, bottom = 1.12, left = 0.58, right = 0.72
        )
        assertTrue("لازم يفشل على قطع القدم: $reasons", reasons.isNotEmpty())
        assertTrue(
            "السبب لازم يذكر قطع القدم: $reasons",
            reasons.any { it.contains("مقطوعة") }
        )
        assertTrue(
            "السبب لازم يذكر إن الحدود خارجة من الكادر: $reasons",
            reasons.any { it.contains("خارجة من الكادر") }
        )
    }

    @Test
    fun `a body half out of the frame is rejected even when the numbers look fine`() {
        // Height, centre and bottom all sit inside their ranges; only the body leaving the
        // frame on the right catches it. This is the case the extra assertion exists for.
        val reasons = CharacterFrameBounds.violations(
            top = 0.30, bottom = 0.80, left = 0.62, right = 1.20
        )
        assertTrue("لازم يفشل على خروج الجسم: $reasons", reasons.isNotEmpty())
        assertTrue(
            "السبب لازم يذكر الخروج من الكادر: $reasons",
            reasons.any { it.contains("خارجة من الكادر") }
        )
    }

    @Test
    fun `a figure sitting too high in the frame is rejected`() {
        val reasons = CharacterFrameBounds.violations(
            top = 0.20, bottom = 0.716, left = 0.58, right = 0.72
        )
        assertTrue("لازم يفشل على 0.716 زي الفحص القديم: $reasons", reasons.isNotEmpty())
        assertTrue("السبب لازم يذكر قطع القدم: $reasons", reasons.any { it.contains("مقطوعة") })
    }

    @Test
    fun `a projected box for a figure entirely behind the camera is null`() {
        val box = CharacterFrameProjection.project(
            -0.3, 0.0, 4.2, 0.3, 1.67, 3.8, view, perspective(50.0, 16.0 / 9.0)
        )
        assertTrue("مفيش إسقاط لشخصية ورا الكاميرا", box == null)
    }
}
