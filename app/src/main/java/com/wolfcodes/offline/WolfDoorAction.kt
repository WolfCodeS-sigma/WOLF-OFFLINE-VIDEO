package com.wolfcodes.offline

/**
 * The wooden door leaf's opening, baked frame by frame (Mostafa, 26/12).
 *
 * The door in the room is a box with a handle and no hinge: it stands shut for the whole shot,
 * which is why «الباب الخشب بيتفتح لوحده» is read by the narrator and never seen. This bakes the
 * opening into the shot's own clock - no physics, no random numbers, the same angle for the same
 * frame every render - so the leaf swings open once, slowly, while the creak that belongs to it
 * lands at the frame it starts moving.
 *
 * Pure arithmetic: the curve is checked in a JVM test, not by watching a render.
 */
internal object WolfDoorAction {

    /** The plan asks for the action with this word; anything else leaves the door shut. */
    const val OPEN = "open"

    /** How long the leaf takes to swing, in frames at 24 fps: 40 frames is 1.7 s. */
    const val OPEN_FRAMES = 40

    /** How far it opens. Past 70 degrees the leaf hides the room behind it. */
    const val MAX_ANGLE_DEGREES = 66.0

    /**
     * Where in the shot the leaf starts moving, as a fraction of its length.
     *
     * The line that says the door opens arrives a little after the shot starts, so the leaf
     * follows the words instead of opening before them.
     */
    const val START_FRACTION = 0.35

    /** The frame the leaf starts moving on, inside a shot of [segmentFrames]. */
    fun startFrame(segmentFrames: Int): Int {
        if (segmentFrames <= 0) return 0
        val latest = (segmentFrames - OPEN_FRAMES).coerceAtLeast(0)
        return (segmentFrames * START_FRACTION).toInt().coerceIn(0, latest)
    }

    /**
     * The leaf's angle on [frameIndex], in degrees, measured from shut.
     *
     * Smoothstep, so the leaf leaves the jamb and arrives at its stop without a jerk: the first
     * frames are a slow give, the middle is the swing, and the last frames settle.
     */
    fun angleDegrees(frameIndex: Int, startFrame: Int, openFrames: Int = OPEN_FRAMES): Double {
        if (openFrames <= 0) return MAX_ANGLE_DEGREES
        val travelled = ((frameIndex - startFrame).toDouble() / openFrames).coerceIn(0.0, 1.0)
        val eased = travelled * travelled * (3.0 - 2.0 * travelled)
        return MAX_ANGLE_DEGREES * eased
    }

    /** When the creak starts, in milliseconds from the shot's start. */
    fun creakStartMs(startFrame: Int, fps: Int): Int {
        if (fps <= 0) return 0
        return (startFrame.toLong() * 1000L / fps).toInt()
    }

    /** True when the plan's own word asks for the action. */
    fun requested(action: String): Boolean = action.trim().equals(OPEN, ignoreCase = true)
}
