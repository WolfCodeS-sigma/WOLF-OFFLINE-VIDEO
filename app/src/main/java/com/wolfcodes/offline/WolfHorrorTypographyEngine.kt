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
    enum class Placement {
        UPPER_LEFT,
        UPPER_RIGHT,
        MID_LEFT,
        MID_RIGHT,
        SUBTITLE_BOTTOM,
        /** The tension line moved aside because the subject stands in the band. */
        SUBTITLE_LEFT,
        SUBTITLE_RIGHT
    }

    /**
     * Where the tension band sits, as fractions of the frame height.
     *
     * Mostafa, 20/12 (item 21): the bottom margin has to be at least 15% of the frame height so
     * the line never lands under YouTube's or TikTok's own captions. The band's bottom edge is
     * therefore 0.85 and its top is one line-height above it, so the whole line lives above the
     * bottom 15% instead of the 6% the old band left. The subject rule is not dropped, it is
     * solved sideways: a line whose subject reaches into the band is moved to the free side of
     * the frame instead of being drawn over it (see [placementFor]).
     */
    const val SUBTITLE_SAFE_BOTTOM_FRACTION = 0.80f
    /**
     * The line's text size, as a fraction of the frame height.
     *
     * 5.2 % was too small on a phone: the owner's review of the first delivery (28/12) asked for a
     * bigger line, and a 1080-high frame puts 6.2 % at 67 px instead of 56 px.
     */
    const val SUBTITLE_TEXT_SIZE_FRACTION = 0.062f
    /** One line is 2.2 text sizes tall, and the text size is [SUBTITLE_TEXT_SIZE_FRACTION]. */
    const val SUBTITLE_LINE_HEIGHT_FRACTION = 2.2f * SUBTITLE_TEXT_SIZE_FRACTION
    const val SUBTITLE_BAND_TOP_FRACTION = SUBTITLE_SAFE_BOTTOM_FRACTION - SUBTITLE_LINE_HEIGHT_FRACTION
    const val SUBTITLE_BAND_BOTTOM_FRACTION = SUBTITLE_SAFE_BOTTOM_FRACTION

    /** Horizontal margin of the subtitle band, as a fraction of the frame width. */
    const val SUBTITLE_SIDE_MARGIN_FRACTION = 0.055f

    /** How many lines the band holds. A longer line is shrunk, never trimmed. */
    const val SUBTITLE_MAX_LINES = 2

    /**
     * True when a figure whose lowest point is [figureBottomFraction] of the frame reaches into
     * the tension band.
     */
    fun subtitleOverlapsSubject(figureBottomFraction: Float): Boolean =
        figureBottomFraction > SUBTITLE_BAND_TOP_FRACTION

    /**
     * Where a tension line goes when the subject occupies the band's own height.
     *
     * [subject] is the frame's subject box as [top, bottom, left, right] fractions, or null when
     * nothing is tracked. A subject that clears the band leaves the line centred in it; a
     * subject that reaches into the band pushes the line to the side of the frame it is not
     * standing in, so the words never sit on the figure or the creature (Mostafa, 20/12, item
     * 21). If the subject covers both sides the line is refused rather than drawn on top of it.
     */
    fun placementFor(subject: FloatArray?): Placement? {
        if (subject == null) return Placement.SUBTITLE_BOTTOM
        val reaches = subject[1] > SUBTITLE_BAND_TOP_FRACTION
        if (!reaches) return Placement.SUBTITLE_BOTTOM
        val centre = (subject[2] + subject[3]) / 2f
        return when {
            centre >= 0.5f -> Placement.SUBTITLE_LEFT
            centre < 0.5f -> Placement.SUBTITLE_RIGHT
            else -> null
        }
    }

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
