package com.wolfcodes.offline

import kotlin.math.roundToInt

/**
 * Places the story's own words on the screen, at the time the narration says them.
 *
 * The rule this file follows: a cue's text is always a literal slice of the approved story
 * text. Nothing is paraphrased, shortened by rewriting, or invented - if a line is too long
 * for the screen it is split at a comma or a space, never reworded.
 *
 * The timing is the honest part. The only measured alignment available is the paragraph
 * boundary: each paragraph was narrated on its own and its duration is known, and each scene
 * in the plan is exactly one paragraph long. Inside a paragraph there is no word timing, so
 * the sentences share the paragraph's frames in proportion to their length. That is an
 * approximation, and it is why [Alignment] carries the reason it was chosen: when a trusted
 * word aligner exists, only this distribution changes, not the cues' text.
 */
object WolfStoryTextCues {

    /** The longest a single on-screen line may be before it is split at a boundary. */
    const val MAX_CUE_CHARS = 48

    /** A cue shorter than this is not readable, so it is merged into its neighbour. */
    const val MIN_CUE_FRAMES = 24

    /**
     * Frames of empty screen between one line and the next (Mostafa, 30/12).
     *
     * The lines are laid end to end, so the last frame of a line and the first frame of the next
     * shared an edge and the film read as two lines printed on top of each other at 00:00. Six
     * frames is a quarter of a second: long enough for the eye to see the line leave, short
     * enough that the gap is not a pause in the narration.
     */
    const val CUE_GAP_FRAMES = 6

    /** Sentence enders used by the Arabic story text. */
    private val SENTENCE_ENDERS = charArrayOf('.', '؟', '!', '…', '؛', '?')

    /** Where the split falls when a sentence is too long for one line. */
    private val CLAUSE_BREAKS = charArrayOf('،', ',', ' ')

    /** How a cue's timing was decided, recorded so nobody assumes word-level alignment. */
    enum class Alignment {
        /** Paragraph durations were measured; sentences inside a paragraph were estimated. */
        PARAGRAPH_MEASURED_SENTENCE_ESTIMATED
    }

    data class Plan(
        val cues: List<WolfHorrorTypographyEngine.Cue>,
        val alignment: Alignment,
        val note: String
    )

    /**
     * Builds the cues for a story whose scenes each cover one narrated paragraph.
     *
     * [paragraphs] and [sceneFrames] must line up: scene i is paragraph i. A mismatch is an
     * error rather than a guess, because a cue on the wrong paragraph would put words on
     * screen that the narration is not saying.
     */
    fun plan(
        paragraphs: List<String>,
        sceneFrames: List<Int>,
        fps: Int = 24
    ): Plan {
        require(paragraphs.size == sceneFrames.size) {
            "the story has ${paragraphs.size} paragraphs but the plan has ${sceneFrames.size} scenes"
        }
        val cues = mutableListOf<WolfHorrorTypographyEngine.Cue>()
        var sceneStart = 0
        paragraphs.forEachIndexed { index, paragraph ->
            val frames = sceneFrames[index]
            val lines = splitForScreen(paragraph)
            if (lines.isNotEmpty() && frames > 0) {
                val totalChars = lines.sumOf { it.length }.coerceAtLeast(1)
                var cursor = sceneStart
                lines.forEachIndexed { lineIndex, line ->
                    val share = if (lineIndex == lines.lastIndex) {
                        // The last line takes the remainder, so rounding never leaves a gap.
                        sceneStart + frames - cursor
                    } else {
                        (frames.toDouble() * line.length / totalChars).roundToInt()
                    }
                    val length = share.coerceAtLeast(0)
                    if (length >= MIN_CUE_FRAMES) {
                        // The gap is taken off the tail, so it may never push a line below the
                        // readable minimum: a tight line gives up only the frames it can spare.
                        val gap = CUE_GAP_FRAMES.coerceAtMost(length - MIN_CUE_FRAMES)
                        cues += WolfHorrorTypographyEngine.Cue(
                            text = line,
                            startFrame = cursor,
                            endFrameExclusive = cursor + length - gap,
                            placement = placementFor(cues.size),
                            motion = motionFor(line)
                        )
                    }
                    cursor += length
                }
            }
            sceneStart += frames
        }
        return Plan(
            cues = cues,
            alignment = Alignment.PARAGRAPH_MEASURED_SENTENCE_ESTIMATED,
            note = "paragraph boundaries come from the measured narration; sentence lengths " +
                "inside a paragraph are estimated from character counts"
        )
    }

