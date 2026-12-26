package com.wolfcodes.offline

/**
 * Cuts the script into the boxes the film speaks (R-10.19).
 *
 * A box is one stretch of text in one voice: the narrator's own lines, and the characters' lines
 * that the writer put inside quotes. The split is the contract the rest of the voice work stands
 * on - each box is synthesised (or recorded, or uploaded) on its own, then the boxes are joined in
 * order - so it is pure text work with no Android in it, and it is checked in a JVM test.
 *
 * The quotes recognised are the ones Arabic prose actually uses: «…», "…", ”…“, and a paragraph
 * that opens with a dash, which is how a spoken line is marked in Arabic scripts.
 */
internal object WolfStoryDialogue {

    /** Who is speaking a box. The narrator is the film's own voice; the character is anyone else. */
    enum class Role { NARRATOR, CHARACTER }

    /** One stretch of text in one voice. */
    data class Box(val role: Role, val text: String)

    private val QUOTE_PAIRS = listOf(
        '«' to '»',
        '"' to '"',
        '”' to '“',
        '“' to '”'
    )

    /**
     * The script in speaking order.
     *
     * Text outside quotes is the narrator's; text inside them is a character's. A paragraph that
     * opens with a dash ("—" or "-") is a character's line even without quotes. Empty boxes are
     * dropped, and the original word order is never changed: the boxes concatenated are the script.
     */
    fun boxes(script: String): List<Box> {
        if (script.isBlank()) return emptyList()
        val boxes = mutableListOf<Box>()
        script.split('\n').forEach { paragraph ->
            val line = paragraph.trim()
            if (line.isEmpty()) return@forEach
            val opensWithDash = line.startsWith("—") || line.startsWith("–") || line.startsWith("-")
            if (opensWithDash) {
                val spoken = line.dropWhile { it == '—' || it == '–' || it == '-' || it == ' ' }
                if (spoken.isNotBlank()) boxes += Box(Role.CHARACTER, spoken.trim())
                return@forEach
            }
            splitParagraph(line).forEach { box -> if (box.text.isNotBlank()) boxes += box }
        }
        return boxes
    }

    /** One paragraph, cut into the narrator's stretches and the quoted stretches between them. */
    private fun splitParagraph(paragraph: String): List<Box> {
        val boxes = mutableListOf<Box>()
        val narrator = StringBuilder()
        var index = 0
        fun flushNarrator() {
            val text = narrator.toString().trim()
            if (text.isNotEmpty()) boxes += Box(Role.NARRATOR, text)
            narrator.setLength(0)
        }
        while (index < paragraph.length) {
            val character = paragraph[index]
            val pair = QUOTE_PAIRS.firstOrNull { it.first == character }
            if (pair == null) {
                narrator.append(character)
                index++
                continue
            }
            val close = paragraph.indexOf(pair.second, startIndex = index + 1)
            if (close < 0) {
                // An unclosed quote is not a character's line: it is text, and the narrator says it.
                narrator.append(character)
                index++
                continue
            }
            flushNarrator()
            val spoken = paragraph.substring(index + 1, close).trim()
            if (spoken.isNotEmpty()) boxes += Box(Role.CHARACTER, spoken)
            index = close + 1
        }
        flushNarrator()
        return boxes
    }
}
