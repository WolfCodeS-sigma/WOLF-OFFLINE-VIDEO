package com.wolfcodes.offline

import kotlin.math.max
import kotlin.math.min

/**
 * The shot's walk, frame by frame: where the figure stands, which part of the walk clip it is
 * playing, and how far it has blended into the standing pose.
 *
 * Why this is a separate object: the shot used to clamp the figure's travel at a mark and keep
 * sampling the clip by wall-clock time, so the legs walked on the spot for the rest of the
 * take (place-04: the mark is reached 0.72 s into a 2 s shot, so 30 of 48 frames were a figure
 * walking without going anywhere). The clip has no stand pose of its own, so the stop is a
 * cross-fade into the walk's own double-support frame, held for the rest of the shot.
 *
 * Everything here is arithmetic with no Filament types, so the stop can be checked on the JVM
 * instead of by watching a render.
 */
object WolfWalkTimeline {

    /**
     * How long the walk takes to settle into the stand. R-5.11 allows a transition of 0-400 ms
     * between an entity's phases; 350 ms keeps the last step inside that window and still
     * reads as a stop rather than a freeze.
     */
    const val STOP_BLEND_SECONDS = 0.35

    enum class Phase { WALK, STOP, STAND }

    /**
     * One frame of the shot's motion.
     *
     * [figureX] is where the figure's root sits in the room, [clipTime] is the walk clip's own
     * time, and [standWeight] is the share of the standing pose in the cross-fade: 0 is a pure
     * walk, 1 is fully standing.
     */
    data class Motion(
        val figureX: Double,
        val clipTime: Float,
        val standWeight: Float,
        val phase: Phase
    ) {
        /** True while the legs are still taking steps. */
        val walking: Boolean get() = phase != Phase.STAND
    }

    /**
     * Where the figure stops.
     *
     * The mark has to stay short of the entity (staging rule: the figure ends inside the
     * entity's eyeline instead of walking past it) and inside the room, and it can never be
     * behind where the figure started - a place too small to hold the walk leaves the figure
     * standing instead of stepping backwards.
     */
    fun stopMark(startX: Double, wallLimit: Double, preferredMark: Double): Double =
        max(startX, min(preferredMark, wallLimit))

    /** How long the constant-speed part of the walk lasts, in seconds. */
    fun walkSeconds(startX: Double, stopX: Double, walkSpeed: Double): Double =
        if (stopX <= startX || walkSpeed <= 0.0) 0.0 else (stopX - startX) / walkSpeed

    /**
     * The figure's motion [seconds] into the shot.
     *
     * The walk runs at the clip's own stance speed until the last step, then eases onto the
     * mark over [STOP_BLEND_SECONDS] while the standing pose takes over. From the mark on, the
     * clip time is frozen: the legs stop working instead of walking in place.
     */
    fun motionAt(
        seconds: Double,
        startX: Double,
        stopX: Double,
        walkSpeed: Double,
        clipDuration: Float
    ): Motion {
        val walk = walkSeconds(startX, stopX, walkSpeed)
        val clip = if (clipDuration > 0f) clipDuration.toDouble() else 0.0
        fun clipAt(time: Double): Float =
            if (clip > 0.0) (time % clip).toFloat() else 0f

        if (walk <= 0.0) {
            return Motion(stopX, 0f, 1f, Phase.STAND)
        }
        val blendStart = max(0.0, walk - STOP_BLEND_SECONDS)
        return when {
            seconds <= blendStart -> {
                Motion(startX + walkSpeed * seconds, clipAt(seconds), 0f, Phase.WALK)
            }

            seconds < walk -> {
                // Ease out: the last step keeps its momentum and settles exactly on the mark,
                // where the constant-speed walk would have arrived.
                val u = ((seconds - blendStart) / STOP_BLEND_SECONDS).coerceIn(0.0, 1.0)
                val eased = 1.0 - (1.0 - u) * (1.0 - u)
                Motion(
                    startX + walkSpeed * (blendStart + STOP_BLEND_SECONDS * eased),
                    clipAt(seconds),
                    smoothstep(u),
                    Phase.STOP
                )
            }

            else -> {
                Motion(stopX, clipAt(walk), 1f, Phase.STAND)
            }
        }
    }

    /** 0 at the start of the blend, 1 at its end, with zero slope at both ends. */
    fun smoothstep(u: Double): Float {
        val t = u.coerceIn(0.0, 1.0)
        return (t * t * (3.0 - 2.0 * t)).toFloat()
    }
}
