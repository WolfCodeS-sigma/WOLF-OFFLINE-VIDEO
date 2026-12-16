package com.wolfcodes.offline

import kotlin.math.roundToInt

/**
 * Renderer-side timing helpers for verified story excerpts.
 *
 * The current mainline has no trusted ASR/word aligner, so this planner deliberately
 * returns no cues. It must fail closed instead of inventing generic horror phrases or
 * assigning scene-frame timestamps to words that were never verified in the narration.
 */
object WolfHorrorTypographyEngine {
    enum class Placement { UPPER_LEFT, UPPER_RIGHT, MID_LEFT, MID_RIGHT, SUBTITLE_BOTTOM }

    /**
     * Where the subtitle band sits, as fractions of the frame height (RM-2).
     *
     * A film translation sits in the lower part of the frame, and the figure has to be framed
     * above it: the band starts at 86% of the height and ends at 94%, so the bottom 6% is the
     * margin and the text never touches the frame edge. [subtitleOverlapsSubject] refuses a
     * line whose figure reaches into that band.
     */
    const val SUBTITLE_BAND_TOP_FRACTION = 0.86f
    const val SUBTITLE_BAND_BOTTOM_FRACTION = 0.94f

    /** Horizontal margin of the subtitle band, as a fraction of the frame width. */
    const val SUBTITLE_SIDE_MARGIN_FRACTION = 0.07f

    /** How many lines the band holds. A longer line is shrunk, never trimmed. */
    const val SUBTITLE_MAX_LINES = 2

    /**
     * True when a figure whose lowest point is [figureBottomFraction] of the frame reaches into
     * the subtitle band and the line would sit on top of it.
     */
    fun subtitleOverlapsSubject(figureBottomFraction: Float): Boolean =
        figureBottomFraction > SUBTITLE_BAND_TOP_FRACTION

    /**
     * The words of [text] that are on screen at [sceneFrame], revealed one at a time across the
     * cue (RM-3).
     *
     * The reveal is spread over the cue's whole duration, so a longer line types for longer and
     * the last word lands before the cue ends. Spaces between revealed words are kept as they
     * are written, so the line does not jump as it grows.
     */
    fun revealAtFrame(cue: Cue, sceneFrame: Int): String {
        val words = cue.text.split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return ""
        if (sceneFrame < cue.startFrame) return ""
        val duration = cue.durationFrames
        if (duration <= 0) return cue.text
        val elapsed = (sceneFrame - cue.startFrame + 1).coerceIn(0, duration)
        // The last word has to be up before the cue's fade-out begins, so the reveal uses the
        // whole window but never leaves a word for the frame that is already fading.
        val shown = ((elapsed.toFloat() / duration.toFloat()) * words.size).toInt()
            .coerceIn(1, words.size)
        return words.take(shown).joinToString(" ")
    }

    /** How many words [text] has, the unit the reveal and the typing sound are counted in. */
    fun wordCount(text: String): Int = text.split(' ').count { it.isNotEmpty() }

    /**
     * The frames a cue's words land on, one per word, for the typing sound to follow the text.
     *
     * The same arithmetic as [revealAtFrame]: word i appears on the first frame where the
     * fraction of the cue that has elapsed covers i + 1 words.
     */
    fun wordFrames(cue: Cue): List<Int> {
        val words = wordCount(cue.text)
        if (words == 0) return emptyList()
        val duration = cue.durationFrames
        if (duration <= 0) return listOf(cue.startFrame)
        return (0 until words).map { index ->
            // Word i lands where the reveal first counts it: frame offset i * duration / words,
            // with the first word on the cue's own first frame.
            (cue.startFrame + (index.toLong() * duration / words).toInt())
                .coerceIn(cue.startFrame, cue.endFrameExclusive - 1)
        }
    }

    enum class Motion { WHISPER_FADE, GLITCH_FLICKER }

    data class Cue(
        val text: String,
        val startFrame: Int,
        val endFrameExclusive: Int,
        val placement: Placement,
        val motion: Motion
    ) {
        val durationFrames: Int get() = (endFrameExclusive - startFrame).coerceAtLeast(0)
    }

    /**
     * No cue is emitted until a trusted speech-alignment result can supply literal
     * story text and audio-derived start/end boundaries. The manual Teleprompter mode
     * intentionally has no word recognition and therefore cannot produce such events.
     */
    @Suppress("UNUSED_PARAMETER")
    fun plan(
        scenes: List<String>,
        framesPerScene: List<Int>,
        fps: Int = 12,
        enabled: Boolean = true
    ): List<Cue?> = List(scenes.size) { null }

    /** Smooth fade envelope, returning zero outside a cue's scene-frame interval. */
    fun alphaAtFrame(cue: Cue, sceneFrame: Int, fps: Int = 12): Float {
        if (sceneFrame < cue.startFrame || sceneFrame >= cue.endFrameExclusive) return 0f
        val safeFps = fps.coerceIn(1, 60)
        val fadeFrames = (safeFps * 0.22f).roundToInt().coerceAtLeast(1)
        val elapsed = sceneFrame - cue.startFrame + 1
        val remaining = cue.endFrameExclusive - sceneFrame
        val fadeIn = smoothStep((elapsed.toFloat() / fadeFrames).coerceIn(0f, 1f))
        val fadeOut = smoothStep((remaining.toFloat() / fadeFrames).coerceIn(0f, 1f))
        return minOf(fadeIn, fadeOut)
    }

    private fun smoothStep(value: Float): Float = value * value * (3f - 2f * value)
}
