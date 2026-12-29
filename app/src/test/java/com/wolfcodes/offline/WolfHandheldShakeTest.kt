package com.wolfcodes.offline

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R-21.6: the handheld shake is small, slow, and the same on every render.
 */
class WolfHandheldShakeTest {

    @Test
    fun `the drift never leaves its amplitude`() {
        for (frame in 0 until 540) {
            val offset = WolfHandheldShake.offsetMetres(frame, 24)
            assertTrue(
                "frame $frame drifts ${offset[0]} m on X",
                abs(offset[0]) <= WolfHandheldShake.AMPLITUDE_METRES + 1e-6f
            )
            assertTrue(
                "frame $frame drifts ${offset[1]} m on Y",
                abs(offset[1]) <= WolfHandheldShake.AMPLITUDE_METRES + 1e-6f
            )
        }
    }

    @Test
    fun `the same frame is the same position`() {
        assertEquals(WolfHandheldShake.offsetMetres(120, 24)[0], WolfHandheldShake.offsetMetres(120, 24)[0], 0f)
        assertEquals(WolfHandheldShake.yawDegrees(120, 24), WolfHandheldShake.yawDegrees(120, 24), 0f)
    }

    @Test
    fun `it moves between frames instead of standing still`() {
        val a = WolfHandheldShake.offsetMetres(0, 24)[0]
        val b = WolfHandheldShake.offsetMetres(12, 24)[0]
        assertTrue("half a second apart the camera has moved", abs(a - b) > 1e-4f)
    }

    @Test
    fun `a frame rate of zero does not divide by zero`() {
        assertEquals(0f, WolfHandheldShake.offsetMetres(10, 0)[0], 0f)
        assertEquals(0f, WolfHandheldShake.yawDegrees(10, 0), 0f)
    }
}
