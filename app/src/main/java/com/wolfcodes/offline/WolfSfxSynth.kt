package com.wolfcodes.offline

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The procedural sound-effect engine (item 9.10, the effects half).
 *
 * The film carries no music. What it does carry, besides the narrator, is the room: rain on a
 * roof, thunder far off, a heart beating, a door creaking, footsteps on boards, wind through a
 * gap. Those are made here from wave physics rather than downloaded: oscillators, band-passed
 * noise, an ADSR envelope on every layer, and a short reverb, summed into 48 kHz stereo.
 *
 * Everything is a pure function of its inputs and its seed, so a sample is reproducible: the same
 * seed gives the same bytes, which is what makes "listen to it and judge it" a fair test instead
 * of a lottery. No Android type appears here, so the whole engine is tested on the JVM.
 */
internal object WolfSfxSynth {

    /** The sample rate the owner named (48 kHz), and the only rate this engine renders. */
    const val SAMPLE_RATE = 48_000

    /** A single layer of an effect: one source, one filter, one envelope, one gain. */
    data class Layer(
        val source: Source,
        val gain: Double,
        val attack: Double,
        val decay: Double,
        val sustain: Double,
        val release: Double,
        val bandLowHz: Double = 0.0,
        val bandHighHz: Double = 0.0,
        val resonance: Double = 0.9,
        val pan: Double = 0.0
    )

    /** What a layer is made of. */
    sealed interface Source {
        /** White noise through the layer's band-pass: rain, wind, thunder's body. */
        data class Noise(val seed: Long) : Source

        /** A tone at [hz], optionally sliding to [toHz] over the effect, for creaks and pulses. */
        data class Tone(val hz: Double, val toHz: Double = hz, val shape: Shape = Shape.SINE) : Source

        /** A short burst repeated every [periodSeconds]: footsteps, a heartbeat. */
        data class Pulse(
            val hz: Double,
            val periodSeconds: Double,
            val lengthSeconds: Double,
            val shape: Shape = Shape.SINE
        ) : Source
    }

    enum class Shape { SINE, SAW, SQUARE }

    /** One effect: its layers, its length, and how much of the reverb it takes. */
    data class Recipe(
        val name: String,
        val seconds: Double,
        val layers: List<Layer>,
        val reverbMix: Double = 0.12
    )

    /**
     * Renders [recipe] to interleaved stereo floats at [SAMPLE_RATE].
     *
     * The result is peak-normalised to [peak] and never exceeds it, so a layer balance cannot
     * clip the film's mix; the shape of the effect is carried by the layers, not by the level.
     */
    fun render(recipe: Recipe, peak: Double = 0.7): FloatArray {
        val frames = (recipe.seconds * SAMPLE_RATE).toInt().coerceAtLeast(1)
        val dry = DoubleArray(frames * 2)
        recipe.layers.forEachIndexed { index, layer ->
            renderLayer(layer, frames, seedOffset = index.toLong() * 7919L, into = dry)
        }
        val wet = if (recipe.reverbMix > 0.0) reverb(dry, frames) else dry
        val mixed = DoubleArray(frames * 2) { index ->
            dry[index] * (1.0 - recipe.reverbMix) + wet[index] * recipe.reverbMix
        }
        normalise(mixed, peak)
        return FloatArray(mixed.size) { mixed[it].toFloat() }
    }

