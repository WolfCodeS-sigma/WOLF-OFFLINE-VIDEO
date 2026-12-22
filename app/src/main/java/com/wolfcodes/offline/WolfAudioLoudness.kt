package com.wolfcodes.offline

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Loudness and peak measurement for the film's mix (RM-4).
 *
 * The mix is judged on numbers, not on how it sounds on one pair of headphones: integrated
 * loudness per BS.1770 and true peak per BS.1770-4, so the narration, the room, the effects,
 * the entity's continuous layer and the typing clicks can be checked against each other
 * without a studio.
 *
 * Two honest limits, both deliberate:
 *
 * 1. BS.1770 publishes its K-weighting coefficients at 48 kHz. The film mixes at 22.05 kHz,
 *    so the two filters are re-derived at that rate from their analogue prototypes (a +4 dB
 *    high shelf and a 38 Hz high-pass) with a bilinear transform. The block length, the
 *    overlap, the two gates and the -0.691 dB offset are exactly as the standard writes them.
 * 2. True peak is measured with 4x oversampling by linear interpolation. That is a lower
 *    bound on the real inter-sample peak: it can under-read a peak between two samples, never
 *    over-read one. A mix that passes here is not proven clean, but a mix that fails here is
 *    proven clipped.
 */
object WolfAudioLoudness {

    /** Absolute gate of BS.1770-4, in LUFS. */
    const val ABSOLUTE_GATE_LUFS = -70.0

    /** Relative gate, in LU below the ungated loudness. */
    const val RELATIVE_GATE_LU = -10.0

    /** Block length and overlap of BS.1770-4: 400 ms blocks, 75% overlap. */
    const val BLOCK_SECONDS = 0.4
    const val BLOCK_OVERLAP = 0.75

    /** Oversampling used for the true-peak estimate. */
    const val TRUE_PEAK_OVERSAMPLE = 4

    /** One biquad, direct form 1, as the standard's filters are written. */
    private class Biquad(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double) {
        private var x1 = 0.0
        private var x2 = 0.0
        private var y1 = 0.0
        private var y2 = 0.0

        fun apply(x: Double): Double {
            val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1
            x1 = x
            y2 = y1
            y1 = y
            return y
        }
    }

    /**
     * The K-weighting pre-filter: a +4 dB high shelf above about 1.5 kHz.
     *
     * Re-derived at [sampleRate] with the bilinear transform from the analogue shelf the
     * standard specifies, so the same response is applied at 22.05 kHz as at 48 kHz.
     */
    private fun shelfFilter(sampleRate: Double): Biquad {
        val gainDb = 4.0
        val f0 = 1681.9744509555319
        val q = 0.7071752369554196
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * Math.PI * f0 / sampleRate
        val cosw = kotlin.math.cos(w0)
        val sinw = kotlin.math.sin(w0)
        val alpha = sinw / (2.0 * q)
        val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
        val a0 = (a + 1) - (a - 1) * cosw + twoSqrtAAlpha
        return Biquad(
            b0 = a * ((a + 1) + (a - 1) * cosw + twoSqrtAAlpha) / a0,
            b1 = -2 * a * ((a - 1) + (a + 1) * cosw) / a0,
            b2 = a * ((a + 1) + (a - 1) * cosw - twoSqrtAAlpha) / a0,
            a1 = 2 * ((a - 1) - (a + 1) * cosw) / a0,
            a2 = ((a + 1) - (a - 1) * cosw - twoSqrtAAlpha) / a0
        )
    }

    /** The K-weighting high-pass: the 38 Hz roll-off the standard puts under the shelf. */
    private fun highPassFilter(sampleRate: Double): Biquad {
        val f0 = 38.13547087602444
        val q = 0.5003270373238773
        val w0 = 2.0 * Math.PI * f0 / sampleRate
        val cosw = kotlin.math.cos(w0)
        val sinw = kotlin.math.sin(w0)
        val alpha = sinw / (2.0 * q)
        val a0 = 1 + alpha
        return Biquad(
            b0 = (1 + cosw) / 2 / a0,
            b1 = -(1 + cosw) / a0,
            b2 = (1 + cosw) / 2 / a0,
            a1 = -2 * cosw / a0,
            a2 = (1 - alpha) / a0
        )
    }

    /** K-weights [samples] (already scaled to -1..1) and returns the filtered signal. */
    fun kWeight(samples: DoubleArray, sampleRate: Int): DoubleArray {
        val shelf = shelfFilter(sampleRate.toDouble())
        val highPass = highPassFilter(sampleRate.toDouble())
        val out = DoubleArray(samples.size)
        for (index in samples.indices) {
            out[index] = highPass.apply(shelf.apply(samples[index]))
        }
        return out
    }

