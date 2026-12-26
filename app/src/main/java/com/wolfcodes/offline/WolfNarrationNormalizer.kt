package com.wolfcodes.offline

/**
 * Turns the film's written text into the text the narrator is asked to read (R-10.18).
 *
 * Three jobs, all before the text reaches Android's text-to-speech:
 *  - numbers become words, because an Arabic voice reading "٣" says the digit's name and not the
 *    number the story means, and "٢٠٢٦" comes out as two numbers;
 *  - punctuation is tidied into the marks that make the voice pause, with one space after each,
 *    so a comma is heard as a breath and not as a run-on;
 *  - the pronunciation dictionary (R-10.17) is applied word by word.
 *
 * Pure Kotlin: no Android types, so the whole thing is checked in a JVM test.
 */
internal object WolfNarrationNormalizer {

    /** The numbers the narrator says, in the story's own Egyptian Arabic. */
    private val ONES = arrayOf("صفر", "واحد", "اتنين", "تلاتة", "أربعة", "خمسة", "ستة", "سبعة", "تمانية", "تسعة")
    private val TEENS = arrayOf(
        "عشرة", "حداشر", "اتناشر", "تلتاشر", "أربعتاشر",
        "خمستاشر", "ستاشر", "سبعتاشر", "تمنتاشر", "تسعتاشر"
    )
    private val TENS = arrayOf("", "", "عشرين", "تلاتين", "أربعين", "خمسين", "ستين", "سبعين", "تمنين", "تسعين")
    private val HUNDREDS = arrayOf(
        "", "مية", "ميتين", "تلتمية", "أربعمية",
        "خمسمية", "ستمية", "سبعمية", "تمنمية", "تسعمية"
    )

    /** The largest number the speller handles; anything above is left as written. */
    const val MAX_NUMBER = 999_999_999L

    /** Marks that make the voice pause; a semicolon or a colon is read as a comma in Arabic. */
    private const val PAUSE = '،'

    /** The full text to speak: numbers spelled, punctuation tidied, dictionary applied. */
    fun normalize(text: String, lexicon: WolfNarrationLexicon = WolfNarrationLexicon.EMPTY): String {
        if (text.isBlank()) return ""
        val untied = text.replace("\u0640", "")
        val spelled = spellNumbers(untied)
        val tidied = tidyPunctuation(spelled)
        return applyLexicon(tidied, lexicon)
    }

    /** Replaces every run of Arabic-Indic or ASCII digits with the number written in words. */
    fun spellNumbers(text: String): String {
        val out = StringBuilder(text.length)
        var index = 0
        while (index < text.length) {
            val digit = digitValue(text[index])
            if (digit < 0) {
                out.append(text[index])
                index++
                continue
            }
            var value = 0L
            var consumed = 0
            while (index + consumed < text.length) {
                val next = digitValue(text[index + consumed])
                if (next < 0) break
                value = value * 10 + next
                consumed++
                if (value > MAX_NUMBER) break
            }
            if (value > MAX_NUMBER) {
                // Too large to say as one number: leave it exactly as the writer wrote it.
                repeat(consumed) { out.append(text[index + it]) }
            } else {
                out.append(spell(value))
            }
            index += consumed
        }
        return out.toString()
    }

    /**
     * One number in words, in the Egyptian forms the story is told in.
     *
     * Handles zero to [MAX_NUMBER]: units, teens, tens, hundreds, thousands and millions, joined
     * with the Arabic "و".
     */
    fun spell(number: Long): String {
        if (number == 0L) return ONES[0]
        if (number < 0 || number > MAX_NUMBER) return number.toString()
        val millions = (number / 1_000_000L).toInt()
        val thousands = ((number / 1_000L) % 1_000L).toInt()
        val rest = (number % 1_000L).toInt()
        val parts = mutableListOf<String>()
        if (millions > 0) parts += scale(millions, "مليون", "مليونين", "ملايين")
        if (thousands > 0) parts += scale(thousands, "ألف", "ألفين", "آلاف")
        if (rest > 0) parts += belowThousand(rest)
        return parts.joinToString(" و")
    }

