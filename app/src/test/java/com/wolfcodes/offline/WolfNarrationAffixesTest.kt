package com.wolfcodes.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reading a word through its prefixes and suffixes (R-10.17), checked as text work. */
class WolfNarrationAffixesTest {

    private val lexicon = WolfNarrationLexicon(
        mapOf(
            "بيت" to "بَيْت",
            "الباب" to "اَلْبَاب",
            "قفل" to "قُفْل"
        )
    )

    @Test
    fun `a word the dictionary knows is returned as it is`() {
        assertEquals("بَيْت", WolfNarrationAffixes.resolve("بيت", lexicon))
    }

    @Test
    fun `the article and a conjunction are read with their own vowels`() {
        assertEquals("وَالْبَاب", WolfNarrationAffixes.resolve("والباب", lexicon))
        assertEquals("بِالْبَاب", WolfNarrationAffixes.resolve("بالباب", lexicon))
    }

    @Test
    fun `an attached pronoun is put back dotted`() {
        assertEquals("بَيْتُهُم", WolfNarrationAffixes.resolve("بيتهم", lexicon))
    }

    @Test
    fun `an unknown word is not invented`() {
        assertNull(WolfNarrationAffixes.resolve("زغروطة", lexicon))
    }

    @Test
    fun `the pausal form drops only the last short vowel`() {
        assertEquals("اَلْبَاب", WolfNarrationAffixes.pausal("اَلْبَابُ"))
        assertEquals("بَيْت", WolfNarrationAffixes.pausal("بَيْت"))
        assertEquals("كِتَاب", WolfNarrationAffixes.pausal("كِتَابًا"))
    }

    @Test
    fun `a noun after a preposition takes a kasra`() {
        assertEquals("اَلْبَابِ", WolfNarrationAffixes.jarr("اَلْبَابُ"))
        assertEquals("بَيْتِ", WolfNarrationAffixes.jarr("بَيْت"))
    }

    @Test
    fun `prepositions are recognised at the start of a word`() {
        assertTrue(WolfNarrationAffixes.opensWithPreposition("بالباب"))
        assertFalse(WolfNarrationAffixes.opensWithPreposition("باب"))
    }

    @Test
    fun `the longest prefix wins so a word is not split twice`() {
        val splits = WolfNarrationAffixes.analyses("وبالباب")
        assertTrue("the longest split is tried first", splits.first().prefix == "وبال")
    }
}
