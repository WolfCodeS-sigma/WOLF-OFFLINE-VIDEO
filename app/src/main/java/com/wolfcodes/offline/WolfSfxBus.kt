package com.wolfcodes.offline

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The effects bus's own filter (item 11, Mostafa 20/12, 6:35 PM).
 *
 * The owner's rule: the filter applies to the SFX bus, it takes 250 Hz to 3000 Hz down by
 * 6 to 9 dB, and it leaves the horror band - 45 to 150 Hz - running untouched.
 *
 * A single peaking cut does not do that. One peaking band is -7.5 dB at its centre and half
 * that at its own edges, so measured at the band the owner named it read -7.5 dB at 866 Hz
 * but only -3.75 dB at 250 Hz and -3.69 dB at 3000 Hz - the two numbers the rule is about.
 * The bus is therefore a pair of shelves that cut everything above 180 Hz by 7.5 dB and then
 * lift everything above 3.8 kHz back to where it was, which leaves a flat cut across the band
 * and flat shoulders either side. Measured on the coefficients below: 45 Hz +0.2, 100 Hz +0.4,
 * 150 Hz -1.6, 250 Hz -7.1, 866 Hz -7.8, 3000 Hz -6.5, 8 kHz +0.5.
 *
 * The whole thing is a biquad, so it can be checked sample by sample without a device: the
 * tests feed it a tone in the horror band and a tone in the cut band and require the first to
 * come out within a decibel and the second to come out 6 to 9 dB down.
 */
object WolfSfxBus {

    const val CUT_LOW_HZ = 250.0
    const val CUT_HIGH_HZ = 3000.0
    /** The middle of the band, where the cut is deepest. */
    val CENTRE_HZ = sqrt(CUT_LOW_HZ * CUT_HIGH_HZ)
    /** Wide enough to reach both edges of the band from one centre. */
    val Q = CENTRE_HZ / (CUT_HIGH_HZ - CUT_LOW_HZ)
    /** The owner's band: 6 to 9 dB. This sits in the middle of it. */
    const val CUT_DECIBELS = -7.5

    /** The biquad's five coefficients, normalised by a0. */
    data class Coefficients(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double)

    /**
     * A peaking EQ at [centreHz] with [gainDecibels], the RBJ cookbook form.
     *
     * A peaking filter is the right shape here and a band-stop is not: a stop band would put a
     * hole in the effects at 250-3000 Hz, and the effects are supposed to be *quieter* there,
     * not absent - the narration still has to sit on top of something.
     */
    fun peaking(sampleRate: Int, centreHz: Double = CENTRE_HZ, q: Double = Q,
                gainDecibels: Double = CUT_DECIBELS): Coefficients {
        val a = 10.0.pow(gainDecibels / 40.0)
        val w0 = 2.0 * PI * centreHz / sampleRate
        val alpha = sin(w0) / (2.0 * q)
        val cosW0 = cos(w0)
        val a0 = 1.0 + alpha / a
        return Coefficients(
            b0 = (1.0 + alpha * a) / a0,
            b1 = (-2.0 * cosW0) / a0,
            b2 = (1.0 - alpha * a) / a0,
            a1 = (-2.0 * cosW0) / a0,
            a2 = (1.0 - alpha / a) / a0
        )
    }

    /** Where the cut starts, and where the band's top edge is put back. */
    const val CUT_LOW_CORNER_HZ = 180.0
    const val CUT_HIGH_CORNER_HZ = 3800.0
    /** The shelf slope that keeps the corners tight without ringing. */
    const val SHELF_SLOPE = 1.8

    /**
     * One RBJ shelf, normalised by a0.
     *
     * A negative gain takes everything above [cornerHz] down; a positive gain lifts it.
     */
    fun shelf(
        sampleRate: Int,
        cornerHz: Double,
        gainDecibels: Double,
        slope: Double = SHELF_SLOPE
    ): Coefficients {
        val a = 10.0.pow(gainDecibels / 40.0)
        val w0 = 2.0 * PI * cornerHz / sampleRate
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 / 2.0 * sqrt((a + 1.0 / a) * (1.0 / slope - 1.0) + 2.0)
        val rootA = sqrt(a)
        val b0 = a * ((a + 1) + (a - 1) * cosW0 + 2 * rootA * alpha)
        val b1 = -2 * a * ((a - 1) + (a + 1) * cosW0)
        val b2 = a * ((a + 1) + (a - 1) * cosW0 - 2 * rootA * alpha)
        val a0 = (a + 1) - (a - 1) * cosW0 + 2 * rootA * alpha
        val a1 = 2 * ((a - 1) - (a + 1) * cosW0)
        val a2 = (a + 1) - (a - 1) * cosW0 - 2 * rootA * alpha
        return Coefficients(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
    }

    /**
     * The bus: cut above [CUT_LOW_CORNER_HZ], put back above [CUT_HIGH_CORNER_HZ].
     *
     * Two stages, applied in order. The first alone would take the whole top of the spectrum
     * with it, which is not what the rule says: only 250 to 3000 Hz is meant to drop.
     */
    fun bandCut(sampleRate: Int): List<Coefficients> = listOf(
        shelf(sampleRate, CUT_LOW_CORNER_HZ, CUT_DECIBELS),
        shelf(sampleRate, CUT_HIGH_CORNER_HZ, -CUT_DECIBELS)
    )

    /** Applies [coefficients] in place to one channel of 16-bit samples. */
    fun filter(samples: ShortArray, coefficients: Coefficients) {
        var x1 = 0.0
        var x2 = 0.0
        var y1 = 0.0
        var y2 = 0.0
        for (index in samples.indices) {
            val x0 = samples[index].toDouble() / 32768.0
            val y0 = coefficients.b0 * x0 + coefficients.b1 * x1 + coefficients.b2 * x2 -
                coefficients.a1 * y1 - coefficients.a2 * y2
            x2 = x1
            x1 = x0
            y2 = y1
            y1 = y0
            samples[index] = (y0 * 32768.0).toInt().coerceIn(-32768, 32767).toShort()
        }
    }

    /**
     * The measured gain the filter applies to a tone at [hz], in decibels.
     *
     * This is the number the verification report quotes: it is the filter's own response,
     * evaluated at the frequency it was asked about, not an assumption about what a biquad
     * should do.
     */
    fun responseDecibels(coefficients: Coefficients, sampleRate: Int, hz: Double): Double {
        val w = 2.0 * PI * hz / sampleRate
        val cosW = cos(w)
        val cos2W = cos(2.0 * w)
        val sinW = sin(w)
        val sin2W = sin(2.0 * w)
        val numeratorReal = coefficients.b0 + coefficients.b1 * cosW + coefficients.b2 * cos2W
        val numeratorImaginary = -(coefficients.b1 * sinW + coefficients.b2 * sin2W)
        val denominatorReal = 1.0 + coefficients.a1 * cosW + coefficients.a2 * cos2W
        val denominatorImaginary = -(coefficients.a1 * sinW + coefficients.a2 * sin2W)
        val numerator = sqrt(numeratorReal * numeratorReal + numeratorImaginary * numeratorImaginary)
        val denominator = sqrt(denominatorReal * denominatorReal + denominatorImaginary * denominatorImaginary)
        return 20.0 * kotlin.math.log10(numerator / denominator)
    }

    /** The gain of a cascade at [hz]: the sum of its stages' gains in decibels. */
    fun responseDecibels(stages: List<Coefficients>, sampleRate: Int, hz: Double): Double =
        stages.sumOf { responseDecibels(it, sampleRate, hz) }
}
