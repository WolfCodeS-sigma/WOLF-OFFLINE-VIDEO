package com.wolfcodes.offline

/**
 * The tension text layer's ink: blood red fading to black, eroded, and dripping (R-10.21).
 *
 * Pure Kotlin on purpose: the renderer's rasteriser is Android code that a JVM test cannot run,
 * but the ink itself - the colour ramp, the erosion holes and the drip lengths - is arithmetic
 * on the text and the pixel position, so it is checked here without a device.
 */
internal object WolfTensionTextStyle {

    /** The ramp's two ends: fresh blood at the start of the line, dried black at its end. */
    const val BLOOD_RED = 0x8B0000
    const val DRIED_BLACK = 0x0A0005

    /** How much of the ink is eaten away, as a fraction of the glyph area. */
    const val EROSION = 0.18f

    /** The longest drip under a glyph, in pixels at the rasteriser's text size. */
    const val DRIP_MAX_PIXELS = 9

    /** The ink colour at [fraction] of the way along the line, as ARGB with [alpha]. */
    fun inkColour(fraction: Float, alpha: Int = 255): Int {
        val t = fraction.coerceIn(0f, 1f)
        val r = lerp((BLOOD_RED shr 16) and 0xFF, (DRIED_BLACK shr 16) and 0xFF, t)
        val g = lerp((BLOOD_RED shr 8) and 0xFF, (DRIED_BLACK shr 8) and 0xFF, t)
        val b = lerp(BLOOD_RED and 0xFF, DRIED_BLACK and 0xFF, t)
        return (alpha.coerceIn(0, 255) shl 24) or (r shl 16) or (g shl 8) or b
    }

    /**
     * True when the ink at ([x], [y]) is eaten away.
     *
     * Deterministic: the same text always erodes the same pixels, so a re-render of the same
     * frame is the same frame (R-2.6). The holes are denser toward the bottom of the glyph,
     * where ink would dry and flake first.
     */
    fun isEroded(text: String, x: Int, y: Int, height: Int): Boolean {
        if (height <= 0) return false
        val fromBottom = (height - y).toFloat() / height
        val bias = 0.5f + 0.5f * fromBottom.coerceIn(0f, 1f)
        val unit = unitHash(text, x, y)
        return unit < EROSION * bias
    }

    /** How far the ink drips under a glyph at [column], in pixels, from [text]'s own hash. */
    fun dripLength(text: String, column: Int): Int {
        val unit = unitHash(text, column, -1)
        if (unit > 0.35f) return 0
        return (unit / 0.35f * DRIP_MAX_PIXELS).toInt().coerceIn(1, DRIP_MAX_PIXELS)
    }

    private fun unitHash(text: String, x: Int, y: Int): Float {
        var h = text.hashCode() * 374761393 + x * 668265263 + y * 2147483647
        h = (h xor (h shr 13)) * 1274126177
        return ((h xor (h shr 16)) and 0xFFFF) / 65535f
    }

    private fun lerp(from: Int, to: Int, t: Float): Int =
        (from + (to - from) * t).toInt().coerceIn(0, 255)
}
