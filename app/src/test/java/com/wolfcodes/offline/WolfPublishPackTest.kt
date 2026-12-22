package com.wolfcodes.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The vertical cover's window arithmetic, checked without a device.
 *
 * The cover is a 608 px window cut out of a 1920 px frame and scaled to 1080x1920. The film
 * centres its subtitle line on x = 1094 and the window sits on the subject, so the two disagree
 * by construction; these checks hold the rule that the line wins, the subject has to stay in
 * the window, and a line that cannot fit is refused instead of cut.
 */
class WolfPublishPackTest {

    private val frameWidth = 1920
    private val windowWidth = WolfPublishPack.VERTICAL_WINDOW_WIDTH

    @Test
    fun `with no line the window sits on the subject`() {
        val left = WolfPublishPack.verticalWindowLeft(0.446f, null, frameWidth)!!
        assertEquals(856 - windowWidth / 2, left)
    }

    @Test
    fun `a line that fits pulls the window off the subject but keeps both`() {
        // Run 97's short line: 348 px wide at x 920..1267, subject centre at 0.446 x 1920 = 856.
        val span = WolfPublishPack.Span(920, 1267)
        val left = WolfPublishPack.verticalWindowLeft(0.446f, span, frameWidth)!!
        assertTrue("the line's left edge is inside the window", left <= span.left)
        assertTrue("the line's right edge is inside the window", left + windowWidth - 1 >= span.right)
        assertTrue(
            "the line keeps its margin from the crop's edge",
            left <= span.left - WolfPublishPack.LINE_MARGIN_PX &&
                left + windowWidth - 1 >= span.right + WolfPublishPack.LINE_MARGIN_PX
        )
        val subjectX = (0.446f * frameWidth).toInt()
        assertTrue("the subject is still in the window", subjectX in left..(left + windowWidth - 1))
        assertTrue("the window stayed inside the frame", left >= 0 && left + windowWidth <= frameWidth)
    }

    @Test
    fun `a line that only fits without its margin is refused`() {
        // 570 px of line plus 2 x 24 px of margin is 618 px: wider than the window.
        val span = WolfPublishPack.Span(600, 1169)
        assertNull(WolfPublishPack.verticalWindowLeft(0.5f, span, frameWidth))
    }

    @Test
    fun `the delivered film's own line is refused rather than cut`() {
        // The line on the peak frame of run 97: 991 px wide at x 599..1589. No 608 px window
        // can hold it, so the caller has to pick another frame instead of shipping a cut line.
        val span = WolfPublishPack.Span(599, 1589)
        assertNull(WolfPublishPack.verticalWindowLeft(0.446f, span, frameWidth))
    }

    @Test
    fun `a line at the frame's edge keeps the window inside the frame`() {
        val span = WolfPublishPack.Span(0, 300)
        val left = WolfPublishPack.verticalWindowLeft(0.1f, span, frameWidth)!!
        assertEquals(0, left)
    }

    @Test
    fun `a line and a subject that cannot share a window are refused`() {
        // A line on the left edge and the subject on the right edge: the window cannot hold both.
        val span = WolfPublishPack.Span(40, 380)
        assertNull(WolfPublishPack.verticalWindowLeft(0.95f, span, frameWidth))
    }

    @Test
    fun `the window is 608 px of a 1920 frame and scales to the story's 1080x1920`() {
        assertEquals(608, windowWidth)
        assertEquals(1080.0 / 608.0, WolfPublishPack.VERTICAL_COVER_WIDTH.toDouble() / windowWidth, 1e-9)
        assertEquals(1920, WolfPublishPack.VERTICAL_COVER_HEIGHT)
    }
}
