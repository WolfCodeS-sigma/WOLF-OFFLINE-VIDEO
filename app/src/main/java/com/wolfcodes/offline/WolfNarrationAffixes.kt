package com.wolfcodes.offline

/**
 * Reads a written word through its prefixes and suffixes (R-10.17).
 *
 * Arabic writes its prepositions, its conjunction, its article and its pronouns joined to the
 * word: "وبالبيت" is three parts in one. A dictionary that only knows "بيت" would miss every one
 * of them, so the lookup strips the parts, finds the stem, and puts the parts back with the vowels
 * they are actually read with.
 *
 * Two rules the narration needs on top of the lookup:
 *  - **الوقف**: the last short vowel is dropped where the voice stops, which is how a narrator ends
 *    a sentence;
 *  - **الجر**: a noun after a preposition takes a kasra on its last letter.
 *
 * Pure text work, so the whole thing is checked in a JVM test.
 */
internal object WolfNarrationAffixes {

    /** A word taken apart: what came before the stem, the stem, and what came after it. */
    data class Analysis(val prefix: String, val stem: String, val suffix: String) {
        val hasParts: Boolean get() = prefix.isNotEmpty() || suffix.isNotEmpty()
    }

    /**
     * Prefixes in the order they are tried: longest first, so "وبال" is preferred over "و" + "بال".
     *
     * Each carries the vowel it is read with; "ال" carries a wasla so the article is not read as
     * a glottal stop after a conjunction.
     */
    private val PREFIXES = listOf(
        "وبال" to "وَبِال",
        "وكال" to "وَكَال",
        "وفال" to "وَفَال",
        "وال" to "وَال",
        "بال" to "بِال",
        "كال" to "كَ ال".replace(" ", ""),
        "فال" to "فَال",
        "لل" to "لِل",
        "ال" to "اَل",
        "و" to "وَ",
        "ف" to "فَ",
        "ب" to "بِ",
        "ك" to "كَ",
        "ل" to "لِ"
    )

    /** Attached pronouns, longest first. */
    private val SUFFIXES = listOf(
        "هما" to "هُمَا",
        "هم" to "هُم",
        "هن" to "هُنَّ",
        "كما" to "كُمَا",
        "كم" to "كُم",
        "كن" to "كُنَّ",
        "نا" to "نَا",
        "ها" to "هَا",
        "ه" to "هُ",
        "ك" to "كَ",
        "ي" to "ي"
    )

    /** Every way [word] can be split, longest prefix and suffix first, without repeats. */
    fun analyses(word: String): List<Analysis> {
        if (word.length < 3) return emptyList()
        val out = mutableListOf<Analysis>()
        // A word with no prefix but a pronoun ("بيتهم" is "بيت" + "هم") is as common as one with
        // both, so the suffix-only splits are tried first and the whole word last.
        SUFFIXES.forEach { (suffix, _) ->
            if (word.endsWith(suffix)) {
                val stem = word.removeSuffix(suffix)
                if (stem.length >= 2) out += Analysis("", stem, suffix)
            }
        }
        PREFIXES.forEach { (prefix, _) ->
            if (!word.startsWith(prefix)) return@forEach
            val afterPrefix = word.removePrefix(prefix)
            if (afterPrefix.length < 2) return@forEach
            SUFFIXES.forEach { (suffix, _) ->
                if (!afterPrefix.endsWith(suffix)) return@forEach
                val stem = afterPrefix.removeSuffix(suffix)
                if (stem.length >= 2) out += Analysis(prefix, stem, suffix)
            }
            out += Analysis(prefix, afterPrefix, "")
        }
        return out.distinctBy { it.prefix to it.stem to it.suffix }
    }

    /**
     * The dotted reading of [word], or null when the dictionary cannot account for it.
     *
     * A direct hit always wins: the dictionary's own entry is the reading the film chose. Only
     * when the word itself is unknown are its parts tried, and the first split whose stem is known
     * is used - the splits are ordered longest-prefix-first so "وبالبيت" is not read as "و" + "بالبيت".
     */
    fun resolve(word: String, lexicon: WolfNarrationLexicon): String? {
        if (word.isBlank() || lexicon.size == 0) return null
        val direct = lexicon.diacritize(word)
        if (direct != word) return direct
        analyses(word).forEach { analysis ->
            val dottedStem = lexicon.diacritize(analysis.stem)
            if (dottedStem != analysis.stem) {
                val prefix = PREFIXES.firstOrNull { it.first == analysis.prefix }?.second.orEmpty()
                val suffix = SUFFIXES.firstOrNull { it.first == analysis.suffix }?.second.orEmpty()
                return join(analysis.prefix, prefix, dottedStem, analysis.suffix, suffix)
            }
        }
        return null
    }

