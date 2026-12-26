package com.wolfcodes.offline

import java.io.File
import java.io.OutputStream

/**
 * The film's six sound effects, and the WAV they are written to (item 9.10).
 *
 * Every recipe here is a physical description rather than a preset: rain is broadband noise
 * band-passed high with a slow swell; thunder is the same noise taken low with a long decay and a
 * crack on top; a heartbeat is two low pulses a beat apart; a door creak is a narrow band swept
 * slowly upward with a resonant peak; footsteps are short low bursts on a walking period; wind is
 * low noise with a slow amplitude wander.
 *
 * None of them is musical: no recipe has a melody, a chord, a scale or a tempo grid, which is what
 * the "no music" constant means. The contract test checks that the effects stay inside it.
 */
internal object WolfSfxLibrary {

    val RAIN = WolfSfxSynth.Recipe(
        name = "rain",
        seconds = 6.0,
        layers = listOf(
            // The body of the rain: high noise with a slow swell, wide.
            WolfSfxSynth.Layer(
                source = WolfSfxSynth.Source.Noise(seed = 11L),
                gain = 0.55, attack = 0.6, decay = 1.2, sustain = 0.85, release = 1.4,
                bandLowHz = 900.0, bandHighHz = 6_000.0, resonance = 0.7, pan = -0.15
            ),
            WolfSfxSynth.Layer(
                source = WolfSfxSynth.Source.Noise(seed = 12L),
                gain = 0.45, attack = 0.8, decay = 1.0, sustain = 0.9, release = 1.2,
                bandLowHz = 1_200.0, bandHighHz = 7_500.0, resonance = 0.7, pan = 0.2
            ),
            // The drops on a hard surface: a narrower, brighter layer.
            WolfSfxSynth.Layer(
                source = WolfSfxSynth.Source.Noise(seed = 13L),
                gain = 0.22, attack = 0.3, decay = 0.6, sustain = 0.7, release = 0.9,
                bandLowHz = 3_000.0, bandHighHz = 9_000.0, resonance = 1.4, pan = 0.0
            )
        ),
        reverbMix = 0.10
    )

    val THUNDER = WolfSfxSynth.Recipe(
        name = "thunder",
        seconds = 7.0,
        layers = listOf(
            // The crack: a short, bright burst at the front.
            WolfSfxSynth.Layer(
                source = WolfSfxSynth.Source.Noise(seed = 21L),
                gain = 0.7, attack = 0.005, decay = 0.35, sustain = 0.15, release = 0.6,
                bandLowHz = 700.0, bandHighHz = 8_000.0, resonance = 0.9, pan = 0.0
            ),
            // The body: low noise rolling away for seconds.
            WolfSfxSynth.Layer(
                source = WolfSfxSynth.Source.Noise(seed = 22L),
                gain = 0.95, attack = 0.25, decay = 2.4, sustain = 0.35, release = 3.0,
                bandLowHz = 40.0, bandHighHz = 420.0, resonance = 0.8, pan = -0.1
            ),
            WolfSfxSynth.Layer(
                source = WolfSfxSynth.Source.Noise(seed = 23L),
                gain = 0.35, attack = 0.8, decay = 2.0, sustain = 0.25, release = 2.5,
                bandLowHz = 60.0, bandHighHz = 700.0, resonance = 0.8, pan = 0.25
            )
        ),
        reverbMix = 0.22
    )

    val HEARTBEAT = WolfSfxSynth.Recipe(
        name = "heartbeat",
        seconds = 6.0,
        layers = listOf(
            // Lub: the first, heavier beat.
            WolfSfxSynth.Layer(
                source = WolfSfxSynth.Source.Pulse(hz = 52.0, periodSeconds = 0.86, lengthSeconds = 0.16),
                gain = 1.0, attack = 0.004, decay = 0.25, sustain = 0.5, release = 0.3,
                bandLowHz = 30.0, bandHighHz = 160.0, resonance = 1.2, pan = 0.0
            ),
            // Dub: the second, lighter one, a beat later and quieter.
            WolfSfxSynth.Layer(
                source = WolfSfxSynth.Source.Pulse(hz = 68.0, periodSeconds = 0.86, lengthSeconds = 0.12),
                gain = 0.6, attack = 0.004, decay = 0.2, sustain = 0.4, release = 0.25,
                bandLowHz = 40.0, bandHighHz = 220.0, resonance = 1.2, pan = 0.0
            )
        ),
        reverbMix = 0.06
    )

