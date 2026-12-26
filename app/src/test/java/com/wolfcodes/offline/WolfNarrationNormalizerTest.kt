package com.wolfcodes.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The narration text (R-10.17/R-10.18) checked without a device: numbers, punctuation and the
 * dictionary are arithmetic and lookups, so a JVM test can prove them.
 */
class WolfNarrationNormalizerTest {

    @Test
    fun `digits are spoken as Egyptian Arabic numbers`() {
        assertEquals("تلاتة", WolfNarrationNormalizer.spellNumbers("٣"))
        assertEquals("خمستاشر", WolfNarrationNormalizer.spellNumbers("١٥"))
        assertEquals("صفر", WolfNarrationNormalizer.spellNumbers("0"))
        assertEquals("مية", WolfNarrationNormalizer.spellNumbers("١٠٠"))
        assertEquals("مية وخمسة", WolfNarrationNormalizer.spellNumbers("١٠٥"))
        assertEquals("مية وخمستاشر", WolfNarrationNormalizer.spellNumbers("١١٥"))
        assertEquals("ألف وميتين وتلاتين وأربعة", WolfNarrationNormalizer.spellNumbers("١٢٣٤"))
        assertEquals("ألفين وعشرين وستة", WolfNarrationNormalizer.spellNumbers("٢٠٢٦"))
        assertEquals("مليون", WolfNarrationNormalizer.spellNumbers("١٠٠٠٠٠٠"))
    }

    @Test
    fun `a number inside a sentence keeps its place`() {
        assertEquals(
            "الساعة تلاتة بالليل",
            WolfNarrationNormalizer.spellNumbers("الساعة ٣ بالليل")
        )
    }

    @Test
    fun `punctuation is tidied into one mark with one space`() {
        assertEquals("البيت واقف، والباب مقفول.", WolfNarrationNormalizer.tidyPunctuation("البيت واقف ، والباب مقفول."))
        // A colon is read as a comma in Arabic, and it never keeps the word glued to it.
        assertEquals("قال، لا.", WolfNarrationNormalizer.tidyPunctuation("قال:لا."))
        assertEquals("الأول، التاني", WolfNarrationNormalizer.tidyPunctuation("الأول ؛ التاني"))
        assertTrue(
            "no double pause",
            !WolfNarrationNormalizer.tidyPunctuation("واقف ،، والباب").contains("،،")
        )
    }

    @Test
    fun `the dictionary dots the words it knows and leaves the rest`() {
        val lexicon = WolfNarrationLexicon(mapOf("البيت" to "اَلْبَيْت"))
        assertEquals("اَلْبَيْت واقف", WolfNarrationNormalizer.applyLexicon("البيت واقف", lexicon))
        assertEquals("البيت واقف", WolfNarrationNormalizer.applyLexicon("البيت واقف", WolfNarrationLexicon.EMPTY))
    }

    @Test
    fun `a dotted word resolves to the same entry`() {
        val lexicon = WolfNarrationLexicon(mapOf("البيت" to "اَلْبَيْت"))
        assertEquals("اَلْبَيْت", lexicon.diacritize("الْبَيْت"))
    }

    @Test
    fun `the asset parses and the full pass runs end to end`() {
        val json = """
            {"words": {"الغابة": "اَلْغَابَة", "الساعة": "اَلسَّاعَة"}}
        """.trimIndent()
        val lexicon = WolfNarrationLexicon.fromJson(json)
        assertEquals(2, lexicon.size)
        assertEquals(
            "اَلسَّاعَة تلاتة في اَلْغَابَة",
            WolfNarrationNormalizer.normalize("الساعة ٣ في الغابة", lexicon)
        )
    }

    @Test
    fun `a broken dictionary is empty rather than fatal`() {
        assertEquals(0, WolfNarrationLexicon.fromJson("not json").size)
        assertEquals(0, WolfNarrationLexicon.fromJson("{}").size)
    }
}
