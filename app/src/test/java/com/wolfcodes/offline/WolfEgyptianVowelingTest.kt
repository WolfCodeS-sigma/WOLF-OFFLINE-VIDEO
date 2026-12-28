package com.wolfcodes.offline

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * The four words the owner heard as فصحى in the first delivery (review, 28/12).
 *
 * The dictionary value is what the voice is asked to read, so a value carrying the standard
 * Arabic case voweling is read with the standard Arabic stress even inside an Egyptian sentence:
 * "بِتِسْمِيه" comes out "bitismīh", "اَلنَّهَارْدَة" comes out "al-nahārda". These are the
 * colloquial forms, pinned here so a later edit cannot quietly put the فصحى back.
 */
class WolfEgyptianVowelingTest {

    private val lexicon = WolfNarrationLexicon.fromJson(
        File("src/main/assets/lexicon/ar-narration-lexicon.json").readText()
    )

    private val egyptian = mapOf(
        "بتسميه" to "بِتْسَمِّيه",
        "بيتفتح" to "بِيِتْفَتَح",
        "بيستنى" to "بِسْتَنَّى",
        "النهاردة" to "إِنَّهَارْدَة"
    )

    @Test
    fun `the four words are read in their Egyptian form`() {
        egyptian.forEach { (written, spoken) ->
            assertEquals("the voice is asked to read $written as", spoken, lexicon.diacritize(written))
        }
    }

    @Test
    fun `no form keeps the standard Arabic article or case ending`() {
        egyptian.forEach { (_, spoken) ->
            assertFalse("$spoken starts with the فصحى article", spoken.startsWith("اَ"))
            val last = spoken.last()
            assertFalse(
                "$spoken ends with a case vowel, which is فصحى",
                last == '\u064F' || last == '\u064C' || last == '\u064D'
            )
        }
    }
}
