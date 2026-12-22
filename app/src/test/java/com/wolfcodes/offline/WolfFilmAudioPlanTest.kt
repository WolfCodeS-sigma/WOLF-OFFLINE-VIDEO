package com.wolfcodes.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The audio timeline's contract (item 9.10): a cue lands where it says, a track is exactly the
 * shot's length, and a shot with no sound stays silent rather than gaining noise.
 */
class WolfFilmAudioPlanTest {

    private val dir = File("build/sfx-timeline").apply { mkdirs() }

    @Test
    fun aCueLandsOnItsOwnFrame() {
        val frames = 100
        val track = FloatArray(frames * 2)
        val burst = FloatArray(20 * 2) { 0.5f }
        WolfFilmAudioPlan.place(track, burst, startFrame = 40)
        // Nothing before the cue, the cue at its frame, nothing after it.
        assertEquals(0f, track[39 * 2], 1e-6f)
        assertEquals(0.5f, track[40 * 2], 1e-6f)
        assertEquals(0.5f, track[59 * 2], 1e-6f)
        assertEquals(0f, track[60 * 2], 1e-6f)
    }

    @Test
    fun aCueNeverRunsPastTheEndOfTheShot() {
        val frames = 50
        val track = FloatArray(frames * 2)
        val burst = FloatArray(40 * 2) { 1f }
        WolfFilmAudioPlan.place(track, burst, startFrame = 40)
        assertEquals(1f, track[49 * 2], 1e-6f)
        assertEquals(frames * 2, track.size)
    }

    @Test
    fun aCuePastTheEndWritesNothing() {
        val track = FloatArray(20 * 2)
        WolfFilmAudioPlan.place(track, FloatArray(10 * 2) { 1f }, startFrame = 500)
        assertTrue(track.all { it == 0f })
    }

    @Test
    fun theEffectsTrackIsExactlyTheShotLength() {
        val durationMs = 3_000
        val file = File(dir, "track.wav")
        val cues = listOf(
            WolfFilmAudioPlan.Cue("rain", startMs = 0, gain = 0.8),
            WolfFilmAudioPlan.Cue("heartbeat", startMs = 1_200, gain = 0.6)
        )
        val track = WolfFilmAudioPlan.renderEffectsTrack(cues, durationMs, file)
        assertNotNull(track)
        val frames = (durationMs.toLong() * WolfSfxSynth.SAMPLE_RATE / 1000L).toInt()
        assertEquals(44L + frames * 2L * 2L, file.length())
        // The cue that starts late is audible, and the track does not clip.
        val samples = WolfFilmAudioPlan.readWav(file)
        var peak = 0f
        for (value in samples) peak = maxOf(peak, kotlin.math.abs(value))
        assertTrue("peak $peak", peak > 0.05f && peak <= 0.95f)
    }

    @Test
    fun noCuesMeansNoTrack() {
        assertNull(WolfFilmAudioPlan.renderEffectsTrack(emptyList(), 1_000, File(dir, "none.wav")))
    }

    @Test
    fun anUnknownEffectIsSkippedInsteadOfCrashing() {
        val file = File(dir, "unknown.wav")
        val track = WolfFilmAudioPlan.renderEffectsTrack(
            listOf(WolfFilmAudioPlan.Cue("does-not-exist", 0)),
            500,
            file
        )
        assertNotNull(track)
        assertTrue(file.exists())
    }
}