    private fun renderLayer(layer: Layer, frames: Int, seedOffset: Long, into: DoubleArray) {
        val seconds = frames.toDouble() / SAMPLE_RATE
        val envelope = envelope(layer, frames)
        when (val source = layer.source) {
            is Source.Noise -> {
                val random = XorShift(seed(seconds, seedOffset))
                val left = Biquad.bandPass(layer.bandLowHz, layer.bandHighHz, layer.resonance)
                val right = Biquad.bandPass(layer.bandLowHz, layer.bandHighHz, layer.resonance)
                // Two independent noise streams: a mono noise panned is a point source, and the
                // room these effects describe is wider than that.
                val rightRandom = XorShift(seed(seconds, seedOffset) xor 0x5DEECE66DL)
                for (frame in 0 until frames) {
                    val gain = layer.gain * envelope[frame]
                    val l = left.process(random.next()) * gain
                    val r = right.process(rightRandom.next()) * gain
                    val (gl, gr) = panGains(layer.pan)
                    into[frame * 2] += l * gl
                    into[frame * 2 + 1] += r * gr
                }
            }
            is Source.Tone -> {
                var phase = 0.0
                val start = source.hz
                val end = source.toHz
                for (frame in 0 until frames) {
                    val t = frame.toDouble() / frames
                    val hz = start + (end - start) * t
                    phase += 2.0 * PI * hz / SAMPLE_RATE
                    val value = shape(source.shape, phase) * layer.gain * envelope[frame]
                    val (gl, gr) = panGains(layer.pan)
                    into[frame * 2] += value * gl
                    into[frame * 2 + 1] += value * gr
                }
            }
            is Source.Pulse -> {
                var phase = 0.0
                var elapsed = 0.0
                val period = source.periodSeconds.coerceAtLeast(1e-3)
                val length = source.lengthSeconds.coerceAtLeast(1e-3)
                for (frame in 0 until frames) {
                    val t = frame.toDouble() / SAMPLE_RATE
                    val within = t % period
                    var value = 0.0
                    if (within < length) {
                        phase += 2.0 * PI * source.hz / SAMPLE_RATE
                        // A struck body, not a gated tone: the burst decays inside its own length.
                        val decay = exp(-within / (length * 0.35))
                        value = shape(source.shape, phase) * decay
                    }
                    elapsed += 1.0 / SAMPLE_RATE
                    val gain = layer.gain * envelope[frame]
                    val (gl, gr) = panGains(layer.pan)
                    into[frame * 2] += value * gain * gl
                    into[frame * 2 + 1] += value * gain * gr
                }
            }
        }
    }

    private fun envelope(layer: Layer, frames: Int): DoubleArray {
        val out = DoubleArray(frames)
        val attack = (layer.attack * SAMPLE_RATE).toInt().coerceAtLeast(1)
        val decay = (layer.decay * SAMPLE_RATE).toInt().coerceAtLeast(1)
        val release = (layer.release * SAMPLE_RATE).toInt().coerceAtLeast(1)
        val sustainLevel = layer.sustain.coerceIn(0.0, 1.0)
        val sustainStart = attack + decay
        val releaseStart = (frames - release).coerceAtLeast(sustainStart)
        for (frame in 0 until frames) {
            out[frame] = when {
                frame < attack -> frame.toDouble() / attack
                frame < sustainStart -> 1.0 - (1.0 - sustainLevel) * (frame - attack).toDouble() / decay
                frame < releaseStart -> sustainLevel
                else -> sustainLevel * (1.0 - (frame - releaseStart).toDouble() / release).coerceIn(0.0, 1.0)
            }
        }
        return out
    }

    /** A short Schroeder reverb: four combs and two all-passes, mono-in, stereo-out. */
    private fun reverb(dry: DoubleArray, frames: Int): DoubleArray {
        val combDelays = intArrayOf(1557, 1617, 1491, 1422)
        val allPassDelays = intArrayOf(225, 556)
        val combs = combDelays.map { delay -> DoubleArray(delay) { 0.0 } }
        val combIndex = IntArray(combDelays.size)
        val allPasses = allPassDelays.map { delay -> DoubleArray(delay) { 0.0 } }
        val allPassIndex = IntArray(allPassDelays.size)
        val out = DoubleArray(frames * 2)
        val feedback = 0.72
        val damping = 0.35
        for (frame in 0 until frames) {
            val mono = (dry[frame * 2] + dry[frame * 2 + 1]) * 0.5
            var sum = 0.0
            for (index in combDelays.indices) {
                val buffer = combs[index]
                val read = buffer[combIndex[index]]
                buffer[combIndex[index]] = mono + read * feedback
                combIndex[index] = (combIndex[index] + 1) % buffer.size
                sum += read * (1.0 - damping)
            }
            var value = sum / combDelays.size
            for (index in allPassDelays.indices) {
                val buffer = allPasses[index]
                val read = buffer[allPassIndex[index]]
                buffer[allPassIndex[index]] = value + read * 0.5
                allPassIndex[index] = (allPassIndex[index] + 1) % buffer.size
                value = read - value * 0.5
            }
            out[frame * 2] = value
            out[frame * 2 + 1] = value * 0.94
        }
        return out
    }

