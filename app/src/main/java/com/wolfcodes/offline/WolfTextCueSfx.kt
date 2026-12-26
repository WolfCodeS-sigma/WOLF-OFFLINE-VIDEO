package com.wolfcodes.offline

/**
 * The sounds the film's own text makes (R-10.22).
 *
 * Every revealed line carries a typewriter under it, a creak as it lands and a whoosh as it
 * leaves, all derived from the same cues that draw the words - so the sound cannot drift from
 * the picture. The plan is pure: frames in, millisecond cues out, no Android types involved, so
 * the timing can be checked without a device.
 *
 * Levels sit under the narrator on purpose: [WolfSoundFxEngine] adds this track to the ambience
 * bed at [WolfSoundFxEngine]'s text-cue gain, and [WolfAudioMixer] ducks the whole bed again
 * under the voice.
 */
internal object WolfTextCueSfx {

    /** One click per this many non-space characters, so a long line reads as typing, not a rattle. */
    const val CLICK_EVERY_CHARS = 3

    /** A line never types for longer than this many clicks; past it the clicks would outlast it. */
    const val MAX_CLICKS_PER_CUE = 14

    /** Clicks never crowd closer than this, or they blur into one buzz. */
    const val MIN_CLICK_STEP_MS = 45

    /** How long the whoosh that ends a line runs, measured back from its last frame. */
    const val WHOOSH_MS = 550

    /** Every nth line also gets a creak as it lands: punctuation for the ear, not every line. */
    const val CREAK_EVERY = 4

    const val CLICK_GAIN = 0.42
    const val CREAK_GAIN = 0.34
    const val WHOOSH_GAIN = 0.46

    /**
     * Lays the text sounds for [cues] at [fps].
     *
     * Returns the cues in time order. An empty list for no cues or an unusable frame rate: a
     * film without text simply has no text sounds, it does not fail.
     */
    fun plan(
        cues: List<WolfHorrorTypographyEngine.Cue>,
        fps: Int
    ): List<WolfSfxTimeline.Cue> {
        if (fps !in 1..60 || cues.isEmpty()) return emptyList()
        val out = mutableListOf<WolfSfxTimeline.Cue>()
        cues.forEachIndexed { index, cue ->
            val startMs = frameToMs(cue.startFrame, fps)
            val endMs = frameToMs(cue.endFrameExclusive, fps)
            if (endMs <= startMs) return@forEachIndexed
            val characters = cue.text.count { !it.isWhitespace() }
            val clicks = if (characters <= 0) {
                1
            } else {
                ((characters + CLICK_EVERY_CHARS - 1) / CLICK_EVERY_CHARS)
                    .coerceIn(1, MAX_CLICKS_PER_CUE)
            }
            val span = endMs - startMs
            val step = (span / clicks).coerceAtLeast(MIN_CLICK_STEP_MS)
            for (click in 0 until clicks) {
                val at = startMs + click * step
                if (at >= endMs) break
                // The last click of a line is quieter: the line is settling, not starting.
                val taper = if (click == clicks - 1) 0.7 else 1.0
                out += WolfSfxTimeline.Cue(
                    effect = WolfSfxLibrary.TYPEWRITER.name,
                    startMs = at,
                    kind = WolfSfxTimeline.Kind.ONE_SHOT,
                    gain = CLICK_GAIN * taper,
                    fadeMs = 30
                )
            }
            if (index % CREAK_EVERY == 0) {
                out += WolfSfxTimeline.Cue(
                    effect = WolfSfxLibrary.DOOR_CREAK.name,
                    startMs = startMs,
                    kind = WolfSfxTimeline.Kind.ONE_SHOT,
                    gain = CREAK_GAIN,
                    fadeMs = 140
                )
            }
            val whooshAt = endMs - WHOOSH_MS
            if (whooshAt > startMs) {
                out += WolfSfxTimeline.Cue(
                    effect = WolfSfxLibrary.WHOOSH.name,
                    startMs = whooshAt,
                    kind = WolfSfxTimeline.Kind.ONE_SHOT,
                    gain = WHOOSH_GAIN,
                    fadeMs = 90
                )
            }
        }
        return out.sortedBy { it.startMs }
    }

    /**
     * Lays the sounds for a whole film.
     *
     * Each segment carries its own cues, already clipped to that segment and counted from its
     * first frame; the offset of the segment inside the film is added here, so the sound stays
     * on the frame where the word is drawn even when the same paragraph is cut across segments.
     */
    fun planFilm(
        cuesPerSegment: List<List<WolfHorrorTypographyEngine.Cue>>,
        framesPerSegment: List<Int>,
        fps: Int
    ): List<WolfSfxTimeline.Cue> {
        if (fps !in 1..60 || cuesPerSegment.isEmpty()) return emptyList()
        var startFrame = 0
        val out = mutableListOf<WolfSfxTimeline.Cue>()
        cuesPerSegment.forEachIndexed { index, cues ->
            val offsetMs = frameToMs(startFrame, fps)
            plan(cues, fps).forEach { cue -> out += cue.copy(startMs = cue.startMs + offsetMs) }
            startFrame += framesPerSegment.getOrElse(index) { 0 }
        }
        return out.sortedBy { it.startMs }
    }

    /** Frame to milliseconds, rounded down so a sound never starts before its frame. */
    fun frameToMs(frame: Int, fps: Int): Int = (frame.toLong() * 1000L / fps).toInt()
}
