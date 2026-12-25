package com.wolfcodes.offline

import java.nio.ByteBuffer

/**
 * The figure's contact shadow, composited on the frame the renderer just read back (9.7 part B).
 *
 * The shadow map path does not put a readable cast shadow on the floor on this backend. It is
 * enabled end to end - a spot key with `castShadows(true)`, `ShadowOptions`, PCF, the floor on
 * the key's own light channel, `receiveShadows(true)` on the merged room - and two measured
 * attempts changed nothing: opening the room channel to the key crashed libfilament-jni with a
 * SIGSEGV (run 51140871090), and doubling the map while dropping the biases from 6 cm to 2 cm
 * left the floor strip under the figure at the same luma to the tenth (31.6 / 38.0 / 39.8 against
 * a far floor of 3.7 / 4.2 / 4.0, run 51144341805). The floor under the figure is therefore lit
 * and never shadowed.
 *
 * What this draws is a contact shadow, and it is reported as one: a soft dark ellipse under the
 * figure's own feet, placed from the projected bounds the renderer reports for that frame, so it
 * follows the walk instead of sitting in a fixed spot. It darkens only; it never lifts a pixel.
 */
internal object WolfContactShadow {

    /**
     * How much of the floor's brightness the shadow takes at its centre.
     *
     * 0.68, not 0.55: on the demo film's interior frames the shadow under the figure was there
     * and too faint to read as one (Mostafa, 25/12 asked for it clearer).
     */
    const val STRENGTH = 0.68f

    /**
     * The shadow's half-width as a fraction of the figure's projected height.
     *
     * Height, not width: a figure seen from the side is narrow, and sizing the shadow off its
     * width made it shrink and grow with the pose instead of with the body.
     */
    const val WIDTH_OF_FIGURE = 0.22f

    /** How much narrower the shadow gets once the figure stands: feet together, less ground. */
    const val STAND_NARROWS = 0.28f

    /** Its half-height as a fraction of its own half-width: a shadow lies flat. */
    const val FLATNESS = 0.34f

    /** Where the feet are assumed to be when the projected bounds run past the frame. */
    const val FLOOR_LINE = 0.86f

    /**
     * Darkens the floor under the figure.
     *
     * [box] is the renderer's projected bounds for this frame as `[top, bottom, left, right]` in
     * frame fractions; a null box leaves the frame untouched.
     */
    fun apply(rgba: ByteBuffer, width: Int, height: Int, box: FloatArray?, standWeight: Float = 0f) {
        if (box == null || box.size < 4) return
        val left = box[2]
        val right = box[3]
        val centreX = (left + right) * 0.5f * width
        val figureHeight = (box[1] - box[0]) * height
        if (figureHeight <= 0f) return
        val stance = standWeight.coerceIn(0f, 1f)
        val radiusX = figureHeight * WIDTH_OF_FIGURE * (1f - STAND_NARROWS * stance)
        if (radiusX < 2f) return
        val radiusY = radiusX * FLATNESS
        val feetY = minOf(box[1], FLOOR_LINE) * height
        val minX = (centreX - radiusX).toInt().coerceAtLeast(0)
        val maxX = (centreX + radiusX).toInt().coerceAtMost(width - 1)
        val minY = (feetY - radiusY).toInt().coerceAtLeast(0)
        val maxY = (feetY + radiusY).toInt().coerceAtMost(height - 1)
        if (maxX <= minX || maxY <= minY) return
        for (y in minY..maxY) {
            val dy = (y - feetY) / radiusY
            for (x in minX..maxX) {
                val dx = (x - centreX) / radiusX
                val distance = kotlin.math.sqrt(dx * dx + dy * dy)
                if (distance >= 1f) continue
                // A bell, not a disc: the gradient is flat at the centre and dies at the rim,
                // so the shadow reads as the floor going dark, with no edge to see.
                val square = distance * distance
                val falloff = (1f - square) * (1f - square)
                val keep = 1f - STRENGTH * falloff
                val index = (y * width + x) * 4
                for (channel in 0 until 3) {
                    val value = (rgba.get(index + channel).toInt() and 0xFF) * keep
                    rgba.put(index + channel, value.toInt().coerceIn(0, 255).toByte())
                }
            }
        }
    }
}
