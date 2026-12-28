package com.wolfcodes.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R-1.3: the film is timed from the voice that is in it.
 *
 * The first delivery ran twenty seconds past the end of the TTS narration because the scene
 * lengths came from the plan and not from the measured track. These are the numbers that rule.
 */
class WolfFilmTimingTest {

    @Test
    fun `a seventy second narration does not make a ninety second film`() {
        // The delivered demo: four scenes of 540 frames each, 24 fps, 90 s of plan.
        val frames = listOf(540, 540, 540, 540)
        val target = WolfFilmTiming.targetFrames(70_000L, 24)
        assertEquals("70 s + 0.6 s tail at 24 fps", 1694, target)
        val scaled = WolfFilmTiming.scaleFrames(frames, target, 24)
        assertEquals("the film is exactly as long as the voice plus the tail", target, scaled.sum())
        assertTrue("every scene keeps its share", scaled.all { it in 400..450 })
    }

    @Test
    fun `a longer narration stretches the film instead of leaving silence`() {
        val frames = listOf(540, 540, 540, 540)
        val target = WolfFilmTiming.targetFrames(90_000L, 24)
        val scaled = WolfFilmTiming.scaleFrames(frames, target, 24)
        assertEquals(target, scaled.sum())
    }

    @Test
    fun `no scene drops under a second even when the voice is very short`() {
        val scaled = WolfFilmTiming.scaleFrames(listOf(540, 540, 540, 540), 24, 24)
        assertTrue("each scene is at least 24 frames", scaled.all { it >= 24 })
        assertEquals(24 * 4, scaled.sum())
    }

    @Test
    fun `a cue's frames follow its scene's new length`() {
        val cues = listOf(
            WolfHorrorTypographyEngine.Cue(
                text = "سطر",
                startFrame = 100,
                endFrameExclusive = 300,
                placement = WolfHorrorTypographyEngine.Placement.SUBTITLE_BOTTOM,
                motion = WolfHorrorTypographyEngine.Motion.WHISPER_FADE
            )
        )
        val retimed = WolfFilmTiming.rescaleCues(cues, fromFrames = 540, toFrames = 270)
        assertEquals(50, retimed[0].startFrame)
        assertEquals(150, retimed[0].endFrameExclusive)
    }
}
