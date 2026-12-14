package com.wolfcodes.offline

import android.graphics.Bitmap
import org.junit.Assert.assertTrue

/**
 * Measures where the character actually landed in a rendered frame.
 *
 * A luminance check cannot tell a rendered figure from an empty lit room: the run clip
 * shipped sixty frames of bare floor and every frame passed "not black". The character's
 * skin is the only warm surface in this shot - the floor is neutral grey and the walls sit
 * near black - so the warm channel split finds the figure and nothing else.
 *
 * Everything is reported as a fraction of the frame, which keeps the tolerances readable
 * and independent of the render resolution.
 */
data class CharacterBox(
    /** Warm pixels found, as a fraction of the frame. */
    val coverage: Double,
    /** Top of the warm region, 0 at the top edge and 1 at the bottom. */
    val top: Double,
    /** Bottom of the warm region. */
    val bottom: Double,
    /** Horizontal centre of the warm region. */
    val centreX: Double
) {
    /** How much of the frame height the figure spans. */
    val height: Double get() = bottom - top

    override fun toString(): String =
        "coverage=%.4f top=%.3f bottom=%.3f height=%.3f centreX=%.3f"
            .format(coverage, top, bottom, height, centreX)
}

/**
 * Finds the character in [bitmap] by its warm skin tone.
 *
 * The thresholds are deliberately loose on brightness and strict on warmth: the key light
 * falls off across the body, so the far arm is much darker than the lit shoulder, but the
 * red-over-blue gap holds across the whole figure and is ~0 on the grey floor.
 */
fun measureCharacter(bitmap: Bitmap): CharacterBox {
    val width = bitmap.width
    val height = bitmap.height
    var warm = 0
    var minX = width
    var maxX = -1
    var minY = height
    var maxY = -1
    // Full resolution on a 1920x1080 frame is 2M pixels; step 2 keeps this quick while
    // still sampling ~500k pixels, far more than the figure needs to be found.
    val step = 2
    var y = 0
    while (y < height) {
        var x = 0
        while (x < width) {
            val pixel = bitmap.getPixel(x, y)
            val r = (pixel shr 16) and 0xFF
            val g = (pixel shr 8) and 0xFF
            val b = pixel and 0xFF
            if (r >= 90 && r - b >= 18 && r - g >= 6) {
                warm++
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }
            x += step
        }
        y += step
    }
    val sampled = (width / step).toDouble() * (height / step).toDouble()
    if (maxY < 0) {
        return CharacterBox(0.0, 0.0, 0.0, 0.5)
    }
    return CharacterBox(
        coverage = warm / sampled,
        top = minY.toDouble() / height,
        bottom = maxY.toDouble() / height,
        centreX = ((minX + maxX) / 2.0) / width
    )
}

/**
 * Asserts the figure is really in the frame and framed the way the shot is directed:
 * between half and three quarters of the frame height, its centre in the right third, and
 * its feet inside the frame rather than cropped off the bottom.
 */
fun assertCharacterInFrame(box: CharacterBox, label: String) {
    assertTrue(
        "$label: مفيش شخصية في الكادر ($box)",
        box.coverage > 0.008
    )
    assertTrue(
        "$label: طول الشخصية ${"%.3f".format(box.height)} مش بين ٠٫٤٥ و٠٫٨٠ من الكادر ($box)",
        box.height in 0.45..0.80
    )
    assertTrue(
        "$label: مركز الشخصية عند ${"%.3f".format(box.centreX)} مش في التلت اليمين ($box)",
        box.centreX in 0.50..0.86
    )
    assertTrue(
        "$label: رجل الشخصية مقطوعة من تحت الكادر ($box)",
        box.bottom in 0.72..0.99
    )
}
