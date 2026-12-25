package com.wolfcodes.offline

/**
 * The shot's small motions: the figure's idle and the camera's drift.
 *
 * Both are pure functions of the shot's clock so they can be checked on the JVM without a
 * device, and both are always moving: the stand clip in the character GLB is a pose, and a
 * camera that only pushes in stands still once it reaches its mark. The demo film showed the
 * interior as a still photograph for fifteen seconds because of exactly that (Mostafa, 25/12).
 */
internal object WolfShotMotion {

    /** The figure's breath, weight shift and turn. */
    const val IDLE_BOB_METRES = 0.008
    const val IDLE_SWAY_METRES = 0.012
    const val IDLE_YAW_RADIANS = 0.12
    const val IDLE_BREATH_SECONDS = 3.6
    const val IDLE_SWAY_SECONDS = 5.2
    const val IDLE_TURN_SECONDS = 7.5

    /** The camera's drift on top of the solved move, in metres. */
    const val CAMERA_DRIFT_METRES = 0.055
    const val CAMERA_DRIFT_LIFT_METRES = 0.022

    /**
     * The figure's idle for a shot [seconds] in: vertical breath, lateral weight shift, yaw.
     *
     * Three different periods, so the body never settles into a held pose and no frame of the
     * shot is a repeat of an earlier one.
     */
    fun idlePose(seconds: Double): FloatArray {
        val t = seconds.coerceAtLeast(0.0)
        // The breath only ever lifts the body, and it stays inside the framing gate's 1 cm
        // contact tolerance: a bob that swings below zero pushes the feet through the floor
        // (128 frames of 540 in run 51820846103), and one that lifts more than a centimetre
        // takes the feet off the ground (276 frames in run 51825549203). Eight millimetres of
        // raised cosine keeps every frame on the floor while the turn below carries the visible
        // part of the idle.
        val bob = (IDLE_BOB_METRES * 0.5 * (1.0 - kotlin.math.cos(t * 2.0 * Math.PI / IDLE_BREATH_SECONDS))).toFloat()
        val sway = (IDLE_SWAY_METRES * kotlin.math.sin(t * 2.0 * Math.PI / IDLE_SWAY_SECONDS)).toFloat()
        val yaw = (IDLE_YAW_RADIANS * kotlin.math.sin(t * 2.0 * Math.PI / IDLE_TURN_SECONDS)).toFloat()
        return floatArrayOf(bob, sway, yaw)
    }

    /**
     * The camera's own drift for a shot [progress] of 0..1: x, y and z offsets in metres.
     *
     * Centimetres, not metres: this is breathing room, not a second move. The last frame is
     * never the first one, and no frame holds still.
     */
    fun cameraDrift(progress: Float): FloatArray {
        val p = progress.coerceIn(0f, 1f).toDouble()
        val x = CAMERA_DRIFT_METRES * kotlin.math.sin(p * 2.0 * Math.PI)
        val y = CAMERA_DRIFT_LIFT_METRES * kotlin.math.sin(p * 3.0 * Math.PI + 0.7)
        val z = CAMERA_DRIFT_METRES * 0.6 * kotlin.math.sin(p * Math.PI)
        return floatArrayOf(x.toFloat(), y.toFloat(), z.toFloat())
    }
}
