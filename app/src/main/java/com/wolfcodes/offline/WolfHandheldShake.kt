package com.wolfcodes.offline

/**
 * The handheld camera's micro-shake (R-21.6).
 *
 * A shot that sits on a mathematically perfect dolly reads as computer graphics however good the
 * light is. This adds the smallest amount of hand: a few millimetres of drift on two axes, at two
 * different slow rates, so the frame breathes without ever looking like a camera operator is
 * drunk. It is a function of the frame and nothing else - no clock, no random seed - so the same
 * frame is the same position in every render, which is what keeps a re-render comparable.
 *
 * Pure arithmetic, checked in a JVM test.
 */
internal object WolfHandheldShake {

    /** The largest the camera drifts, in metres: 8 mm, about the width of a fingernail. */
    const val AMPLITUDE_METRES = 0.008

    /** Two slow rates in cycles per second, deliberately not multiples of each other. */
    const val RATE_X_HZ = 0.31
    const val RATE_Y_HZ = 0.23

    /** How far the frame yaws with the drift, in degrees: a tenth of a degree is invisible alone. */
    const val YAW_DEGREES = 0.10

    /** The lateral drift at [frameIndex], in metres, on X and Y. */
    fun offsetMetres(frameIndex: Int, fps: Int): FloatArray {
        if (fps <= 0) return floatArrayOf(0f, 0f)
        val seconds = frameIndex.toDouble() / fps.toDouble()
        val x = AMPLITUDE_METRES * kotlin.math.sin(2.0 * Math.PI * RATE_X_HZ * seconds)
        val y = AMPLITUDE_METRES * 0.6 * kotlin.math.sin(2.0 * Math.PI * RATE_Y_HZ * seconds + 1.1)
        return floatArrayOf(x.toFloat(), y.toFloat())
    }

    /** The yaw the drift implies, in degrees, so the shake is a camera move and not a slide. */
    fun yawDegrees(frameIndex: Int, fps: Int): Float {
        if (fps <= 0) return 0f
        val seconds = frameIndex.toDouble() / fps.toDouble()
        return (YAW_DEGREES * kotlin.math.sin(2.0 * Math.PI * RATE_X_HZ * seconds + 0.7)).toFloat()
    }
}
