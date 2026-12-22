package com.wolfcodes.offline

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Local JVM checks for the on-screen text plan.
 *
 * The two things that matter: every line shown is a literal slice of the approved story, and
 * every cue sits inside the scene whose narration is saying those words.
 */
class WolfStoryTextCuesTest {

    private fun readAsset(name: String): String {
        val candidates = listOf(File("src/main/assets/story/$name"), File("app/src/main/assets/story/$name"))
        val file = candidates.firstOrNull { it.exists() } ?: error("$name is missing")
        return file.readText(Charsets.UTF_8)
    }

    private fun paragraphs(): List<String> =
        readAsset("story-ar.txt").split("\n").map { it.trim() }.filter { it.isNotEmpty() }

    private fun sceneFrames(): List<Int> {
        val plan = JSONObject(readAsset("scene-plan.json"))
        val segments = plan.getJSONArray("segments")
        val perScene = linkedMapOf<Int, Int>()
        for (index in 0 until segments.length()) {
            val segment = segments.getJSONObject(index)
            val scene = segment.getInt("scene")
            perScene[scene] = (perScene[scene] ?: 0) + segment.getInt("frames")
        }
        return perScene.toSortedMap().values.toList()
    }

    @Test
    fun theStoryHasOneScenePerParagraph() {
        assertEquals(
            "the story's paragraph count and the plan's scene count disagree",
            paragraphs().size,
            sceneFrames().size
        )
    }

    @Test
    fun everyLineIsALiteralSliceOfTheStory() {
        val plan = WolfStoryTextCues.plan(paragraphs(), sceneFrames())
        assertTrue("the plan produced no cues", plan.cues.isNotEmpty())
        val story = paragraphs().joinToString(" ")
        for (cue in plan.cues) {
            assertTrue(
                "the cue '${cue.text}' is not part of the approved story",
                story.contains(cue.text)
            )
        }
    }

    @Test
    fun splittingNeverRewritesTheText() {
        for (paragraph in paragraphs()) {
            val lines = WolfStoryTextCues.splitForScreen(paragraph)
            val rejoined = lines.joinToString("")
                .replace(" ", "")
            val original = paragraph.replace(" ", "")
            assertEquals(
                "splitting changed the paragraph: $paragraph",
                original,
                rejoined
            )
            for (line in lines) {
                assertTrue(
                    "a line is longer than the limit: ${line.length} chars",
                    line.length <= WolfStoryTextCues.MAX_CUE_CHARS + 1
                )
            }
        }
    }

    @Test
    fun cuesAreOrderedInsideTheirOwnSceneAndNeverOverlap() {
        val frames = sceneFrames()
        val plan = WolfStoryTextCues.plan(paragraphs(), frames)
        var previousEnd = -1
        var sceneStart = 0
        var sceneIndex = 0
        for (cue in plan.cues) {
            // Walk the scenes forward until this cue falls inside one.
            while (sceneIndex < frames.lastIndex && cue.startFrame >= sceneStart + frames[sceneIndex]) {
                sceneStart += frames[sceneIndex]
                sceneIndex++
            }
            val end = sceneStart + frames[sceneIndex]
            assertTrue(
                "cue '${cue.text}' starts at ${cue.startFrame}, before the previous cue ended " +
                    "at $previousEnd",
                cue.startFrame >= previousEnd
            )
            assertTrue(
                "cue '${cue.text}' at ${cue.startFrame} is outside its scene " +
                    "($sceneStart-$end)",
                cue.startFrame >= sceneStart && cue.endFrameExclusive <= end
            )
            assertTrue(
                "cue '${cue.text}' is shorter than the readable minimum",
                cue.durationFrames >= WolfStoryTextCues.MIN_CUE_FRAMES
            )
            previousEnd = cue.endFrameExclusive
        }
    }

    @Test
    fun everyCueStaysInsideTheFilm() {
        val frames = sceneFrames()
        val total = frames.sum()
        val plan = WolfStoryTextCues.plan(paragraphs(), frames)
        for (cue in plan.cues) {
            assertTrue(
                "cue '${cue.text}' ends at ${cue.endFrameExclusive}, past the film's $total frames",
                cue.endFrameExclusive <= total
            )
        }
    }

    @Test
    fun theFadeIsZeroOutsideACueAndFullInside() {
        val plan = WolfStoryTextCues.plan(paragraphs(), sceneFrames())
        val cue = plan.cues.first()
        assertEquals(0f, WolfHorrorTypographyEngine.alphaAtFrame(cue, cue.startFrame - 1, 24), 0.0001f)
        assertEquals(
            0f,
            WolfHorrorTypographyEngine.alphaAtFrame(cue, cue.endFrameExclusive, 24),
            0.0001f
        )
        val middle = (cue.startFrame + cue.endFrameExclusive) / 2
        assertTrue(
            "the cue is invisible in its own middle",
            WolfHorrorTypographyEngine.alphaAtFrame(cue, middle, 24) > 0.5f
        )
    }

    @Test
    fun thePlanSaysHowItsTimingWasDecided() {
        val plan = WolfStoryTextCues.plan(paragraphs(), sceneFrames())
        assertEquals(
            WolfStoryTextCues.Alignment.PARAGRAPH_MEASURED_SENTENCE_ESTIMATED,
            plan.alignment
        )
        assertTrue("the note is empty", plan.note.isNotBlank())
        assertNotNull(WolfStoryTextCues.cueAt(plan.cues, plan.cues.first().startFrame))
    }

    @Test
    fun aParagraphCountMismatchIsRefused() {
        val thrown = runCatching {
            WolfStoryTextCues.plan(listOf("سطر واحد"), listOf(100, 100))
        }.exceptionOrNull()
        assertTrue(
            "a mismatched plan did not raise",
            thrown is IllegalArgumentException && thrown.message!!.contains("paragraph")
        )
        assertFalse(paragraphs().isEmpty())
    }
}
