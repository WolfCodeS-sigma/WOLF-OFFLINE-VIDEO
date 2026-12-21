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
        val phase: Phase,
        /** How far into the standing clip this frame is, in seconds. */
        val standTime: Float = 0f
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
    fun stopMark(startX: Double, wallLimit: Double, preferredMark: Double): Double {
        // The mark is the shorter of the preferred travel and the room's own width.
        //
        // It used to be `max(startX, min(preferredMark, wallLimit))`, with preferredMark an
        // absolute x of -0.85. In a place whose start is already past that x - place-03 at
        // radius 2.0 starts at -1.0, place-07 at radius 1.5 starts at -0.75 - the mark clamped
        // to the start, so the narrator did not walk at all: run 79 rendered 207 frames of a
        // standing figure and the framing gate's own self-test caught it. The mark is now a
        // distance from the start, so every room gets the walk it has room for.
        val room = (wallLimit - startX).coerceAtLeast(0.0)
        val wanted = minOf(PREFERRED_TRAVEL_METRES, room)
        return startX + wanted
    }

    /**
     * How far the narrator walks when the room is wide enough for it.
     *
     * 1.40 m, not the 2.65 m the seven-metre street happened to allow: the walk has to end in
     * the room, not against its far wall. Run 81 walked the narrator to the wall and he came
     * back standing inside the cupboard - the framing gate saw a whole figure in the frame and
     * the frame showed a torso behind a block. One and a half steps is a shot; the width of the
     * room is a walk that ends in the furniture.
     */
    const val PREFERRED_TRAVEL_METRES = 1.40

    /**
     * How far the body travels while it brakes to a stop.
     *
     * A stop that keeps the walk's speed at its first instant and reaches zero at its last one
     * covers half the distance the same time would cover at full speed. That distance is what
     * the constant-speed part of the walk has to leave for the stop - braking later would need
     * a burst of speed first, which is a hitch, not a stop.
     */
    fun brakingDistance(walkSpeed: Double): Double =
        if (walkSpeed <= 0.0) 0.0 else walkSpeed * STOP_BLEND_SECONDS / 2.0

    /** When the walk reaches the mark: the constant part plus the stop, in seconds. */
    fun walkSeconds(startX: Double, stopX: Double, walkSpeed: Double): Double {
        val distance = stopX - startX
        if (distance <= 0.0 || walkSpeed <= 0.0) return 0.0
        val braking = min(distance, brakingDistance(walkSpeed))
        val constant = (distance - braking) / walkSpeed
        val blend = if (braking >= distance) 2.0 * distance / walkSpeed else STOP_BLEND_SECONDS
        return constant + blend
    }

    /**
     * The figure's motion [seconds] into the shot.
     *
     * The walk runs at the clip's own stance speed, then brakes linearly to zero so the last
     * step settles exactly on the mark while the standing clip takes over. From the mark on the
     * walk's clip time is frozen: the legs stop working instead of walking in place. The
     * standing clip, meanwhile, starts running at [Motion.standTime] so the stance is alive.
     */
    fun motionAt(
        seconds: Double,
        startX: Double,
        stopX: Double,
        walkSpeed: Double,
        clipDuration: Float
    ): Motion {
        val distance = stopX - startX
        val clip = if (clipDuration > 0f) clipDuration.toDouble() else 0.0
        fun clipAt(time: Double): Float =
            if (clip > 0.0) (time % clip).toFloat() else 0f

        if (distance <= 0.0 || walkSpeed <= 0.0) {
            // No room to walk: the figure stands for the whole shot, and the standing clip runs
            // from the first frame rather than holding a single frame of it.
            return Motion(stopX, 0f, 1f, Phase.STAND, seconds.toFloat())
        }
        val braking = min(distance, brakingDistance(walkSpeed))
        val constantTime = (distance - braking) / walkSpeed
        val blendTime = if (braking >= distance) 2.0 * distance / walkSpeed else STOP_BLEND_SECONDS
        val arrival = constantTime + blendTime
        return when {
            seconds <= constantTime -> {
                Motion(startX + walkSpeed * seconds, clipAt(seconds), 0f, Phase.WALK, 0f)
            }

            seconds < arrival -> {
                // Speed falls linearly from the walk's to zero, so the distance fraction is
                // 2u - u^2: no step change in speed at either end of the stop.
                val u = ((seconds - constantTime) / blendTime).coerceIn(0.0, 1.0)
                val eased = 2.0 * u - u * u
                Motion(
                    startX + walkSpeed * constantTime + braking * eased,
                    clipAt(seconds),
                    smoothstep(u),
                    Phase.STOP,
                    (seconds - constantTime).toFloat()
                )
            }

            else -> {
                // The standing clip keeps running after the blend ends: the figure breathes and
                // shifts its weight on the spot instead of freezing on the frame it landed on.
                Motion(stopX, clipAt(arrival), 1f, Phase.STAND, (seconds - constantTime).toFloat())
            }
        }
    }

    /** 0 at the start of the blend, 1 at its end, with zero slope at both ends. */
    fun smoothstep(u: Double): Float {
        val t = u.coerceIn(0.0, 1.0)
        return (t * t * (3.0 - 2.0 * t)).toFloat()
    }
}
