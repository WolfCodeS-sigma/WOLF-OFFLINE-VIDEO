package com.wolfcodes.offline

/**
 * The film's length, taken from the voice that is actually in it (R-1.3).
 *
 * The plan carries a fixed frame count per scene, and the first delivery proved what that costs:
 * the TTS narration ended at 01:10 and the picture and the text kept going for twenty silent
 * seconds (owner's review, 28/12). A scene's length and a text cue's frames are now computed from
 * the measured length of the narration track that will be muxed, not from the MP3 the plan was
 * written against.
 *
 * Everything here is arithmetic on numbers, so it is proved in a JVM test instead of on a device.
 */
internal object WolfFilmTiming {

    /** How long the picture holds after the last word, so the film does not end on a cut word. */
    const val TAIL_MS = 600L

    /** No scene is shorter than this, however short the narration is: a scene must be seen. */
    const val MIN_SCENE_MS = 1_000L

    /** The frame count a measured narration of [narrationMs] fills, plus [tailMs]. */
    fun targetFrames(narrationMs: Long, fps: Int, tailMs: Long = TAIL_MS): Int {
        if (fps <= 0) return 0
        val totalMs = narrationMs.coerceAtLeast(0L) + tailMs.coerceAtLeast(0L)
        return (totalMs * fps / 1000L).toInt()
    }

    /**
     * The plan's scene lengths, stretched or squeezed to [targetTotal] frames.
     *
     * Each scene keeps its share of the film and its place; the rounding remainder goes to the
     * scenes with the largest fractional part, so the total is exactly [targetTotal]. A scene never
     * drops under [MIN_SCENE_MS] - if the narration is too short for that, the film is longer than
     * the voice rather than unwatchable.
     */
    fun scaleFrames(frames: List<Int>, targetTotal: Int, fps: Int): List<Int> {
        if (frames.isEmpty()) return frames
        val minimum = if (fps > 0) (MIN_SCENE_MS * fps / 1000L).toInt().coerceAtLeast(1) else 1
        val floor = (minimum * frames.size).coerceAtMost(targetTotal)
        val target = targetTotal.coerceAtLeast(floor)
        val sum = frames.sum().coerceAtLeast(1)
        val exact = frames.map { it.toDouble() * target / sum }
        val base = exact.map { it.toInt().coerceAtLeast(minimum) }.toMutableList()
        var remainder = target - base.sum()
        if (remainder > 0) {
            val order = exact.indices.sortedByDescending { exact[it] - exact[it].toInt() }
            var index = 0
            while (remainder > 0) {
                base[order[index % order.size]] += 1
                remainder -= 1
                index += 1
            }
        } else if (remainder < 0) {
            // Shrink the longest scenes first, never below the minimum.
            val order = exact.indices.sortedByDescending { base[it] }
            var index = 0
            while (remainder < 0 && index < order.size * 8) {
                val slot = order[index % order.size]
                if (base[slot] > minimum) {
                    base[slot] -= 1
                    remainder += 1
                }
                index += 1
            }
        }
        return base.toList()
    }

    /** A cue's frames, moved to the scene's new length so the words stay on the picture. */
    fun rescaleCues(
        cues: List<WolfHorrorTypographyEngine.Cue>,
        fromFrames: Int,
        toFrames: Int
    ): List<WolfHorrorTypographyEngine.Cue> {
        if (cues.isEmpty() || fromFrames <= 0 || toFrames <= 0) return cues
        val ratio = toFrames.toDouble() / fromFrames
        return cues.map { cue ->
            val start = (cue.startFrame * ratio).toInt().coerceIn(0, (toFrames - 1).coerceAtLeast(0))
            val end = (cue.endFrameExclusive * ratio).toInt().coerceIn(start + 1, toFrames)
            cue.copy(startFrame = start, endFrameExclusive = end)
        }
    }
}