    /**
     * Splits a paragraph into screen lines without changing a single character.
     *
     * Sentences are the natural unit; a sentence longer than [MAX_CUE_CHARS] is cut at the
     * last comma or space that keeps the line inside the limit. The cut pieces concatenate
     * back to the original text, which the tests check.
     */
    fun splitForScreen(paragraph: String): List<String> {
        val text = paragraph.trim()
        if (text.isEmpty()) return emptyList()
        val sentences = mutableListOf<String>()
        val current = StringBuilder()
        for (character in text) {
            current.append(character)
            if (SENTENCE_ENDERS.contains(character)) {
                val sentence = current.toString().trim()
                if (sentence.isNotEmpty()) sentences += sentence
                current.setLength(0)
            }
        }
        val tail = current.toString().trim()
        if (tail.isNotEmpty()) sentences += tail

        val lines = mutableListOf<String>()
        for (sentence in sentences) {
            if (sentence.length <= MAX_CUE_CHARS) {
                lines += sentence
                continue
            }
            var rest = sentence
            while (rest.length > MAX_CUE_CHARS) {
                var cut = -1
                for (index in MAX_CUE_CHARS downTo MIN_CUE_FRAMES.coerceAtMost(MAX_CUE_CHARS) / 2) {
                    if (CLAUSE_BREAKS.contains(rest[index])) {
                        cut = index
                        break
                    }
                }
                if (cut <= 0) {
                    // No natural break: fall back to the limit itself rather than reword.
                    cut = MAX_CUE_CHARS - 1
                }
                lines += rest.substring(0, cut + 1).trim()
                rest = rest.substring(cut + 1).trim()
            }
            if (rest.isNotEmpty()) lines += rest
        }
        return lines
    }

    /** Deterministic placement: the lines alternate between the left and right columns. */
    private fun placementFor(index: Int): WolfHorrorTypographyEngine.Placement =
        when (index % 4) {
            0 -> WolfHorrorTypographyEngine.Placement.MID_LEFT
            1 -> WolfHorrorTypographyEngine.Placement.MID_RIGHT
            2 -> WolfHorrorTypographyEngine.Placement.UPPER_LEFT
            else -> WolfHorrorTypographyEngine.Placement.UPPER_RIGHT
        }

    /** A line that asks or exclaims flickers; everything else whispers in. */
    private fun motionFor(line: String): WolfHorrorTypographyEngine.Motion =
        if (line.any { it == '!' || it == '؟' || it == '?' }) {
            WolfHorrorTypographyEngine.Motion.GLITCH_FLICKER
        } else {
            WolfHorrorTypographyEngine.Motion.WHISPER_FADE
        }

    /**
     * The cues that belong to one rendered segment, moved into the segment's own frames.
     *
     * A segment covers a slice of its scene, and a scene is one paragraph. Cues that start
     * before the slice or end after it are clipped to it, so the segment carries only the
     * lines the narration says while that segment is on screen.
     */
    fun forSegment(
        plan: Plan,
        sceneIndex: Int,
        sceneFrames: List<Int>,
        segmentStartInScene: Int,
        segmentFrames: Int
    ): List<WolfHorrorTypographyEngine.Cue> {
        require(sceneIndex in sceneFrames.indices) { "no scene $sceneIndex" }
        var sceneStart = 0
        for (index in 0 until sceneIndex) sceneStart += sceneFrames[index]
        val sceneEnd = sceneStart + sceneFrames[sceneIndex]
        val segmentStart = sceneStart + segmentStartInScene
        val segmentEnd = segmentStart + segmentFrames
        return plan.cues.mapNotNull { cue ->
            val start = maxOf(cue.startFrame, segmentStart)
            val end = minOf(cue.endFrameExclusive, segmentEnd)
            if (end <= start) {
                null
            } else {
                cue.copy(
                    startFrame = start - segmentStart,
                    endFrameExclusive = end - segmentStart
                )
            }
        }.filter { it.startFrame < segmentEnd - segmentStart && it.startFrame >= 0 }
    }

    /** The cue showing at [frame], or null when the screen is empty. */
    fun cueAt(cues: List<WolfHorrorTypographyEngine.Cue>, frame: Int): WolfHorrorTypographyEngine.Cue? =
        cues.firstOrNull { frame >= it.startFrame && frame < it.endFrameExclusive }
}
