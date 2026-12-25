package com.wolfcodes.offline

import java.nio.ByteBuffer
import kotlin.math.sqrt

/**
 * The 2.5D grade: edge darkening, grain and flicker, composited into the frame the renderer
 * read back (item 6, Mostafa 20/12).
 *
 * It runs on the same bytes the text overlay runs on - the renderer's RGBA read-back, before
 * the encoder sees them - so the film costs one more pass over the frame and no second render.
 * Everything here is deterministic: the grain is a hash of the pixel and the frame number, so
 * two renders of the same shot are byte-identical, and the flicker is a sine of the frame.
 *
 * The snap zoom is not here. It is a lens move, so it is done on the camera
 * (WolfFilamentShotRenderer.applyPeakZoom) where it costs nothing at all; a resample of two
 * million pixels per frame to fake it would be the expensive way to do the same thing.
 */
class WolfFrameGrade(private val width: Int, private val height: Int) {

    /** One multiplier per pixel, precomputed once: dark at the edges, 1 in the middle. */
    private val vignette = FloatArray(width * height)

    init {
        val cx = (width - 1) * 0.5f
        val cy = (height - 1) * 0.5f
        val maxDistance = sqrt(cx * cx + cy * cy)
        for (y in 0 until height) {
            val dy = (y - cy)
            for (x in 0 until width) {
                val dx = (x - cx)
                val r = sqrt(dx * dx + dy * dy) / maxDistance
                // Flat in the middle, falling off past VIGNETTE_START.
                val fall = ((r - VIGNETTE_START) / (1f - VIGNETTE_START)).coerceIn(0f, 1f)
                vignette[y * width + x] = 1f - VIGNETTE_STRENGTH * fall * fall
            }
        }
    }

    /**
     * Grades one frame in place.
     *
     * [tension] is 0 before the peak and 1 at it: grain and flicker grow with it, which is
     * what ties the layer to the tension indicator instead of applying a constant look.
     */
    fun apply(rgba: ByteBuffer, frameIndex: Int, tension: Float) {
        val t = tension.coerceIn(0f, 1f)
        // The flicker is a held lamp, not a strobe: 1.5% at the peak, and only at the peak.
        val flicker = 1f + FLICKER_DEPTH * t * kotlin.math.sin(frameIndex * FLICKER_RATE)
        val grain = GRAIN_DEPTH * t
        var index = 0
        for (pixel in 0 until width * height) {
            val v = vignette[pixel] * flicker
            // A cheap deterministic hash: the same pixel on the same frame always gets the
            // same offset, so the grain is film grain and not noise that changes every render.
            val noise = if (grain > 0f) {
                var h = pixel * 374761393 + frameIndex * 668265263
                h = (h xor (h shr 13)) * 1274126177
                val unit = ((h xor (h shr 16)) and 0xFF) / 255f - 0.5f
                unit * 2f * grain
            } else {
                0f
            }
            val add = (noise * 255f).toInt()
            for (channel in 0 until 3) {
                val graded = (rgba.get(index + channel).toInt() and 0xFF) * v + add
                // The character's material is gltfio's own (RM-7: an instance of ours broke the
                // render), and its sheen clips to white on the back and the flank. The light is
                // not the lever either - LightManager.setIntensity does nothing on this backend -
                // so the highlight is rolled off on the read-back: a soft knee above
                // HIGHLIGHT_KNEE that compresses the top of the range instead of clipping it.
                val value = rollOff(graded.coerceIn(0.0, 255.0).toFloat())
                rgba.put(index + channel, value.coerceIn(0, 255).toByte())
            }
            index += 4
        }
    }

    companion object {
    /**
     * Soft-knee highlight roll-off on one channel value in 0..255.
     *
     * Below [HIGHLIGHT_KNEE] the value is returned unchanged, so the picture's mids and shadows
     * are exactly what the renderer drew. Above it the range is compressed into the headroom
     * that is left, which turns a clipped white sheen into a bright but coloured highlight.
     * Pure, so the curve can be checked without a device.
     */
    fun rollOff(value: Float): Int {
        val v = value.coerceIn(0f, 255f)
        val knee = HIGHLIGHT_KNEE * 255f
        if (v <= knee) return v.toInt()
        val span = 255f - knee
        val compressed = knee + span * (1f - kotlin.math.exp(((knee - v) / span).toDouble()).toFloat())
        return compressed.toInt().coerceIn(0, 255)
    }

        /** Where the falloff starts, as a fraction of the distance to the corner. */
        const val VIGNETTE_START = 0.42f
        /** How much of the frame the falloff can take away at the corner. */
        const val VIGNETTE_STRENGTH = 0.55f
        /** Flicker depth at full tension, and its rate in radians per frame. */
        const val FLICKER_DEPTH = 0.015f
        const val FLICKER_RATE = 2.1
        /** Grain amplitude at full tension, as a fraction of full scale. */
        const val GRAIN_DEPTH = 0.030f
        /** Where the highlight roll-off starts, as a fraction of full scale. */
        const val HIGHLIGHT_KNEE = 0.82f
    }
}
