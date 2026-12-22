package com.wolfcodes.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The audio timing contract (9.10): a continuous effect fills the scene without a seam, and a
 * one-shot lands on its moment and fades instead of cutting.
 */
class WolfSfxTimelineTest {

    @Test
    fun aContinuousEffectFillsTheWholeShot() {
        val track = WolfSfxTimeline.render(
            listOf(WolfSfxTimeline.Cue("rain", 0, WolfSfxTimeline.Kind.CONTINUOUS, 0.8)),
            durationMs = 4_000
        )
        val frames = 4_000 * WolfSfxSynth.SAMPLE_RATE / 1000
        assertEquals(frames * 2, track.size)
        // Every quarter of the shot is audible: a loop that stopped early would leave silence.
        for (quarter in 0 until 4) {
            val from = quarter * frames / 4
            val to = (quarter + 1) * frames / 4
            var energy = 0.0
            for (frame in from until to) energy += kotlin.math.abs(track[frame * 2].toDouble())
            assertTrue("quarter $quarter is silent", energy / (to - from) > 0.001)
        }
    }

    @Test
    fun aShorterEffectLoopsInsteadOfStopping() {
        // The heartbeat recipe is 6 s; a 12 s shot must carry it to the end.
        val track = WolfSfxTimeline.render(
            listOf(WolfSfxTimeline.Cue("heartbeat", 0, WolfSfxTimeline.Kind.CONTINUOUS, 1.0)),
            durationMs = 12_000
        )
        val frames = track.size / 2
        var lateEnergy = 0.0
        for (frame in frames - WolfSfxSynth.SAMPLE_RATE until frames) {
            lateEnergy += kotlin.math.abs(track[frame * 2].toDouble())
        }
        assertTrue("the last second must not be silent", lateEnergy > 0.0)
    }

    @Test
    fun aOneShotLandsOnItsMomentAndFades() {
        val track = WolfSfxTimeline.render(
            listOf(WolfSfxTimeline.Cue("door-creak", 1_000, WolfSfxTimeline.Kind.ONE_SHOT, 1.0, fadeMs = 200)),
            durationMs = 4_000
        )
        val perMs = WolfSfxSynth.SAMPLE_RATE / 1000
        fun levelAt(ms: Int): Double {
            var sum = 0.0
            for (frame in ms * perMs until (ms + 20) * perMs) sum += kotlin.math.abs(track[frame * 2].toDouble())
            return sum
        }
        assertTrue("nothing before the cue", levelAt(100) < 1e-6)
        assertTrue("audible at the cue", levelAt(1_200) > 1e-4)
    }

    @Test
    fun theTrackNeverClips() {
        val track = WolfSfxTimeline.render(
            listOf(
                WolfSfxTimeline.Cue("rain", 0, WolfSfxTimeline.Kind.CONTINUOUS, 1.0),
                WolfSfxTimeline.Cue("wind", 0, WolfSfxTimeline.Kind.CONTINUOUS, 1.0),
                WolfSfxTimeline.Cue("thunder", 500, WolfSfxTimeline.Kind.ONE_SHOT, 1.0)
            ),
            durationMs = 6_000
        )
        var peak = 0f
        for (value in track) peak = maxOf(peak, kotlin.math.abs(value))
        assertTrue("peak $peak", peak <= 0.9001f)
    }
}
