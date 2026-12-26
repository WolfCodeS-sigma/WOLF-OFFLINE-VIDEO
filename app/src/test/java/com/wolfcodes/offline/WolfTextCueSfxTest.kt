package com.wolfcodes.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sounds of the text (R-10.22) checked without a device: the timing is arithmetic, so it can
 * be proven here rather than listened to on a phone.
 */
class WolfTextCueSfxTest {

    private fun cue(
        text: String,
        startFrame: Int,
        endFrameExclusive: Int
    ) = WolfHorrorTypographyEngine.Cue(
        text = text,
        startFrame = startFrame,
        endFrameExclusive = endFrameExclusive,
        placement = WolfHorrorTypographyEngine.Placement.SUBTITLE_BOTTOM,
        motion = WolfHorrorTypographyEngine.Motion.WHISPER_FADE
    )

    @Test
    fun `no cues means no sounds`() {
        assertTrue(WolfTextCueSfx.plan(emptyList(), 24).isEmpty())
    }

    @Test
    fun `an unusable frame rate produces nothing instead of failing`() {
        assertTrue(WolfTextCueSfx.plan(listOf(cue("نص", 0, 24)), 0).isEmpty())
        assertTrue(WolfTextCueSfx.plan(listOf(cue("نص", 0, 24)), 240).isEmpty())
    }

    @Test
    fun `clicks start on the reveal frame and stay inside the line`() {
        val planned = WolfTextCueSfx.plan(listOf(cue("البيت كان بيسقف", 24, 120)), 24)
        val clicks = planned.filter { it.effect == WolfSfxLibrary.TYPEWRITER.name }
        assertTrue("a line must type", clicks.isNotEmpty())
        assertEquals("the first click is on the reveal frame", 1000, clicks.first().startMs)
        assertTrue(
            "no click runs past the line",
            clicks.all { it.startMs < WolfTextCueSfx.frameToMs(120, 24) }
        )
        assertTrue(
            "clicks never crowd closer than the floor",
            clicks.zipWithNext().all { (a, b) -> b.startMs - a.startMs >= WolfTextCueSfx.MIN_CLICK_STEP_MS }
        )
    }

    @Test
    fun `a long line types no more than the click cap`() {
        val long = "ا".repeat(400)
        val clicks = WolfTextCueSfx.plan(listOf(cue(long, 0, 240)), 24)
            .count { it.effect == WolfSfxLibrary.TYPEWRITER.name }
        assertEquals(WolfTextCueSfx.MAX_CLICKS_PER_CUE, clicks)
    }

    @Test
    fun `the whoosh ends the line and the creak lands on every fourth one`() {
        val cues = (0 until 4).map { index ->
            cue("سطر رقم $index", index * 96, index * 96 + 96)
        }
        val planned = WolfTextCueSfx.plan(cues, 24)
        val creaks = planned.filter { it.effect == WolfSfxLibrary.DOOR_CREAK.name }
        assertEquals("one creak in four lines", 1, creaks.size)
        assertEquals("the creak is on the first line", 0, creaks.first().startMs)
        val lastWhoosh = planned.last { it.effect == WolfSfxLibrary.WHOOSH.name }
        val filmEnd = WolfTextCueSfx.frameToMs(4 * 96, 24)
        assertTrue("the whoosh runs into the line's last frames", lastWhoosh.startMs < filmEnd)
        assertTrue(
            "the whoosh does not start before its line",
            lastWhoosh.startMs >= WolfTextCueSfx.frameToMs(3 * 96, 24)
        )
        assertTrue("the plan is in time order", planned.zipWithNext().all { (a, b) -> a.startMs <= b.startMs })
    }

    @Test
    fun `a segment's cues are shifted by where that segment starts in the film`() {
        val perSegment = listOf(
            listOf(cue("الأول", 0, 96)),
            emptyList(),
            listOf(cue("التالت", 0, 96))
        )
        val planned = WolfTextCueSfx.planFilm(perSegment, listOf(96, 48, 96), 24)
        val thirdStart = WolfTextCueSfx.frameToMs(96 + 48, 24)
        assertTrue(
            "the third segment's sounds land after its own first frame",
            planned.any { it.startMs >= thirdStart }
        )
        assertTrue(
            "nothing from the third segment plays during the first",
            planned.filter { it.startMs < WolfTextCueSfx.frameToMs(96, 24) }.isNotEmpty()
        )
    }
}
