package com.wolfcodes.offline

/**
 * The tension text layer's ink: blood red fading to dried red, eroded, and dripping (R-10.21).
 *
 * Pure Kotlin on purpose: the renderer's rasteriser is Android code that a JVM test cannot run,
 * but the ink itself - the colour ramp, the erosion holes and the drip lengths - is arithmetic
 * on the text and the pixel position, so it is checked here without a device.
 *
 * **The end of the ramp is no longer black.** It was 0x0A0005, which is the right idea for dried
 * ink and the wrong one for a film: the frame behind the line is nearly black, so the last third
 * of every sentence disappeared into it. The frames of run 52485842874 (segment 1 at 20 s) show
 * a line that is barely there. The end is now 0x6B0D10 - still dried and dark, still a fall from
 * the blood red at the start, and still readable on a dark frame.
 */
internal object WolfTensionTextStyle {

    /** The ramp's two ends: fresh blood at the start of the line, dried dark red at its end. */
    const val BLOOD_RED = 0xC2181D
    const val DRIED_INK = 0x6B0D10

    /**
     * The lowest red channel any ink may fall to.
     *
     * 80 is the floor this recipe is held to: the ink is drawn over a frame whose mean is about
     * 30/255, so anything under this is a line nobody can read. A test asserts it.
     */
    const val MIN_RED = 80

    /** How much of the ink is eaten away, as a fraction of the glyph area. */
    const val EROSION = 0.18f

    /** The longest drip under a glyph, in pixels at the rasteriser's text size. */
    const val DRIP_MAX_PIXELS = 9

    /** The ink colour at [fraction] of the way along the line, as ARGB with [alpha]. */
    fun inkColour(fraction: Float, alpha: Int = 255): Int {
        val t = fraction.coerceIn(0f, 1f)
        val r = lerp((BLOOD_RED shr 16) and 0xFF, (DRIED_INK shr 16) and 0xFF, t)
        val g = lerp((BLOOD_RED shr 8) and 0xFF, (DRIED_INK shr 8) and 0xFF, t)
        val b = lerp(BLOOD_RED and 0xFF, DRIED_INK and 0xFF, t)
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

    /** One drip every this many pixels along the line: sparse enough to leave the words alone. */
    const val DRIP_COLUMN_STEP = 9

    /**
     * The columns that carry a drip: one every [DRIP_COLUMN_STEP] that both the ink's own hash
     * asks for and [hasInk] says there is a glyph at.
     *
     * The first delivery looped over the whole frame width and asked only the hash, so a centred
     * line got a dashed red band under the empty space on both sides of it - the "red scratch"
     * Mostafa rejected on 28/12. The hash decides how long a drip is; the glyph decides whether
     * there is anything for it to run off.
     */
    fun dripColumns(text: String, width: Int, hasInk: (Int) -> Boolean): List<Int> {
        val columns = mutableListOf<Int>()
        var column = 0
        while (column < width) {
            if (dripLength(text, column) > 0 && hasInk(column)) columns += column
            column += DRIP_COLUMN_STEP
        }
        return columns
    }

    private fun unitHash(text: String, x: Int, y: Int): Float {
        var h = text.hashCode() * 374761393 + x * 668265263 + y * 2147483647
        h = (h xor (h shr 13)) * 1274126177
        return ((h xor (h shr 16)) and 0xFFFF) / 65535f
    }

    private fun lerp(from: Int, to: Int, t: Float): Int =
        (from + (to - from) * t).toInt().coerceIn(0, 255)
}
