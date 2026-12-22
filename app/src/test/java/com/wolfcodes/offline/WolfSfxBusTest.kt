package com.wolfcodes.offline

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * The effects bus filter, measured on its own coefficients (item 11).
 *
 * The owner's rule is a band: 250 Hz to 3000 Hz down by 6 to 9 dB, and the horror band - 45 to
 * 150 Hz - still running. This measures the shipped cascade at the frequencies the rule names,
 * so the verification report can quote the filter's own response instead of a claim about what
 * a biquad should do.
 */
class WolfSfxBusTest {

    private val sampleRate = 44100

    @Test
    fun theCutBandIsDownBySixToNineDecibels() {
        val bus = WolfSfxBus.bandCut(sampleRate)
        for (hz in listOf(250.0, 400.0, 866.0, 1500.0, 3000.0)) {
            val gain = WolfSfxBus.responseDecibels(bus, sampleRate, hz)
            assertTrue(
                "the bus cuts %.0f Hz by %.2f dB, outside the owner's 6 to 9 dB".format(hz, gain),
                gain <= -6.0 && gain >= -9.0
            )
        }
    }

    @Test
    fun theHorrorBandStillRuns() {
        val bus = WolfSfxBus.bandCut(sampleRate)
        for (hz in listOf(45.0, 80.0, 100.0, 150.0)) {
            val gain = WolfSfxBus.responseDecibels(bus, sampleRate, hz)
            assertTrue(
                "the bus takes %.0f Hz down by %.2f dB, so the horror band is not running".format(hz, gain),
                gain >= -2.5
            )
        }
    }

    @Test
    fun theTopOfTheSpectrumIsPutBack() {
        val bus = WolfSfxBus.bandCut(sampleRate)
        val gain = WolfSfxBus.responseDecibels(bus, sampleRate, 8000.0)
        assertTrue(
            "8 kHz comes out %.2f dB, so the cut was not closed again above the band".format(gain),
            abs(gain) <= 1.5
        )
    }

    @Test
    fun aToneInTheCutBandComesOutQuieterThanOneInTheHorrorBand() {
        // The same measurement on the filter itself rather than on its response function: a
        // tone is pushed through the cascade and its amplitude compared before and after.
        val low = toneGainAt(100.0)
        val middle = toneGainAt(1000.0)
        assertTrue(
            "100 Hz comes out at %.2f dB and 1 kHz at %.2f dB; the bus is not a band cut"
                .format(low, middle),
            low > -2.5 && middle < -6.0 && middle > -9.0
        )
    }

    /** Runs a steady tone through the shipped cascade and returns the gain in decibels. */
    private fun toneGainAt(hz: Double): Double {
        val bus = WolfSfxBus.bandCut(sampleRate)
        val samples = ShortArray(sampleRate) { index ->
            (0.5 * 32767.0 * sin(2.0 * PI * hz * index / sampleRate)).toInt().toShort()
        }
        // The first quarter of the second is the filter settling; the gain is measured on the
        // rest, so the transient cannot pass for the response.
        val measured = samples.copyOfRange(sampleRate / 4, sampleRate)
        var signal = measured.copyOf()
        for (stage in bus) {
            WolfSfxBus.filter(signal, stage)
        }
        val inputPeak = measured.maxOf { abs(it.toInt()) }.toDouble()
        val outputPeak = signal.copyOfRange(sampleRate / 8, signal.size).maxOf { abs(it.toInt()) }.toDouble()
        return 20.0 * kotlin.math.log10(outputPeak / inputPeak)
    }
}
