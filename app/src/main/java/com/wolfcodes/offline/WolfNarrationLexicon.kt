package com.wolfcodes.offline

import android.content.Context
import android.util.Log
import org.json.JSONObject

/**
 * The film's pronunciation dictionary (R-10.17).
 *
 * Android's Arabic voice reads an undotted word by its own rules, and those rules get a handful of
 * the story's words wrong - a place, a name, a word whose case changes its meaning. The dictionary
 * maps each such word to a fully dotted form, so the engine is handed the reading the film wants
 * instead of guessing.
 *
 * The data is authored in this repository. The two obvious sources for Arabic diacritisation,
 * Mishkal (GPL-3.0) and Tashkeela (GPL-2.0), are copyleft and rejected for this app; both are
 * recorded under `rejectedSources` in `assets-registry.json`. Nothing is fetched: the dictionary is
 * an asset, read once, and the app runs with no network.
 *
 * A plain class over a map on purpose - [load] and [fromJson] are the only Android-facing parts, so
 * the lookup and the parsing are testable without a device.
 */
internal class WolfNarrationLexicon(private val words: Map<String, String>) {

    /** The dictionary's own size, for the export log and the tests. */
    val size: Int get() = words.size

    /**
     * The dotted form of [token], or the token itself when the dictionary does not know it.
     *
     * The lookup ignores dots, so a word already carrying harakat resolves to the same entry.
     */
    fun diacritize(token: String): String = words[stripDots(token)] ?: words[token] ?: token

    /** Every entry, keyed by the undotted word: the form the story text uses. */
    fun entries(): Map<String, String> = words

    companion object {

        private const val TAG = "WolfNarrationLexicon"

        /** The film's own dictionary: the words of its script, dotted by hand. */
        const val ASSET = "lexicon/ar-narration-lexicon.json"

        /**
         * The general Arabic dictionary (R-10.17): a Wiktionary extract under CC BY-SA, kept as its
         * own data file and attributed in the app's credits. It answers for words the film's own
         * dictionary does not carry - anything the owner types - and the film's dictionary always
         * wins where both know a word.
         */
        const val GENERAL_ASSET = "lexicon/ar-wiktionary-lexicon.json.gz"

        /** A dictionary with no entries: the normaliser still runs, it just has nothing to swap. */
        val EMPTY = WolfNarrationLexicon(emptyMap())

        /**
         * Reads both dictionaries, the film's own first so its reading wins.
         *
         * A broken or missing general dictionary leaves the film's own working: the narration is
         * never lost because a data file is unreadable.
         */
        fun load(context: Context): WolfNarrationLexicon {
            val own = try {
                val raw = context.assets.open(ASSET).bufferedReader().use { it.readText() }
                fromJson(raw)
            } catch (error: Exception) {
                Log.w(TAG, "stage: $ASSET could not be read, the film's words lose their dots", error)
                EMPTY
            }
            val general = try {
                val bytes = context.assets.open(GENERAL_ASSET).use { it.readBytes() }
                val text = java.util.zip.GZIPInputStream(bytes.inputStream())
                    .bufferedReader().use { it.readText() }
                fromJson("{\"words\":$text}")
            } catch (error: Exception) {
                Log.w(TAG, "stage: $GENERAL_ASSET could not be read, only the film's words are dotted", error)
                EMPTY
            }
            Log.i(TAG, "stage: lexicon ${own.size} film words + ${general.size} general = ${own.size + general.size}")
            return merge(own, general)
        }

        /** [first]'s entries win over [second]'s for the same word. */
        fun merge(first: WolfNarrationLexicon, second: WolfNarrationLexicon): WolfNarrationLexicon {
            if (second.size == 0) return first
            if (first.size == 0) return second
            val words = HashMap<String, String>(second.size + first.size)
            words.putAll(second.entries())
            words.putAll(first.entries())
            return WolfNarrationLexicon(words)
        }

        /** Parses the dictionary's JSON; separate from [load] so a JVM test can check it. */
        fun fromJson(raw: String): WolfNarrationLexicon {
            val parsed = runCatching {
                val wordsObject = JSONObject(raw).optJSONObject("words") ?: return@runCatching emptyMap()
                val collected = HashMap<String, String>()
                val keys = wordsObject.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val value = wordsObject.optString(key)
                    if (key.isNotBlank() && value.isNotBlank()) collected[key] = value
                }
                collected
            }.getOrDefault(emptyMap())
            return WolfNarrationLexicon(parsed)
        }

        private fun stripDots(token: String): String = buildString(token.length) {
            token.forEach { character -> if (!isDiacritic(character)) append(character) }
        }

        private fun isDiacritic(character: Char): Boolean = when (character) {
            in '\u064B'..'\u0652' -> true
            '\u0653', '\u0654', '\u0655', '\u0670', '\u0640' -> true
            else -> false
        }
    }
}
