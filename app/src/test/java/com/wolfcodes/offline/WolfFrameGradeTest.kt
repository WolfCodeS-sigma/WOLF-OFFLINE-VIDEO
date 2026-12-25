package com.wolfcodes.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The highlight roll-off (Mostafa, 25/12): the figure's sheen must read as a highlight, not as
 * a clipped white patch. The curve is pure, so it is checked here rather than on a frame.
 */
class WolfFrameGradeTest {

    @Test
    fun theMidsAndShadowsAreUntouched() {
        for (value in 0..209) {
            assertEquals("القيمة $value تحت الركبة لازم تفضل زي ما هي", value, WolfFrameGrade.rollOff(value.toFloat()))
        }
    }

    @Test
    fun theTopOfTheRangeIsCompressedNotClipped() {
        val knee = (WolfFrameGrade.HIGHLIGHT_KNEE * 255f).toInt()
        // Just above the knee the curve barely moves - that is the point of a soft knee - so
        // the measurable lift is taken a little further up the range.
        val justAbove = WolfFrameGrade.rollOff(knee + 20f)
        val full = WolfFrameGrade.rollOff(255f)
        assertTrue(justAbove > knee)
        assertTrue("أعلى قيمة لازم تفضل أقل من ٢٥٥", full < 255)
        assertTrue("لازم يفضل فرق واضح فوق الركبة", full - knee >= 8)
        // Monotonic: a brighter input never gives a darker output.
        var previous = -1
        for (value in 0..255) {
            val out = WolfFrameGrade.rollOff(value.toFloat())
            assertTrue("المنحنى لازم يكون رتيب عند $value", out >= previous)
            previous = out
        }
    }

    @Test
    fun aClippedSheenKeepsItsColourInsteadOfTurningWhite() {
        // Two channels that were both clipping stay ordered after the knee: the highlight keeps
        // the hue of the surface under it instead of collapsing to a white patch.
        val warmR = WolfFrameGrade.rollOff(255f)
        val warmG = WolfFrameGrade.rollOff(238f)
        val warmB = WolfFrameGrade.rollOff(210f)
        assertTrue(warmR > warmG)
        assertTrue(warmG > warmB)
    }
}
