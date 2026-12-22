package com.wolfcodes.offline

/**
 * How a cue sits on the shot's timeline (item 9.10, the timing half).
 *
 * The owner's note is the specification: a continuous effect (rain, wind, heartbeat) has to fill the
 * scene it belongs to - generated or repeated seamlessly, with a crossfade rather than a cut - and a
 * one-shot effect (thunder, a creaking door, footsteps) has to land on its own moment and be faded in
 * and out so it never starts or stops with a click. Narration ducking is the mixer's job, not this
 * file's: this decides where the sound is, the mixer decides how loud it is under the voice.
 */
internal object WolfSfxTimeline {

    enum class Kind {
        /** Fills the whole scene: looped with a crossfade so the seam is inaudible. */
        CONTINUOUS,

        /** One moment in the scene: faded in and out over [Cue.fadeMs]. */
        ONE_SHOT
    }

    /** One sound on the shot's timeline. */
    data class Cue(
        val effect: String,
        val startMs: Int,
        val kind: Kind,
        val gain: Double = 1.0,
        val fadeMs: Int = 300
    )

    /** The crossfade used when a continuous effect wraps around, long enough to hide the seam. */
    const val LOOP_CROSSFADE_MS = 400

    /** Renders [cues] into one interleaved stereo track exactly [durationMs] long. */
    fun render(cues: List<Cue>, durationMs: Int, sampleRate: Int = WolfSfxSynth.SAMPLE_RATE): FloatArray {
        val frames = (durationMs.toLong() * sampleRate / 1000L).toInt().coerceAtLeast(1)
        val track = FloatArray(frames * 2)
        cues.forEach { cue ->
            val recipe = WolfSfxLibrary.byName(cue.effect) ?: return@forEach
            val samples = WolfSfxSynth.render(recipe)
            when (cue.kind) {
                Kind.CONTINUOUS -> layLooped(track, samples, cue, sampleRate)
                Kind.ONE_SHOT -> layFaded(track, samples, cue, sampleRate)
            }
        }
        limit(track, 0.9)
        return track
    }

    /**
     * Lays a continuous effect from its start to the end of the shot, looping it and crossfading
     * every wrap so the repeat is not audible as a repeat.
     */
    fun layLooped(into: FloatArray, samples: FloatArray, cue: Cue, sampleRate: Int) {
        val frames = into.size / 2
        val sourceFrames = samples.size / 2
        if (sourceFrames <= 0) return
        val start = (cue.startMs.toLong() * sampleRate / 1000L).toInt().coerceAtLeast(0)
        val crossfade = (LOOP_CROSSFADE_MS.toLong() * sampleRate / 1000L).toInt()
            .coerceAtMost(sourceFrames / 2)
        var frame = start
        var loopIndex = 0
        while (frame < frames) {
            val position = loopIndex % sourceFrames
            val value = samples[position * 2]
            val valueRight = samples[position * 2 + 1]
            // The first crossfade frames of every repeat after the first fade the new loop in over
            // the tail of the previous one, which is what makes the join seamless.
            val loopNumber = loopIndex / sourceFrames
            val weight = if (loopNumber > 0 && position < crossfade) {
                position.toDouble() / crossfade
            } else {
                1.0
            }
            into[frame * 2] += (value * cue.gain * weight).toFloat()
            into[frame * 2 + 1] += (valueRight * cue.gain * weight).toFloat()
            frame += 1
            loopIndex += 1
        }
    }

    /** Lays a one-shot effect at its moment, with a fade in and a fade out. */
    fun layFaded(into: FloatArray, samples: FloatArray, cue: Cue, sampleRate: Int) {
        val frames = into.size / 2
        val sourceFrames = samples.size / 2
        val start = (cue.startMs.toLong() * sampleRate / 1000L).toInt()
        val fade = (cue.fadeMs.toLong() * sampleRate / 1000L).toInt().coerceAtLeast(1)
        for (index in 0 until sourceFrames) {
            val target = start + index
            if (target < 0) continue
            if (target >= frames) break
            val inWeight = (index.toDouble() / fade).coerceAtMost(1.0)
            val outWeight = ((sourceFrames - index).toDouble() / fade).coerceAtMost(1.0)
            val weight = inWeight * outWeight
            into[target * 2] += (samples[index * 2] * cue.gain * weight).toFloat()
            into[target * 2 + 1] += (samples[index * 2 + 1] * cue.gain * weight).toFloat()
        }
    }

    private fun limit(track: FloatArray, ceiling: Double) {
        var peak = 0.0
        for (value in track) peak = maxOf(peak, kotlin.math.abs(value.toDouble()))
        if (peak <= ceiling) return
        val scale = ceiling / peak
        for (index in track.indices) track[index] = (track[index] * scale).toFloat()
    }
}
