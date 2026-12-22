package com.wolfcodes.offline

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The automated quality gate (9.11): a valid MP4 of a black rectangle must not pass.
 */
class WolfShotQualityGateTest {

    private fun manifest(
        frames: Int = 60,
        rendered: Int = 60,
        width: Int = 1920,
        height: Int = 1080,
        fps: Int = 24,
        boxes: String = "[[0.53,0.86,0.61,0.74],[0.53,0.86,0.55,0.69],[0.53,0.86,0.48,0.62]]",
        camera: String = "push-in",
        audio: String = "sound-effect"
    ) = """
        {"frame_count":$frames,"rendered_frames":$rendered,"width":$width,"height":$height,
         "fps":$fps,"character_boxes":$boxes,"applied_camera_movement":"$camera",
         "audio_channel":"$audio"}
    """.trimIndent()

    @Test
    fun aGoodShotPasses() {
        val verdict = WolfShotQualityGate.evaluate(manifest())
        assertTrue(verdict.issues.joinToString("; "), verdict.passed)
    }

    @Test
    fun aShotThatDroppedFramesFails() {
        val verdict = WolfShotQualityGate.evaluate(manifest(rendered = 40))
        assertFalse(verdict.passed)
    }

    @Test
    fun aShotWithNoFigureBoundsFails() {
        val verdict = WolfShotQualityGate.evaluate(manifest(boxes = "[]"))
        assertFalse(verdict.passed)
    }

    @Test
    fun aFigureThatLeavesTheFrameFails() {
        val verdict = WolfShotQualityGate.evaluate(manifest(boxes = "[[0.5,0.9,0.0,0.2],[0.5,0.9,0.1,0.3]]"))
        assertFalse(verdict.passed)
        assertTrue(verdict.issues.any { it.contains("خرجت") })
    }

    @Test
    fun aStillWithNoCameraMoveFails() {
        val verdict = WolfShotQualityGate.evaluate(
            manifest(boxes = "[[0.5,0.9,0.6,0.7],[0.5,0.9,0.6,0.7]]", camera = "")
        )
        assertFalse(verdict.passed)
    }

    @Test
    fun theWrongFormatFails() {
        assertFalse(WolfShotQualityGate.evaluate(manifest(width = 1080, height = 1920)).passed)
        assertFalse(WolfShotQualityGate.evaluate(manifest(fps = 30)).passed)
    }

    @Test
    fun aMusicChannelFails() {
        assertFalse(WolfShotQualityGate.evaluate(manifest(audio = "music")).passed)
    }

    @Test
    fun anInvalidManifestFails() {
        assertFalse(WolfShotQualityGate.evaluate("not json").passed)
    }
}
