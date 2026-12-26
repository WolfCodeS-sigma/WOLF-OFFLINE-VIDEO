package com.wolfcodes.offline

import com.wolfcodes.offline.WolfStoryDialogue.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cutting the script into speaking boxes (R-10.19), checked as text work. */
class WolfStoryDialogueTest {

    @Test
    fun `a plain script is all narrator`() {
        val boxes = WolfStoryDialogue.boxes("البيت واقف على حاله.\nوالقفل مقفول.")
        assertEquals(2, boxes.size)
        assertTrue(boxes.all { it.role == Role.NARRATOR })
    }

    @Test
    fun `a quoted stretch becomes a character's box`() {
        val boxes = WolfStoryDialogue.boxes("سمعت صوت حد بيقول «افتح الباب» من جوه.")
        assertEquals(3, boxes.size)
        assertEquals(Role.NARRATOR, boxes[0].role)
        assertEquals("افتح الباب", boxes[1].text)
        assertEquals(Role.CHARACTER, boxes[1].role)
        assertEquals(Role.NARRATOR, boxes[2].role)
    }

    @Test
    fun `a paragraph that opens with a dash is a character's line`() {
        val boxes = WolfStoryDialogue.boxes("— مين هناك؟\nمحدش رد.")
        assertEquals(2, boxes.size)
        assertEquals(Role.CHARACTER, boxes[0].role)
        assertEquals("مين هناك؟", boxes[0].text)
        assertEquals(Role.NARRATOR, boxes[1].role)
    }

    @Test
    fun `an unclosed quote stays with the narrator instead of swallowing the rest`() {
        val boxes = WolfStoryDialogue.boxes("قال «افتح الباب وفضل ماشي")
        assertEquals(1, boxes.size)
        assertEquals(Role.NARRATOR, boxes[0].role)
        assertTrue(boxes[0].text.contains("افتح الباب"))
    }

    @Test
    fun `the boxes put back together are the script's words in order`() {
        val script = "الأول.\n«التاني» والأخير."
        val joined = WolfStoryDialogue.boxes(script).joinToString(" ") { it.text }
        val words = Regex("[\\u0621-\\u064A]+")
        assertEquals(
            words.findAll(script).map { it.value }.toList(),
            words.findAll(joined).map { it.value }.toList()
        )
    }

    @Test
    fun `an empty script has no boxes`() {
        assertTrue(WolfStoryDialogue.boxes("   \n\n ").isEmpty())
    }
}