    /**
     * Puts the parts back together the way they are read.
     *
     * Two things happen at the joins. A single-letter preposition before the article elides the
     * article's alef - "بِ" + "اَلْبَاب" is read "بِالْبَاب", not "بِاَلْبَاب". And a pronoun
     * joined to a word that ends in a consonant takes the connecting vowel: "بَيْت" + "هُم" is
     * "بَيْتُهُم".
     */
    private fun join(
        writtenPrefix: String,
        dottedPrefix: String,
        dottedStem: String,
        writtenSuffix: String,
        dottedSuffix: String
    ): String {
        var stem = dottedStem
        var prefix = dottedPrefix
        if (writtenPrefix in SINGLE_LETTER_PREFIXES && stem.startsWith(ARTICLE_WITH_VOWEL)) {
            // The article keeps its alef and loses its vowel after a joined prefix: بِ + اَل = بِال.
            stem = ARTICLE_WITHOUT_VOWEL + stem.removePrefix(ARTICLE_WITH_VOWEL)
        }
        var suffix = dottedSuffix
        if (writtenSuffix.isNotEmpty() && stem.isNotEmpty() && stem.last() !in SHORT_VOWELS) {
            suffix = CONNECTING_VOWEL_FOR_SUFFIX[writtenSuffix.first()]?.let { it + suffix } ?: suffix
        }
        return prefix + stem + suffix
    }

    /**
     * The form a narrator ends a phrase on: the last short vowel and its tanween are dropped.
     *
     * Only the final letter is touched, and only if it carries one of those marks; a word that
     * ends in a long vowel or in sukoon is returned unchanged.
     */
    fun pausal(form: String): String {
        if (form.isEmpty()) return form
        val last = form.last()
        // Tanween fath is written as its mark and then an alef: "كِتَابًا" is read "كِتَاب" at a
        // stop, so both the alef and the mark go.
        if (last == ALEF && form.length >= 2 && form[form.length - 2] == FATHATAN) {
            return form.dropLast(2)
        }
        if (last !in SHORT_VOWELS) return form
        return form.dropLast(1)
    }

    /**
     * A noun after a preposition takes a kasra on its last letter.
     *
     * The final short vowel is replaced, not stacked: a word already ending in a fatha or a damma
     * is read with a kasra after "بِ" / "لِ" / "كَ" and the other prepositions.
     */
    fun jarr(form: String): String {
        if (form.isEmpty()) return form
        val trimmed = if (form.last() in SHORT_VOWELS) form.dropLast(1) else form
        if (trimmed.isEmpty()) return form
        return trimmed + KASRA
    }

    /** True when [word] opens with one of the prepositions that put the next noun in the genitive. */
    fun opensWithPreposition(word: String): Boolean {
        if (word.length < 4) return false
        // A single letter is only read as a preposition when the article follows it: "بالباب" is
        // بِ + الباب, while "باب" merely begins with a ب.
        return PREPOSITION_PREFIXES.any { prefix ->
            if (prefix.length == 1) {
                word.startsWith(prefix) && word.removePrefix(prefix).startsWith("ال")
            } else {
                word.startsWith(prefix)
            }
        }
    }

    private const val ALEF = '\u0627'
    private const val KASRA = '\u0650'
    private const val FATHA = '\u064E'
    private const val DAMMA = '\u064F'
    private const val KASRATAN = '\u064D'
    private const val FATHATAN = '\u064B'
    private const val DAMMATAN = '\u064C'

    private val SHORT_VOWELS = setOf(FATHA, DAMMA, KASRA, FATHATAN, DAMMATAN, KASRATAN)

    /** The prefixes that govern the genitive, as written in the film's own text. */
    private val PREPOSITION_PREFIXES = listOf("بال", "كال", "فال", "وال", "ب", "ل", "ك")

    /** The prefixes written as one letter, where the article's alef is elided after them. */
    private val SINGLE_LETTER_PREFIXES = setOf("و", "ف", "ب", "ك", "ل")

    /** The article as it is written at the start of a word, with its vowel on the alef. */
    private const val ARTICLE_WITH_VOWEL = "اَل"

    /** The same article after a joined prefix: the alef stays and carries no vowel. */
    private const val ARTICLE_WITHOUT_VOWEL = "ال"

    /** The vowel that joins a pronoun to a word ending in a consonant. */
    private val CONNECTING_VOWEL_FOR_SUFFIX = mapOf(
        'ه' to DAMMA,
        'ك' to DAMMA,
        'ن' to DAMMA,
        'ي' to KASRA
    )
}
