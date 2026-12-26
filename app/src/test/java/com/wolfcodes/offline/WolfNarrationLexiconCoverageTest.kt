package com.wolfcodes.offline

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The dictionary covers the films' whole scripts (R-10.17).
 *
 * A word the dictionary does not know is a word the engine reads by its own rules, so the point of
 * the dictionary is that there are none left. This test fails when a script gains a word the
 * dictionary has not been taught.
 *
 * The word pattern includes the Arabic diacritics: a shadda inside a word is part of it, and
 * splitting on it would turn "بيحذّر" into "بيحذ" and report a word the dictionary already has.
 */
class WolfNarrationLexiconCoverageTest {

    private val lexiconFile = File("src/main/assets/lexicon/ar-narration-lexicon.json")

    /** Every script the film can be told from. */
    private val scripts = listOf(
        File("src/main/assets/story/story-ar.txt"),
        File("src/main/assets/story/demo-90s-ar.txt")
    )

    private val words = Regex("[\\u0621-\\u064A\\u0660-\\u0669\\u064B-\\u0652\\u0670\\u0640]+")

    @Test
    fun `every word of every script is in the dictionary`() {
        assertTrue("the lexicon asset is missing at ${lexiconFile.absolutePath}", lexiconFile.exists())
        val lexicon = WolfNarrationLexicon.fromJson(lexiconFile.readText())
        assertTrue("the dictionary must not be empty", lexicon.size > 0)

        scripts.forEach { script ->
            assertTrue("the script asset is missing at ${script.absolutePath}", script.exists())
            val distinct = words.findAll(script.readText()).map { it.value }.toSet()
            assertTrue("${script.name} has no words", distinct.isNotEmpty())
            val missing = distinct.filter { lexicon.diacritize(it) == it }.sorted()
            assertTrue(
                "${script.name} is missing ${missing.size} words: ${missing.joinToString(" | ")}",
                missing.isEmpty()
            )
        }
    }
}