    private fun normalise(samples: DoubleArray, peak: Double) {
        var highest = 0.0
        for (value in samples) highest = maxOf(highest, abs(value))
        if (highest <= 1e-9) return
        val scale = peak / highest
        for (index in samples.indices) samples[index] *= scale
    }

    /** Equal-power pan: a layer at the centre is as loud as the same layer hard to one side. */
    private fun panGains(pan: Double): Pair<Double, Double> {
        val clamped = pan.coerceIn(-1.0, 1.0)
        val angle = (clamped + 1.0) * PI / 4.0
        return kotlin.math.cos(angle) to sin(angle)
    }

    private fun shape(shape: Shape, phase: Double): Double {
        val wrapped = phase % (2.0 * PI)
        return when (shape) {
            Shape.SINE -> sin(wrapped)
            Shape.SAW -> 2.0 * (wrapped / (2.0 * PI)) - 1.0
            Shape.SQUARE -> if (wrapped < PI) 1.0 else -1.0
        }
    }

    private fun seed(seconds: Double, offset: Long): Long =
        (seconds * 1_000_003.0).toLong() xor (offset * 2_654_435_761L)

    /** A deterministic xorshift generator: the same seed always gives the same noise. */
    private class XorShift(seed: Long) {
        private var state = if (seed == 0L) 0x9E3779B97F4A7C15uL.toLong() else seed
        fun next(): Double {
            var x = state
            x = x xor (x shl 13)
            x = x xor (x ushr 7)
            x = x xor (x shl 17)
            state = x
            return ((x ushr 11).toDouble() / (1L shl 53).toDouble()) * 2.0 - 1.0
        }
    }

    /**
     * A two-pole band-pass (RBJ biquad) per channel.
     *
     * The band is what makes noise into a material: full-band noise is a hiss, and the same noise
     * between 200 Hz and 2 kHz is rain on a roof.
     */
    private class Biquad(
        private val b0: Double,
        private val b1: Double,
        private val b2: Double,
        private val a1: Double,
        private val a2: Double
    ) {
        private var x1 = 0.0
        private var x2 = 0.0
        private var y1 = 0.0
        private var y2 = 0.0

        fun process(input: Double): Double {
            val output = b0 * input + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1
            x1 = input
            y2 = y1
            y1 = output
            return output
        }

        companion object {
            fun bandPass(lowHz: Double, highHz: Double, q: Double): Biquad {
                if (lowHz <= 0.0 && highHz <= 0.0) return Biquad(1.0, 0.0, 0.0, 0.0, 0.0)
                val low = lowHz.coerceAtLeast(10.0)
                val high = if (highHz <= low) low * 4.0 else highHz
                val centre = sqrt(low * high)
                val omega = 2.0 * PI * centre / SAMPLE_RATE
                val alpha = sin(omega) / (2.0 * q.coerceIn(0.3, 8.0))
                val cosOmega = kotlin.math.cos(omega)
                val a0 = 1.0 + alpha
                return Biquad(
                    b0 = alpha / a0,
                    b1 = 0.0,
                    b2 = -alpha / a0,
                    a1 = (-2.0 * cosOmega) / a0,
                    a2 = (1.0 - alpha) / a0
                )
            }
        }
    }
}
