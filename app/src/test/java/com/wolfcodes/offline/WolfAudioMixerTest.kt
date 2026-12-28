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

    @Test
    fun thePeakIsTheNarrationsLoudestWindowNotAPositionOnTheTimeline() {
        val directory = Files.createTempDirectory("wolf-audio-peak-").toFile()
        try {
            // 6 s of quiet room tone with one loud second at 2.0-3.0 s: the peak is measured
            // from the samples, so it has to land on the burst and not on 90 % of the film.
            val samples = ShortArray(22_050 * 6)
            for (i in samples.indices) samples[i] = 200
            for (i in 22_050 * 2 until 22_050 * 3) samples[i] = 12_000
            val narration = File(directory, "narration.pcm")
            narration.writeBytes(samples.toLittleEndian())
            val peakUs = WolfAudioMixer.findNarrationPeakUs(narration, 6_000_000L)
            assertTrue("الذروة لازم تكون جوّه الثانية الصاخبة، طلعت ${peakUs / 1000} مللي",
                peakUs >= 2_000_000L && peakUs < 3_000_000L)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun theSilenceOpensAfterThePeakAndStaysInsideTheSpecBand() {
        val peakUs = 20_000_000L
        val filmUs = 90_000_000L
        val start = WolfAudioMixer.silenceStartUs(peakUs, filmUs)
        val end = WolfAudioMixer.silenceEndUs(peakUs, filmUs)
        val offsetUs = start - peakUs
        val lengthUs = end - start
        // R-10.13 item 9: after the peak, 0.3-1.2 s long; Mostafa, 25/12: 1.2-2.0 s after it.
        assertTrue("الإزاحة بعد الذروة لازم تكون ١٫٢–٢٫٠ ث، طلعت ${offsetUs / 1000} مللي",
            offsetUs in 1_200_000L..2_000_000L)
        assertTrue("مدة الصمت لازم تكون ٠٫٣–١٫٢ ث، طلعت ${lengthUs / 1000} مللي",
            lengthUs in 300_000L..1_200_000L)
    }

    @Test
    fun aPeakAtTheEndOfTheFilmStillLeavesTheSilenceInsideTheFilm() {
        val filmUs = 10_000_000L
        val start = WolfAudioMixer.silenceStartUs(filmUs, filmUs)
        val end = WolfAudioMixer.silenceEndUs(filmUs, filmUs)
        assertTrue(start <= filmUs)
        assertTrue(end <= filmUs)
        assertTrue(end > start)
    }

    private fun ShortArray.toLittleEndian(): ByteArray {
        val bytes = ByteArray(size * 2)
        forEachIndexed { index, value ->
            bytes[index * 2] = (value.toInt() and 0xff).toByte()
            bytes[index * 2 + 1] = ((value.toInt() shr 8) and 0xff).toByte()
        }
        return bytes
    }

    /** Writes a mono 16-bit PCM WAV: loud everywhere except a silent stretch between [gapFrom] and [gapTo]. */
    private fun wavWithGap(totalMs: Int, gapFromMs: Int, gapToMs: Int): File {
        val sampleRate = 22_050
        val samples = totalMs * sampleRate / 1000
        val data = ByteArray(samples * 2)
        for (i in 0 until samples) {
            val ms = i * 1000 / sampleRate
            val value = if (ms in gapFromMs until gapToMs) 0 else (6000 * kotlin.math.sin(i * 0.35)).toInt()
            data[i * 2] = value.toByte()
            data[i * 2 + 1] = (value shr 8).toByte()
        }
        val out = java.io.ByteArrayOutputStream()
        fun ascii(v: String) = out.write(v.toByteArray(Charsets.US_ASCII))
        fun int(v: Int) = out.write(java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        fun short(v: Int) = out.write(java.nio.ByteBuffer.allocate(2).order(java.nio.ByteOrder.LITTLE_ENDIAN).putShort(v.toShort()).array())
        ascii("RIFF"); int(36 + data.size); ascii("WAVE"); ascii("fmt "); int(16)
        short(1); short(1); int(sampleRate); int(sampleRate * 2); short(2); short(16)
        ascii("data"); int(data.size); out.write(data)
        val file = File.createTempFile("narration-gap", ".wav")
        file.writeBytes(out.toByteArray())
        return file
    }

    @Test
    fun `the intentional silence sits in a gap between sentences, never on a word`() {
        // 20 s of speech with a real pause between 6.0 s and 7.2 s, and a loud peak near 4 s.
        val narration = wavWithGap(totalMs = 20_000, gapFromMs = 6_000, gapToMs = 7_200)
        val peakUs = 4_000_000L
        val gapUs = WolfAudioMixer.findSilenceGapUs(narration, peakUs, 20_000_000L)
        assertTrue("a real gap must be found", gapUs != null)
        assertTrue(
            "the silence must start inside the gap, not on a word: ${gapUs!! / 1000} ms",
            gapUs in 5_900_000L..7_200_000L
        )
    }

    @Test
    fun `no gap after the peak means no cut in the voice`() {
        // Continuous speech: no window clears the gap threshold.
        val narration = wavWithGap(totalMs = 20_000, gapFromMs = -1, gapToMs = -1)
        val gapUs = WolfAudioMixer.findSilenceGapUs(narration, 4_000_000L, 20_000_000L)
        assertTrue("continuous speech has no gap to sit in", gapUs == null)
    }
}
