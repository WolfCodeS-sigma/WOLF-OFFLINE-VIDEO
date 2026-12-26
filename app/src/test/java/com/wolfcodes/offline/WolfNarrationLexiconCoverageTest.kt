package com.wolfcodes.offline

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The dictionary covers the film's whole script (R-10.17).
 *
 * A word the dictionary does not know is a word the engine reads by its own rules, so the point of
 * the dictionary is that there are none left in the story. This test fails when the story gains a
 * word the dictionary has not been taught.
 */
class WolfNarrationLexiconCoverageTest {

    private val storyFile = File("src/main/assets/story/demo-90s-ar.txt")
    private val lexiconFile = File("src/main/assets/lexicon/ar-narration-lexicon.json")

    @Test
    fun `every word of the film's script is in the dictionary`() {
        assertTrue("the story asset is missing at ${storyFile.absolutePath}", storyFile.exists())
        assertTrue("the lexicon asset is missing at ${lexiconFile.absolutePath}", lexiconFile.exists())

        val lexicon = WolfNarrationLexicon.fromJson(lexiconFile.readText())
        assertTrue("the dictionary must not be empty", lexicon.size > 0)

        val words = Regex("[\\u0621-\\u064A\\u0660-\\u0669]+")
            .findAll(storyFile.readText())
            .map { it.value }
            .toSet()
        val missing = words.filter { lexicon.diacritize(it) == it }.sorted()

        assertTrue(
            "the dictionary is missing the film's words: ${missing.joinToString(" | ")}",
            missing.isEmpty()
        )
    }
}
