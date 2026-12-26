package com.wolfcodes.offline

import com.wolfcodes.offline.WolfNarrationVoice.Gender
import com.wolfcodes.offline.WolfNarrationVoice.Speaker
import com.wolfcodes.offline.WolfNarrationVoice.VoiceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Choosing the voice (R-10.19) without a device: the rule is a filter and a sort. */
class WolfNarrationVoiceTest {

    private fun voice(name: String, default: Boolean = false, quality: Int = 300, network: Boolean = false) =
        VoiceInfo(name = name, languageTag = "ar-EG", isDefault = default, quality = quality, requiresNetwork = network)

    @Test
    fun `each speaker asks for its own gender`() {
        assertEquals(Gender.MALE, WolfNarrationVoice.genderFor(Speaker.NARRATOR))
        assertEquals(Gender.FEMALE, WolfNarrationVoice.genderFor(Speaker.WOMAN))
        assertEquals(Gender.ANY, WolfNarrationVoice.genderFor(Speaker.ENTITY))
    }

    @Test
    fun `the best matching voice wins and the choice is named`() {
        val voices = listOf(voice("ar-eg-x-abc"), voice("ar-eg-male-1", quality = 200), voice("ar-eg-male-2", quality = 400))
        val selection = WolfNarrationVoice.select(voices, Gender.MALE)
        assertEquals("ar-eg-male-2", selection.voice?.name)
        assertTrue(selection.identified)
    }

    @Test
    fun `an unnamed voice is reported as unidentified instead of guessed`() {
        val voices = listOf(voice("ar-eg-x-abc", default = true))
        val selection = WolfNarrationVoice.select(voices, Gender.FEMALE)
        assertEquals("ar-eg-x-abc", selection.voice?.name)
        assertFalse(selection.identified)
        assertTrue(selection.reason.contains("غير محدد"))
    }

    @Test
    fun `a voice that needs the network is never chosen`() {
        val voices = listOf(voice("ar-eg-female-1", network = true), voice("ar-eg-x-abc", default = true))
        val selection = WolfNarrationVoice.select(voices, Gender.FEMALE)
        assertEquals("ar-eg-x-abc", selection.voice?.name)
        assertFalse(selection.identified)
    }

    @Test
    fun `no offline voice at all is a reported failure not a silent default`() {
        val selection = WolfNarrationVoice.select(emptyList(), Gender.MALE)
        assertNull(selection.voice)
        assertFalse(selection.identified)
    }

    @Test
    fun `each speaker gets its own shape and the narrator is the reference`() {
        val narrator = WolfNarrationVoice.dspFor(Speaker.NARRATOR)
        assertEquals(1.00f, narrator.pitch, 0.001f)
        assertEquals(0.95f, narrator.rate, 0.001f)
        assertTrue("a man sits at or below the narrator", WolfNarrationVoice.dspFor(Speaker.MAN).pitch <= narrator.pitch)
        assertTrue("a woman sits above the narrator", WolfNarrationVoice.dspFor(Speaker.WOMAN).pitch > narrator.pitch)
        val entity = WolfNarrationVoice.dspFor(Speaker.ENTITY)
        assertTrue("the entity is lower than any human", entity.pitch < WolfNarrationVoice.dspFor(Speaker.MAN).pitch)
        assertTrue("the entity speaks slower than the narrator", entity.rate < narrator.rate)
    }

    @Test
    fun `a voice in another language is never chosen`() {
        // The engine lists every language it carries, and en-US comes first on the CI emulator.
        val voices = listOf(
            VoiceInfo("en-US-language", "en-US", isDefault = true, quality = 400),
            VoiceInfo("ar-xa-x-ard-local", "ar", quality = 400),
            VoiceInfo("ar-language", "ar", quality = 300)
        )
        val selection = WolfNarrationVoice.select(voices, Gender.MALE)
        assertTrue(
            "the chosen voice must be Arabic, not ${selection.voice?.languageTag}",
            selection.voice?.languageTag?.startsWith("ar") == true
        )
    }

    @Test
    fun `no voice in the wanted language is a reported failure`() {
        val selection = WolfNarrationVoice.select(
            listOf(VoiceInfo("en-US-language", "en-US", isDefault = true)),
            Gender.MALE
        )
        assertNull(selection.voice)
        assertTrue(selection.reason.contains("en".let { "ar" }))
    }
}
