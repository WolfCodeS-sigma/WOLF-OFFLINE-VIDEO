package com.wolfcodes.offline

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Joining the spoken boxes into one narration (R-10.19), checked over real WAV bytes. */
class WolfNarrationTrackTest {

    /** A mono 16-bit WAV at [sampleRate] whose samples are [samples]. */
    private fun wav(samples: IntArray, sampleRate: Int = 22_050, extraChunk: Boolean = false): ByteArray {
        val data = ByteArray(samples.size * 2)
        ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            .put(samples.map { it.toShort() }.toShortArray())
        val fmt = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(1) // PCM
            putShort(1) // mono
            putInt(sampleRate)
            putInt(sampleRate * 2)
            putShort(2)
            putShort(16)
        }.array()
        val out = ByteArrayOutputStream()
        fun ascii(value: String) = out.write(value.toByteArray(Charsets.US_ASCII))
        fun int(value: Int) = out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array())
        ascii("RIFF")
        int(4 + 8 + fmt.size + 8 + data.size + if (extraChunk) 16 else 0)
        ascii("WAVE")
        if (extraChunk) {
            ascii("LIST")
            int(8)
            out.write(ByteArray(8))
        }
        ascii("fmt ")
        int(fmt.size)
        out.write(fmt)
        ascii("data")
        int(data.size)
        out.write(data)
        return out.toByteArray()
    }

    @Test
    fun `two boxes join into one file whose samples are both in order`() {
        val first = wav(intArrayOf(1, 2, 3))
        val second = wav(intArrayOf(4, 5))
        val joined = WolfNarrationTrack.concatWavs(listOf(first, second))
        assertTrue("the join is a RIFF file", String(joined, 0, 4, Charsets.US_ASCII) == "RIFF")
        assertTrue("the join is a WAVE file", String(joined, 8, 4, Charsets.US_ASCII) == "WAVE")
        val samples = ByteBuffer.wrap(joined).order(ByteOrder.LITTLE_ENDIAN)
        val header = 44
        val values = ShortArray(5)
        ByteBuffer.wrap(joined, header, 10).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(values)
        assertArrayEquals(shortArrayOf(1, 2, 3, 4, 5), values)
        assertTrue(samples.capacity() > header)
    }

    @Test
    fun `a chunk before data does not shift the samples`() {
        val withList = wav(intArrayOf(7, 8), extraChunk = true)
        val plain = wav(intArrayOf(9))
        val joined = WolfNarrationTrack.concatWavs(listOf(withList, plain))
        val values = ShortArray(3)
        ByteBuffer.wrap(joined, 44, 6).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(values)
        assertArrayEquals(shortArrayOf(7, 8, 9), values)
    }

    @Test
    fun `different formats are refused instead of resampled by guess`() {
        val at22050 = wav(intArrayOf(1), sampleRate = 22_050)
        val at44100 = wav(intArrayOf(1), sampleRate = 44_100)
        val failure = runCatching { WolfNarrationTrack.concatWavs(listOf(at22050, at44100)) }
        assertTrue("a format mismatch must fail", failure.isFailure)
        assertTrue(
            "the message says why: ${failure.exceptionOrNull()?.message}",
            failure.exceptionOrNull()?.message?.contains("مختلف") == true
        )
    }

    @Test
    fun `a file that is not a WAV is refused`() {
        val failure = runCatching { WolfNarrationTrack.concatWavs(listOf(ByteArray(64))) }
        assertTrue(failure.isFailure)
    }

    @Test
    fun `one box alone is still a valid file`() {
        val joined = WolfNarrationTrack.concatWavs(listOf(wav(intArrayOf(5, 6, 7))))
        assertEquals("RIFF", String(joined, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(joined, 8, 4, Charsets.US_ASCII))
    }
}
