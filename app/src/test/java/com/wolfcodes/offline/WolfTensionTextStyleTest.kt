package com.wolfcodes.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The tension ink (R-10.21): blood red to dried black, eroded, and dripping - deterministically.
 *
 * The rasteriser is Android code a JVM test cannot run, but the ink itself is arithmetic on the
 * text and the pixel, so it is checked here.
 */
class WolfTensionTextStyleTest {

    private fun red(colour: Int) = (colour shr 16) and 0xFF
    private fun green(colour: Int) = (colour shr 8) and 0xFF
    private fun blue(colour: Int) = colour and 0xFF

    @Test
    fun theInkRunsFromBloodAtTheStartToDriedBlackAtTheEnd() {
        val start = WolfTensionTextStyle.inkColour(0f)
        val end = WolfTensionTextStyle.inkColour(1f)
        assertTrue("بداية السطر لازم تكون أحمر أعلى", red(start) > red(end))
        assertTrue("البداية لازم تكون حمرا فعلاً", red(start) >= 120)
        assertTrue("آخر السطر لازم يقرب من الأسود", red(end) <= 20)
        assertTrue("اللون لازم يفضل داكن مش أبيض", green(start) < 40 && blue(start) < 40)
        // The alpha the caller asks for is the alpha the ink carries.
        assertEquals(0xFF, (WolfTensionTextStyle.inkColour(0.4f) ushr 24) and 0xFF)
        assertEquals(0x80, (WolfTensionTextStyle.inkColour(0.4f, 0x80) ushr 24) and 0xFF)
    }

    @Test
    fun theInkDarkensMonotonicallyAlongTheLine() {
        var previous = 999
        for (step in 0..10) {
            val value = red(WolfTensionTextStyle.inkColour(step / 10f))
            assertTrue("المنحنى لازم يكون رتيب عند $step", value <= previous)
            previous = value
        }
    }

    @Test
    fun theSameTextErodesTheSamePixelsAndNotAllOfThem() {
        val text = "وفي الآخر طلعت على المقابر"
        var eroded = 0
        var kept = 0
        for (x in 0 until 200) {
            for (y in 0 until 40) {
                val a = WolfTensionTextStyle.isEroded(text, x, y, 40)
                val b = WolfTensionTextStyle.isEroded(text, x, y, 40)
                assertEquals("نفس النص لازم ياكل نفس البكسلات", a, b)
                if (a) eroded++ else kept++
            }
        }
        assertTrue("لازم يكون فيه تآكل", eroded > 0)
        assertTrue("التآكل مياكلش النص كله", kept > eroded)
    }

    @Test
    fun dripsAreSparseAndBounded() {
        val text = "لقيت قبر مفتوح ومكتوب عليه اسمي"
        var withDrip = 0
        for (column in 0 until 400) {
            val length = WolfTensionTextStyle.dripLength(text, column)
            assertTrue("طول التقطير جوّه الحد", length in 0..WolfTensionTextStyle.DRIP_MAX_PIXELS)
            if (length > 0) withDrip++
        }
        assertTrue("لازم يكون فيه تقطير", withDrip > 0)
        assertTrue("التقطير مش على كل عمود", withDrip < 400 / 2)
    }
}