    /** 1..999 in words. */
    private fun belowThousand(number: Int): String {
        val parts = mutableListOf<String>()
        val hundreds = number / 100
        val rest = number % 100
        if (hundreds > 0) parts += HUNDREDS[hundreds]
        if (rest in 1..9) {
            parts += ONES[rest]
        } else if (rest in 10..19) {
            parts += TEENS[rest - 10]
        } else if (rest >= 20) {
            val tens = rest / 10
            val unit = rest % 10
            parts += if (unit == 0) TENS[tens] else "${TENS[tens]} و${ONES[unit]}"
        }
        return parts.joinToString(" و")
    }

    /** A count of a scale word: 1, 2, 3-10 and above each take a different form. */
    private fun scale(count: Int, one: String, two: String, many: String): String = when {
        count == 1 -> one
        count == 2 -> two
        count in 3..10 -> "${belowThousand(count)} $many"
        else -> "${belowThousand(count)} $one"
    }

    /**
     * Tidy the punctuation into what the voice pauses on.
     *
     * A semicolon and a colon are read as a comma; every pause mark gets exactly one space after
     * it; runs of spaces and stray spaces before a mark are removed.
     */
    fun tidyPunctuation(text: String): String {
        val out = StringBuilder(text.length + 8)
        for ((index, raw) in text.withIndex()) {
            val character = when (raw) {
                '؛', ':', ';' -> PAUSE
                else -> raw
            }
            if (character == ' ') {
                // One space between words; never before a pause mark and never doubled.
                val last = out.lastOrNull()
                if (last == null || last == ' ' || last == '\n') continue
                out.append(' ')
                continue
            }
            if (isPause(character) || isTerminal(character)) {
                while (out.isNotEmpty() && out.last() == ' ') out.setLength(out.length - 1)
                val last = out.lastOrNull()
                // Never two pause marks in a row: the voice would stop twice.
                if (last != null && (isPause(last) || isTerminal(last))) continue
                out.append(character)
                val next = text.getOrNull(index + 1)
                if (next != null && !next.isWhitespace() && !isPause(next) && !isTerminal(next)) out.append(' ')
                continue
            }
            out.append(character)
        }
        return out.toString().trim()
    }

    /** Swaps each word the dictionary knows for its dotted form, leaving everything else alone. */
    fun applyLexicon(text: String, lexicon: WolfNarrationLexicon): String {
        if (lexicon.size == 0) return text
        val out = StringBuilder(text.length)
        val token = StringBuilder()
        fun flush() {
            if (token.isEmpty()) return
            val word = token.toString()
            // A word the dictionary does not know may still be one of its words with a prefix, a
            // suffix, or both joined to it - "وبالبيت" is "و" + "بال" + "بيت".
            out.append(WolfNarrationAffixes.resolve(word, lexicon) ?: word)
            token.setLength(0)
        }
        text.forEach { character ->
            if (character.isWhitespace() || isPause(character) || character == '.' || character == '!' ||
                character == '؟' || character == '…'
            ) {
                flush()
                out.append(character)
            } else {
                token.append(character)
            }
        }
        flush()
        return out.toString()
    }

    private fun isPause(character: Char): Boolean = character == PAUSE

    /** A mark that ends a sentence: a full stop, an exclamation, a question mark or an ellipsis. */
    private fun isTerminal(character: Char): Boolean =
        character == '.' || character == '!' || character == '؟' || character == '…'

    private fun digitValue(character: Char): Int = when (character) {
        in '0'..'9' -> character - '0'
        in '٠'..'٩' -> character - '٠'
        in '۰'..'۹' -> character - '۰'
        else -> -1
    }
}
