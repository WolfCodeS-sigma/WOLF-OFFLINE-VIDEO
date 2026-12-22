package com.wolfcodes.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/**
 * The loudness and peak measurements the mix is judged by (RM-4).
 *
 * These are checked against signals whose loudness is known by construction: a sine at a
 * known amplitude, silence, and a signal that is clipped by definition. The tolerances are
 * wide enough for the re-derived K-weighting at 22.05 kHz and tight enough to catch a
 * measurement that has stopped measuring.
 */
class WolfAudioLoudnessTest {

    private fun sine(amplitude: Double, seconds: Double, sampleRate: Int = 22050, hz: Double = 1000.0): DoubleArray {
        val count = (seconds * sampleRate).toInt()
        return DoubleArray(count) { index ->
            amplitude * sin(2.0 * PI * hz * index / sampleRate)
        }
    }

    @Test
    fun `a sine at a known level measures near that level`() {
        // -20 dBFS is an amplitude of 0.1. A 1 kHz tone sits inside the K-weighting's shelf,
        // so the measured loudness is close to the tone's own level.
        val samples = sine(0.1, 3.0)
        val lufs = WolfAudioLoudness.integratedLufs(samples, 22050)
        assertTrue("expected about -20 LUFS but measured $lufs", lufs in -23.5..-17.5)
    }

    @Test
    fun `a louder sine measures louder`() {
        val quiet = WolfAudioLoudness.integratedLufs(sine(0.05, 2.0), 22050)
        val loud = WolfAudioLoudness.integratedLufs(sine(0.20, 2.0), 22050)
        // Four times the amplitude is 12 dB, within a decibel of measurement.
        assertEquals(12.0, loud - quiet, 1.0)
    }

    @Test
    fun `silence has no loudness`() {
        val lufs = WolfAudioLoudness.integratedLufs(DoubleArray(22050), 22050)
        assertTrue(lufs.isInfinite() && lufs < 0)
    }

    @Test
    fun `true peak reads the sample peak of a full scale sine`() {
        val samples = sine(1.0, 1.0)
        val peak = WolfAudioLoudness.truePeakDbfs(samples)
        assertTrue("expected about 0 dBFS but measured $peak", peak in -0.6..0.6)
    }

    @Test
    fun `true peak catches a signal that is already over full scale`() {
        val samples = sine(1.4, 1.0)
        val peak = WolfAudioLoudness.truePeakDbfs(samples)
        assertTrue("a clipped signal has to read above 0 dBFS, measured $peak", peak > 1.5)
    }

    @Test
    fun `a layer louder than the narration fails the report`() {
        val narration = sine(0.05, 2.0)
        val tooLoud = sine(0.5, 2.0)
        val report = WolfAudioLoudness.report(
            mix = DoubleArray(narration.size) { narration[it] + tooLoud[it] },
            sampleRate = 22050,
            layers = mapOf(WolfAudioLoudness.NARRATION to narration, "effects" to tooLoud)
        )
        assertFalse(report.passes())
        assertTrue(report.describe().contains("effects"))
    }

    @Test
    fun `a balanced mix with headroom passes`() {
        val narration = sine(0.20, 2.0)
        val effects = sine(0.02, 2.0)
        val mix = DoubleArray(narration.size) { narration[it] + effects[it] }
        val report = WolfAudioLoudness.report(
            mix = mix,
            sampleRate = 22050,
            layers = mapOf(WolfAudioLoudness.NARRATION to narration, "effects" to effects)
        )
        assertTrue(report.describe(), report.passes(peakCeilingDbfs = -1.0))
        assertTrue(report.describe(), report.truePeakDbfs <= -1.0)
    }
}
