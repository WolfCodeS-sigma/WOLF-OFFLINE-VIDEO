package com.wolfcodes.offline

import org.junit.Assert.assertEquals
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertTrue
import org.junit.Test

class WolfAudioMixerTest {
    @Test
    fun mixedPcmAlwaysFillsTheRequestedFilmDurationWhenSourcesEndEarly() {
        val directory = Files.createTempDirectory("wolf-audio-duration-").toFile()
        try {
            val narration = File(directory, "narration.pcm").apply { writeBytes(ByteArray(200) { 40 }) }
            val effects = File(directory, "effects.pcm").apply { writeBytes(ByteArray(100) { 20 }) }
            val output = File(directory, "mixed.pcm")

            WolfAudioMixer.mixPcmFiles(
                narration, effects, output, 1_000_000L,
                narrationGain = 0.92, effectsGain = 0.30
            )

            assertEquals(44_100L, output.length())
        } finally {
            directory.deleteRecursively()
        }
    }


    @Test
    fun silenceRemainsSilent() {
        assertEquals(0, WolfAudioMixer.mixSample(0.0, 0.0).toInt())
    }

    @Test
    fun narrationAndEffectsAreAddedIntoOneMixedSample() {
        val voiceOnly = WolfAudioMixer.mixSample(0.24, 0.0).toInt()
        val layered = WolfAudioMixer.mixSample(0.24, 0.50).toInt()
        assertTrue(layered > voiceOnly)
    }

    @Test
    fun narrationHasHigherDefaultGainThanEffects() {
        val voiceOnly = WolfAudioMixer.mixSample(0.30, 0.0).toInt()
        val effectsOnly = WolfAudioMixer.mixSample(0.0, 0.30).toInt()
        assertTrue(voiceOnly > effectsOnly)
    }

    @Test
    fun narrationActivityDucksEffectsAndSilenceRestoresTheirLevel() {
        val quiet = WolfAudioMixer.effectsDuckingGain(0.0)
        val active = WolfAudioMixer.effectsDuckingGain(0.08)
        assertEquals(1.0, quiet, 0.0001)
        assertTrue(active < quiet)
        assertTrue(active >= 0.40)
    }

    @Test
    fun noiseGateReducesTheNoiseFloorButKeepsNormalVoiceLevels() {
        assertEquals(0.0, WolfAudioMixer.noiseGateGain(0.0), 0.0001)
        assertTrue(WolfAudioMixer.noiseGateGain(0.002) in 0.0..1.0)
        assertEquals(1.0, WolfAudioMixer.noiseGateGain(0.02), 0.0001)
    }

    @Test
    fun duckingDoesNotChangeNarrationLevel() {
        val unDucked = WolfAudioMixer.mixSample(0.25, 0.4, 0.92, 0.30, 1.0)
        val ducked = WolfAudioMixer.mixSample(0.25, 0.4, 0.92, 0.30, 0.42)
        assertTrue(unDucked > ducked)
        assertEquals(
            WolfAudioMixer.mixSample(0.25, 0.0, 0.92, 0.30, 0.42),
            WolfAudioMixer.mixSample(0.25, 0.8, 0.92, 0.0, 0.42)
        )
    }

    @Test
    fun limiterPreventsClippingForStrongLayeredSignals() {
        val samples = listOf(
            WolfAudioMixer.mixSample(1.0, 1.0),
            WolfAudioMixer.mixSample(-1.0, -1.0),
            WolfAudioMixer.mixSample(20.0, 20.0),
            WolfAudioMixer.mixSample(-20.0, -20.0)
        )
        samples.forEach { sample ->
            assertTrue(sample.toInt() in -32112..32112)
        }
    }

    @Test
    fun effectsCanBeMutedWithoutChangingNarrationGain() {
        val withEffects = WolfAudioMixer.mixSample(0.25, 0.75, 0.92, 0.30)
        val mutedEffects = WolfAudioMixer.mixSample(0.25, 0.75, 0.92, 0.0)
        val narrationOnly = WolfAudioMixer.mixSample(0.25, 0.0, 0.92, 0.0)
        assertTrue(withEffects > mutedEffects)
        assertEquals(narrationOnly, mutedEffects)
    }

    @Test
    fun theEffectsAreDuckedByAtLeastFiveDecibelsWhileTheNarratorSpeaks() {
        // A ducking that only shaves a decibel is not ducking: the bed has to get out of the
        // narrator's way. The mixer's own curve is the contract, and it is measured here in
        // decibels so a change that quietly weakens it fails.
        val silent = WolfAudioMixer.effectsDuckingGain(0.0)
        val speaking = WolfAudioMixer.effectsDuckingGain(0.06)
        assertEquals(1.0, silent, 1e-6)
        val depthDb = 20.0 * kotlin.math.log10(speaking / silent)
        assertTrue("ducking depth was ${depthDb} dB", depthDb <= -5.0)
    }
}