    val DOOR_CREAK = WolfSfxSynth.Recipe(
        name = "door-creak",
        seconds = 4.0,
        layers = listOf(
            // The hinge: a narrow, high, slowly rising tone with a rough edge.
            WolfSfxSynth.Layer(
                source = WolfSfxSynth.Source.Tone(hz = 420.0, toHz = 900.0, shape = WolfSfxSynth.Shape.SAW),
                gain = 0.5, attack = 0.15, decay = 0.5, sustain = 0.8, release = 0.8,
                bandLowHz = 300.0, bandHighHz = 1_600.0, resonance = 3.0, pan = 0.1
            ),
            WolfSfxSynth.Layer(
                source = WolfSfxSynth.Source.Tone(hz = 610.0, toHz = 1_240.0, shape = WolfSfxSynth.Shape.SINE),
                gain = 0.3, attack = 0.3, decay = 0.6, sustain = 0.7, release = 0.9,
                bandLowHz = 400.0, bandHighHz = 2_400.0, resonance = 3.0, pan = -0.2
            ),
            // The wood under the hinge.
            WolfSfxSynth.Layer(
                source = WolfSfxSynth.Source.Noise(seed = 31L),
                gain = 0.18, attack = 0.4, decay = 0.8, sustain = 0.6, release = 0.8,
                bandLowHz = 200.0, bandHighHz = 900.0, resonance = 1.0, pan = 0.0
            )
        ),
        reverbMix = 0.16
    )

    val FOOTSTEPS = WolfSfxSynth.Recipe(
        name = "footsteps",
        seconds = 6.0,
        layers = listOf(
            // A heel on boards: a short low thump every half second.
            WolfSfxSynth.Layer(
                source = WolfSfxSynth.Source.Pulse(hz = 90.0, periodSeconds = 0.52, lengthSeconds = 0.09),
                gain = 0.9, attack = 0.002, decay = 0.12, sustain = 0.3, release = 0.2,
                bandLowHz = 40.0, bandHighHz = 400.0, resonance = 1.0, pan = 0.0
            ),
            // The board answering under the heel.
            WolfSfxSynth.Layer(
                source = WolfSfxSynth.Source.Pulse(hz = 240.0, periodSeconds = 0.52, lengthSeconds = 0.05),
                gain = 0.3, attack = 0.002, decay = 0.08, sustain = 0.2, release = 0.15,
                bandLowHz = 150.0, bandHighHz = 1_200.0, resonance = 1.4, pan = 0.05
            )
        ),
        reverbMix = 0.12
    )

    val WIND = WolfSfxSynth.Recipe(
        name = "wind",
        seconds = 8.0,
        layers = listOf(
            // A draught through a gap: low noise with a slow wander.
            WolfSfxSynth.Layer(
                source = WolfSfxSynth.Source.Noise(seed = 41L),
                gain = 0.8, attack = 1.6, decay = 2.0, sustain = 0.75, release = 2.4,
                bandLowHz = 120.0, bandHighHz = 900.0, resonance = 0.6, pan = -0.25
            ),
            WolfSfxSynth.Layer(
                source = WolfSfxSynth.Source.Noise(seed = 42L),
                gain = 0.5, attack = 2.2, decay = 1.8, sustain = 0.7, release = 2.8,
                bandLowHz = 300.0, bandHighHz = 1_400.0, resonance = 0.6, pan = 0.3
            ),
            // The whistle at the gap itself.
            WolfSfxSynth.Layer(
                source = WolfSfxSynth.Source.Tone(hz = 340.0, toHz = 300.0, shape = WolfSfxSynth.Shape.SINE),
                gain = 0.10, attack = 2.0, decay = 2.0, sustain = 0.6, release = 2.0,
                bandLowHz = 250.0, bandHighHz = 600.0, resonance = 2.0, pan = 0.0
            )
        ),
        reverbMix = 0.14
    )


