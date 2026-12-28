package com.wolfcodes.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WolfHorrorTypographyEngineTest {
    @Test
    fun doesNotInventPhrasesFromHorrorKeywordsWithoutVerifiedSpeechAlignment() {
        val scenes = listOf(
            "وقف الحارس أمام مرآة الممر، ثم سمع طرقات خلف باب الغرفة.",
            "ظل أسود يطارد الحارس داخل المشرحة المهجورة.",
            "في القبو الرطب تردد همس خافت خلف الجدار."
        )
        val cues = WolfHorrorTypographyEngine.plan(scenes, List(scenes.size) { 120 })

        assertEquals(List(scenes.size) { null }, cues)
    }

    @Test
    fun disabledTypographyStillProducesNoCues() {
        val cues = WolfHorrorTypographyEngine.plan(
            listOf("ظهر ظل خلف باب القبو."),
            listOf(120),
            enabled = false
        )

        assertEquals(listOf(null), cues)
    }

    @Test
    fun emptyScenesProduceAnEmptyCueList() {
        assertTrue(WolfHorrorTypographyEngine.plan(emptyList(), emptyList()).isEmpty())
    }

    @Test
    fun fadeEnvelopeRemainsBoundedForAnExplicitVerifiedCue() {
        val cue = WolfHorrorTypographyEngine.Cue(
            text = "النص الحرفي المعتمد",
            startFrame = 10,
            endFrameExclusive = 30,
            placement = WolfHorrorTypographyEngine.Placement.UPPER_LEFT,
            motion = WolfHorrorTypographyEngine.Motion.WHISPER_FADE
        )

        assertEquals(0f, WolfHorrorTypographyEngine.alphaAtFrame(cue, 9), 0f)
        assertTrue(WolfHorrorTypographyEngine.alphaAtFrame(cue, 15) > 0f)
        assertEquals(0f, WolfHorrorTypographyEngine.alphaAtFrame(cue, 30), 0f)
    }

    private fun subtitleCue(text: String, start: Int, end: Int) = WolfHorrorTypographyEngine.Cue(
        text = text,
        startFrame = start,
        endFrameExclusive = end,
        placement = WolfHorrorTypographyEngine.Placement.SUBTITLE_BOTTOM,
        motion = WolfHorrorTypographyEngine.Motion.WHISPER_FADE
    )

    @Test
    fun theBandKeepsTheBottomTwentyPercentClear() {
        // Mostafa, 20/12 (item 21) asked for at least 15% of the frame clear under the line;
        // his review of the first delivery (28/12) asked for a wider margin on a phone, so the
        // band's bottom edge is now 0.80 and the margin is 20%.
        val bottomMargin = 1.0f - WolfHorrorTypographyEngine.SUBTITLE_BAND_BOTTOM_FRACTION
        // The floor is the 15% Mostafa asked for on 20/12; the band sits at 20% now, so this is
        // a floor and not an equality, and a later tightening stays legal.
        assertTrue("bottom margin is $bottomMargin", bottomMargin >= 0.15f - 1e-6f)
        assertTrue("the band sits at the 20% the review asked for", bottomMargin >= 0.20f - 1e-6f)
        assertTrue(
            WolfHorrorTypographyEngine.SUBTITLE_BAND_TOP_FRACTION <
                WolfHorrorTypographyEngine.SUBTITLE_BAND_BOTTOM_FRACTION
        )
        assertTrue(WolfHorrorTypographyEngine.SUBTITLE_BAND_TOP_FRACTION > 0.5f)
    }

    @Test
    fun aFigureReachingIntoTheBandIsReportedAsAnOverlap() {
        // The band now starts at 0.664 (0.80 - 2.2 x 0.062), so a figure framed to 0.60 of the
        // frame leaves it clear and anything from 0.70 down through the band is an overlap.
        assertTrue(!WolfHorrorTypographyEngine.subtitleOverlapsSubject(0.60f))
        assertTrue(WolfHorrorTypographyEngine.subtitleOverlapsSubject(0.70f))
        assertTrue(WolfHorrorTypographyEngine.subtitleOverlapsSubject(0.80f))
        assertTrue(WolfHorrorTypographyEngine.subtitleOverlapsSubject(0.90f))
        assertTrue(WolfHorrorTypographyEngine.subtitleOverlapsSubject(1.0f))
    }

    @Test
    fun aSubjectInTheBandMovesTheLineToTheFreeSide() {
        // Nothing tracked: the line stays centred in the band.
        assertEquals(
            WolfHorrorTypographyEngine.Placement.SUBTITLE_BOTTOM,
            WolfHorrorTypographyEngine.placementFor(null)
        )
        // A subject that clears the band leaves the line where it is. The band's top edge is
        // 0.664 now (0.80 - 2.2 x 0.062), so a figure framed to 0.60 clears it.
        assertEquals(
            WolfHorrorTypographyEngine.Placement.SUBTITLE_BOTTOM,
            WolfHorrorTypographyEngine.placementFor(floatArrayOf(0.10f, 0.60f, 0.60f, 0.80f))
        )
        // A subject standing on the right of the band pushes the line to the left.
        assertEquals(
            WolfHorrorTypographyEngine.Placement.SUBTITLE_LEFT,
            WolfHorrorTypographyEngine.placementFor(floatArrayOf(0.10f, 0.86f, 0.60f, 0.80f))
        )
        // One on the left pushes it to the right.
        assertEquals(
            WolfHorrorTypographyEngine.Placement.SUBTITLE_RIGHT,
            WolfHorrorTypographyEngine.placementFor(floatArrayOf(0.10f, 0.86f, 0.10f, 0.35f))
        )
    }

    @Test
    fun theLineRevealsOneWordAtATime() {
        val cue = subtitleCue("الظل وقف في الباب", 0, 100)
        val words = WolfHorrorTypographyEngine.wordCount(cue.text)
        assertEquals(4, words)

        // Nothing before the cue starts, one word on its first frame, all of them by the end.
        assertEquals("", WolfHorrorTypographyEngine.revealAtFrame(cue, -1))
        assertEquals("الظل", WolfHorrorTypographyEngine.revealAtFrame(cue, 0))
        assertEquals(cue.text, WolfHorrorTypographyEngine.revealAtFrame(cue, 99))

        // The reveal never goes backwards and never shows a word it has not reached.
        var previous = 0
        for (frame in 0 until 100) {
            val shown = WolfHorrorTypographyEngine.wordCount(
                WolfHorrorTypographyEngine.revealAtFrame(cue, frame)
            )
            assertTrue("the reveal went backwards at frame $frame", shown >= previous)
            assertTrue("the reveal ran past the line at frame $frame", shown <= words)
            previous = shown
        }
        assertEquals(words, previous)
    }

    @Test
    fun theTypingSoundFollowsTheWords() {
        val cue = subtitleCue("كلمة كلمة على الشاشة", 24, 124)
        val frames = WolfHorrorTypographyEngine.wordFrames(cue)
        assertEquals(WolfHorrorTypographyEngine.wordCount(cue.text), frames.size)
        assertTrue("the first click lands on the cue's first frame", frames.first() == 24)
        assertTrue("every click is inside the cue", frames.all { it in 24 until 124 })
        assertTrue("the clicks are in order", frames.zipWithNext().all { (a, b) -> a <= b })
    }
}
