package com.wolfcodes.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

/**
 * The sound-effect engine's contract (item 9.10), and the samples the owner listens to.
 *
 * The numbers here are the ones that decide whether an effect can go in the film at all: the
 * right rate and length, a level that neither clips nor disappears, a stereo image, and a
 * deterministic render so two runs of the same effect are the same audio. The samples are written
 * to `app/build/sfx-samples/` as real WAVs so they can be listened to before anything claims they
 * are good.
 */
class WolfSfxSynthTest {

    private val samplesDir = File("build/sfx-samples")

    @Test
    fun everyEffectRendersAt48kStereoWithItsOwnLength() {
        WolfSfxLibrary.ALL.forEach { recipe ->
            val samples = WolfSfxSynth.render(recipe)
            val frames = samples.size / 2
            assertEquals(
                "${recipe.name}: length",
                (recipe.seconds * WolfSfxSynth.SAMPLE_RATE).toInt(),
                frames
            )
        }
    }

    @Test
    fun everyEffectIsAudibleAndNeverClips() {
        WolfSfxLibrary.ALL.forEach { recipe ->
            val samples = WolfSfxSynth.render(recipe)
            var peak = 0.0
            var energy = 0.0
            for (value in samples) {
                peak = maxOf(peak, abs(value.toDouble()))
                energy += value.toDouble() * value.toDouble()
            }
            val rms = Math.sqrt(energy / samples.size)
            assertTrue("${recipe.name}: peak $peak must stay under the normalised ceiling", peak <= 0.7001)
            assertTrue("${recipe.name}: rms $rms must be audible", rms > 0.01)
        }
    }

    @Test
    fun theSameSeedRendersTheSameAudio() {
        val first = WolfSfxSynth.render(WolfSfxLibrary.RAIN)
        val second = WolfSfxSynth.render(WolfSfxLibrary.RAIN)
        assertEquals(first.size, second.size)
        assertTrue("a procedural effect must be reproducible", first.contentEquals(second))
    }

    @Test
    fun theImageIsStereoAndCentred() {
        WolfSfxLibrary.ALL.forEach { recipe ->
            val samples = WolfSfxSynth.render(recipe)
            var difference = 0.0
            var leftEnergy = 0.0
            var rightEnergy = 0.0
            var frame = 0
            while (frame < samples.size / 2) {
                val left = samples[frame * 2].toDouble()
                val right = samples[frame * 2 + 1].toDouble()
                difference += abs(left - right)
                leftEnergy += left * left
                rightEnergy += right * right
                frame += 1
            }
            assertTrue("${recipe.name}: the channels must not be identical", difference > 0.0)
            val balance = leftEnergy / (rightEnergy.coerceAtLeast(1e-12))
            assertTrue("${recipe.name}: channels must be balanced, was $balance", balance in 0.25..4.0)
        }
    }

    @Test
    fun noEffectCarriesADcOffset() {
        WolfSfxLibrary.ALL.forEach { recipe ->
            val samples = WolfSfxSynth.render(recipe)
            var sum = 0.0
            for (value in samples) sum += value.toDouble()
            val mean = sum / samples.size
            assertTrue("${recipe.name}: mean $mean must sit near zero", abs(mean) < 0.02)
        }
    }

    @Test
    fun theEffectsAreTheOnesTheOwnerNamed() {
        assertEquals(
            // The six ambiences the owner named, then the two the text layer adds (R-10.22).
            listOf("rain", "thunder", "heartbeat", "door-creak", "footsteps", "wind", "typewriter", "whoosh"),
            WolfSfxLibrary.ALL.map { it.name }
        )
        // Every effect belongs to a channel the audio contract allows, and none of them is music.
        assertTrue(WolfAudioContract.ALLOWED_CHANNELS.contains("sound-effect"))
        val audit = WolfAudioContract.audit(WolfSfxLibrary.ALL.map { "sfx/${it.name}.wav" })
        assertTrue("an effect must not be classified as music: ${audit.musicFiles}", audit.musicFiles.isEmpty())
    }

    @Test
    fun writesListenableSamples() {
        samplesDir.mkdirs()
        WolfSfxLibrary.ALL.forEach { recipe ->
            val samples = WolfSfxSynth.render(recipe)
            val file = File(samplesDir, "${recipe.name}.wav")
            WolfSfxLibrary.writeWav(file, samples)
            assertTrue("${recipe.name}: the wav must exist", file.exists())
            // 44-byte RIFF header plus 16-bit stereo samples.
            assertEquals(
                "${recipe.name}: wav size",
                44L + samples.size * 2L,
                file.length()
            )
            assertNotEquals("${recipe.name}: the wav must not be empty", 0L, file.length())
        }
    }
}