    /**
     * Integrated loudness in LUFS, with both gates.
     *
     * Returns [Double.NEGATIVE_INFINITY] for a signal that never opens the absolute gate -
     * silence is silent, and reporting a number for it would be a lie.
     */
    fun integratedLufs(samples: DoubleArray, sampleRate: Int): Double {
        require(sampleRate > 0) { "sample rate must be positive" }
        if (samples.isEmpty()) return Double.NEGATIVE_INFINITY
        val weighted = kWeight(samples, sampleRate)
        val blockSize = (BLOCK_SECONDS * sampleRate).toInt().coerceAtLeast(1)
        if (weighted.size < blockSize) {
            // Shorter than one block: measure the whole signal as one block rather than
            // refusing to answer, and say so by using the same arithmetic.
            val meanSquare = weighted.sumOf { it * it } / weighted.size
            return loudnessOf(meanSquare)
        }
        val hop = (blockSize * (1.0 - BLOCK_OVERLAP)).toInt().coerceAtLeast(1)
        val blockLoudness = ArrayList<Double>()
        var start = 0
        while (start + blockSize <= weighted.size) {
            var sum = 0.0
            for (index in start until start + blockSize) sum += weighted[index] * weighted[index]
            blockLoudness += loudnessOf(sum / blockSize)
            start += hop
        }
        val aboveAbsolute = blockLoudness.filter { it > ABSOLUTE_GATE_LUFS }
        if (aboveAbsolute.isEmpty()) return Double.NEGATIVE_INFINITY
        // The relative gate is measured from the mean of the blocks that passed the absolute
        // gate, exactly as the standard writes it.
        val ungatedMeanPower = aboveAbsolute.sumOf { 10.0.pow((it + 0.691) / 10.0) } / aboveAbsolute.size
        val relativeThreshold = -0.691 + 10.0 * log10(ungatedMeanPower) + RELATIVE_GATE_LU
        val gated = aboveAbsolute.filter { it > relativeThreshold }
        if (gated.isEmpty()) return Double.NEGATIVE_INFINITY
        val meanPower = gated.sumOf { 10.0.pow((it + 0.691) / 10.0) } / gated.size
        return -0.691 + 10.0 * log10(meanPower)
    }

    private fun loudnessOf(meanSquare: Double): Double =
        if (meanSquare <= 0.0) Double.NEGATIVE_INFINITY else -0.691 + 10.0 * log10(meanSquare)

    /**
     * True peak in dBFS, estimated with [TRUE_PEAK_OVERSAMPLE] times oversampling.
     *
     * A lower bound on the real inter-sample peak: it can miss a peak that falls between two
     * samples, it cannot invent one.
     */
    fun truePeakDbfs(samples: DoubleArray): Double {
        if (samples.isEmpty()) return Double.NEGATIVE_INFINITY
        var peak = 0.0
        for (sample in samples) {
            val magnitude = abs(sample)
            if (magnitude > peak) peak = magnitude
        }
        for (index in 0 until samples.size - 1) {
            val a = samples[index]
            val b = samples[index + 1]
            for (step in 1 until TRUE_PEAK_OVERSAMPLE) {
                val t = step.toDouble() / TRUE_PEAK_OVERSAMPLE.toDouble()
                val interpolated = abs(a + (b - a) * t)
                if (interpolated > peak) peak = interpolated
            }
        }
        if (peak <= 0.0) return Double.NEGATIVE_INFINITY
        return 20.0 * log10(peak)
    }

    /**
     * The report a mix is judged by (RM-4): integrated loudness, true peak, and the distance
     * between the narration and every other layer.
     *
     * [layers] are measured on their own, before the mix, so the report says which layer is
     * too loud instead of only that the mix is.
     */
    data class Report(
        val integratedLufs: Double,
        val truePeakDbfs: Double,
        val layerLufs: Map<String, Double>,
        val narrationLufs: Double
    ) {
        /** Every layer's level under the narration, in LU (positive means quieter). */
        val belowNarration: Map<String, Double>
            get() = layerLufs
                .filterKeys { it != NARRATION }
                .mapValues { (_, value) -> narrationLufs - value }

        /** True when no layer is louder than the narration and the peak is under the ceiling. */
        fun passes(peakCeilingDbfs: Double = -1.0): Boolean {
            if (truePeakDbfs > peakCeilingDbfs) return false
            return belowNarration.values.all { it > 0.0 }
        }

        fun describe(): String = buildString {
            append("integrated=")
            append(format(integratedLufs))
            append(" LUFS, true peak=")
            append(format(truePeakDbfs))
            append(" dBFS")
            for ((name, gap) in belowNarration) {
                append(", ")
                append(name)
                append(" is ")
                append(format(gap))
                append(" LU under the narration")
            }
        }

        private fun format(value: Double): String =
            if (value.isInfinite()) "-inf" else String.format(java.util.Locale.ROOT, "%.1f", value)
    }

    const val NARRATION = "narration"

    /** Measures a mix and its layers into one report. */
    fun report(
        mix: DoubleArray,
        sampleRate: Int,
        layers: Map<String, DoubleArray>
    ): Report {
        val layerLufs = layers.mapValues { (_, samples) -> integratedLufs(samples, sampleRate) }
        return Report(
            integratedLufs = integratedLufs(mix, sampleRate),
            truePeakDbfs = truePeakDbfs(mix),
            layerLufs = layerLufs,
            narrationLufs = layerLufs[NARRATION] ?: Double.NEGATIVE_INFINITY
        )
    }
}
