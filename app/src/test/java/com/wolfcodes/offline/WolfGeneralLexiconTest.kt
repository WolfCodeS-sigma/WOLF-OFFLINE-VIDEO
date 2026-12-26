package com.wolfcodes.offline

import java.io.File
import java.util.zip.GZIPInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The general Arabic dictionary (R-10.17): the Wiktionary extract that answers for words the film's
 * own dictionary does not carry.
 */
class WolfGeneralLexiconTest {

    private val asset = File("src/main/assets/lexicon/ar-wiktionary-lexicon.json.gz")

    private fun general(): WolfNarrationLexicon {
        assertTrue("the general dictionary is missing at ${asset.absolutePath}", asset.exists())
        val text = GZIPInputStream(asset.inputStream()).bufferedReader().use { it.readText() }
        return WolfNarrationLexicon.fromJson("{\"words\":$text}")
    }

    @Test
    fun `the dictionary carries at least fifty thousand words`() {
        val lexicon = general()
        assertTrue("the dictionary has ${lexicon.size} words", lexicon.size >= 50_000)
    }

    @Test
    fun `a common word is dotted`() {
        val lexicon = general()
        assertEquals("بَيْت", lexicon.diacritize("بيت"))
        assertTrue("a word must carry diacritics", lexicon.diacritize("مقابر").any { it in '\u064B'..'\u0652' })
    }

    @Test
    fun `the film's own dictionary wins where both know a word`() {
        val own = WolfNarrationLexicon(mapOf("بيت" to "بَيْت"))
        val other = WolfNarrationLexicon(mapOf("بيت" to "بَيت", "مقابر" to "مَقَابِر"))
        val merged = WolfNarrationLexicon.merge(own, other)
        assertEquals("بَيْت", merged.diacritize("بيت"))
        assertEquals("مَقَابِر", merged.diacritize("مقابر"))
    }

    @Test
    fun `an empty side does not erase the other`() {
        val own = WolfNarrationLexicon(mapOf("بيت" to "بَيْت"))
        assertEquals(1, WolfNarrationLexicon.merge(own, WolfNarrationLexicon.EMPTY).size)
        assertEquals(1, WolfNarrationLexicon.merge(WolfNarrationLexicon.EMPTY, own).size)
    }
}