    /**
     * The typewriter under a revealed line (R-10.22): a short, dry click per keystroke.
     *
     * Two layers, both noise: a bright narrow one for the key's own snap, and a duller, quieter
     * one under it for the paper. Under a fifth of a second, so a line revealed word by word
     * reads as keys and not as a rattle.
     */
    val TYPEWRITER = WolfSfxSynth.Recipe(
        name = "typewriter",
        seconds = 0.16,
        layers = listOf(
            WolfSfxSynth.Layer(
                source = WolfSfxSynth.Source.Noise(seed = 71L),
                gain = 0.62, attack = 0.001, decay = 0.018, sustain = 0.02, release = 0.02,
                bandLowHz = 1_800.0, bandHighHz = 7_500.0, resonance = 0.85, pan = 0.05
            ),
            WolfSfxSynth.Layer(
                source = WolfSfxSynth.Source.Noise(seed = 72L),
                gain = 0.30, attack = 0.002, decay = 0.040, sustain = 0.0, release = 0.03,
                bandLowHz = 400.0, bandHighHz = 1_400.0, resonance = 0.7, pan = -0.05
            )
        ),
        reverbMix = 0.06
    )

    /** The whoosh as a line leaves (R-10.22): band-limited noise with a soft swell and tail. */
    val WHOOSH = WolfSfxSynth.Recipe(
        name = "whoosh",
        seconds = 0.55,
        layers = listOf(
            WolfSfxSynth.Layer(
                source = WolfSfxSynth.Source.Noise(seed = 81L),
                gain = 0.55, attack = 0.16, decay = 0.18, sustain = 0.35, release = 0.30,
                bandLowHz = 600.0, bandHighHz = 4_200.0, resonance = 0.6, pan = -0.25
            ),
            WolfSfxSynth.Layer(
                source = WolfSfxSynth.Source.Noise(seed = 82L),
                gain = 0.32, attack = 0.10, decay = 0.22, sustain = 0.30, release = 0.34,
                bandLowHz = 2_400.0, bandHighHz = 8_000.0, resonance = 0.6, pan = 0.25
            )
        ),
        reverbMix = 0.18
    )

    /** Every effect the film may reach, by its own name. */
    val ALL: List<WolfSfxSynth.Recipe> =
        listOf(RAIN, THUNDER, HEARTBEAT, DOOR_CREAK, FOOTSTEPS, WIND, TYPEWRITER, WHOOSH)

    fun byName(name: String): WolfSfxSynth.Recipe? = ALL.firstOrNull { it.name == name }

    /**
     * Writes interleaved stereo floats as a 16-bit PCM WAV at [WolfSfxSynth.SAMPLE_RATE].
     *
     * A WAV rather than an encoded file on purpose: the samples are what gets judged, and an
     * encoder's own colouring would be judged instead.
     */
    fun writeWav(file: File, samples: FloatArray, sampleRate: Int = WolfSfxSynth.SAMPLE_RATE) {
        val channels = 2
        val bitsPerSample = 16
        val dataBytes = samples.size * bitsPerSample / 8
        val byteRate = sampleRate * channels * bitsPerSample / 8
        file.parentFile?.mkdirs()
        file.outputStream().buffered().use { out ->
            out.write("RIFF".toByteArray(Charsets.US_ASCII))
            out.writeLe32(36 + dataBytes)
            out.write("WAVE".toByteArray(Charsets.US_ASCII))
            out.write("fmt ".toByteArray(Charsets.US_ASCII))
            out.writeLe32(16)
            out.writeLe16(1) // PCM
            out.writeLe16(channels)
            out.writeLe32(sampleRate)
            out.writeLe32(byteRate)
            out.writeLe16(channels * bitsPerSample / 8)
            out.writeLe16(bitsPerSample)
            out.write("data".toByteArray(Charsets.US_ASCII))
            out.writeLe32(dataBytes)
            for (sample in samples) {
                val value = (sample.coerceIn(-1f, 1f) * 32_767f).toInt()
                out.writeLe16(value and 0xFFFF)
            }
        }
    }

    private fun OutputStream.writeLe32(value: Int) {
        write(value and 0xFF)
        write((value shr 8) and 0xFF)
        write((value shr 16) and 0xFF)
        write((value shr 24) and 0xFF)
    }

    private fun OutputStream.writeLe16(value: Int) {
        write(value and 0xFF)
        write((value shr 8) and 0xFF)
    }
}
