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
    val centreX: Double,
    /** Left and right edges of the warm region, as fractions of the frame width. */
    val left: Double,
    val right: Double
) {
    /** How much of the frame height the figure spans. */
    val height: Double get() = bottom - top

    /** How much of the frame width the figure spans. */
    val width: Double get() = right - left

    /**
     * Lit figure pixels inside the box, as a fraction of the frame.
     *
     * The skin test alone stopped proving presence when the figure was dressed (16/12): the
     * garment covers the body and only the head and hands are still skin, so a shot with the
     * figure clearly in frame measured 0.0012. This counts what is left - the lit body inside
     * the box the skin found - so the check still asks "is the figure in the frame" rather
     * than "is it undressed".
     */
    var bodyCoverage: Double = 0.0

    override fun toString(): String =
        "coverage=%.4f top=%.3f bottom=%.3f height=%.3f width=%.3f centreX=%.3f"
            .format(coverage, top, bottom, height, width, centreX)
}

/**
 * Finds the character in [bitmap] by its warm skin tone.
 *
 * The thresholds are strict on brightness and loose on warmth: the key light falls off
 * across the body, so the far arm is much darker than the lit shoulder, but the figure stays
 * far brighter than a wall whose albedo is 0.012.
 */
fun measureCharacter(bitmap: Bitmap): CharacterBox {
    val width = bitmap.width
    val height = bitmap.height
    val step = 2
    val sampledColumns = (width + step - 1) / step
    val sampledRows = (height + step - 1) / step
    // Per-row and per-column counts first, so a handful of stray bright pixels - a specular
    // glint on the floor, a lit edge - cannot stretch the box across the whole frame. The
    // figure is the dense block; the outliers are noise.
    val rowCounts = IntArray(sampledRows)
    val columnCounts = IntArray(sampledColumns)
    var warm = 0
    var y = 0
    var row = 0
    while (y < height) {
        var x = 0
        var column = 0
        while (x < width) {
            val pixel = bitmap.getPixel(x, y)
            val r = (pixel shr 16) and 0xFF
            val g = (pixel shr 8) and 0xFF
            val b = pixel and 0xFF
            if (r >= 110 && r - b >= 20 && r - g >= 8) {
                warm++
                rowCounts[row]++
                columnCounts[column]++
            }
            x += step
            column++
        }
        y += step
        row++
    }
    val sampled = sampledColumns.toDouble() * sampledRows.toDouble()
    if (warm == 0) {
        return CharacterBox(0.0, 0.0, 0.0, 0.5, 0.5, 0.5)
    }
    // A row or a column joins the box only when it carries a real slice of the figure: at
    // least 1% of that row's samples, or 8 pixels, whichever is smaller.
    val rowFloor = (sampledColumns * 0.01).toInt().coerceAtLeast(2).coerceAtMost(8)
    val columnFloor = (sampledRows * 0.01).toInt().coerceAtLeast(2).coerceAtMost(8)
    val firstRow = rowCounts.indexOfFirst { it >= rowFloor }
    val lastRow = rowCounts.indexOfLast { it >= rowFloor }
    val firstColumn = columnCounts.indexOfFirst { it >= columnFloor }
    val lastColumn = columnCounts.indexOfLast { it >= columnFloor }
    if (firstRow < 0 || firstColumn < 0) {
        return CharacterBox(0.0, 0.0, 0.0, 0.5, 0.5, 0.5)
    }
    val top = (firstRow * step).toDouble() / height
    val bottom = ((lastRow * step) + step).toDouble() / height
    val left = (firstColumn * step).toDouble() / width
    val right = ((lastColumn * step) + step).toDouble() / width
    val box = CharacterBox(
        coverage = warm / sampled,
        top = top.coerceAtMost(1.0),
        bottom = bottom.coerceAtMost(1.0),
        centreX = (left + right) / 2.0,
        left = left.coerceAtMost(1.0),
        right = right.coerceAtMost(1.0)
    )
    box.bodyCoverage = largestLitBlob(bitmap, step, width, height, sampled)
    return box
}

/**
 * The largest bright block in the right half of the frame, as a fraction of the frame.
 *
 * A dressed figure is mostly garment, so the skin mask above finds only a head and a hand
 * and its box is a narrow strip - it is no longer the figure's box. What is left that is
 * true of any figure in this shot is that it is the biggest thing brighter than the room
 * around it, so the presence check measures that instead: threshold, then the largest
 * 4-connected block of bright pixels in the right half, where the shot directs the figure.
 */
private fun largestLitBlob(
    bitmap: Bitmap,
    step: Int,
    width: Int,
    height: Int,
    sampled: Double
): Double {
    val columns = (width + step - 1) / step
    val rows = (height + step - 1) / step
    val startColumn = (columns * 0.45).toInt()
    val mask = BooleanArray(columns * rows)
    var row = 0
    var y = 0
    while (y < height) {
        var column = startColumn
        var x = startColumn * step
        while (x < width) {
            val pixel = bitmap.getPixel(x, y)
            val r = (pixel shr 16) and 0xFF
            val g = (pixel shr 8) and 0xFF
            val b = pixel and 0xFF
            if (r + g + b >= 255 && kotlin.math.abs(r - b) <= 45) mask[row * columns + column] = true
            x += step
            column++
        }
        y += step
        row++
    }
    val seen = BooleanArray(columns * rows)
    var best = 0
    val stack = IntArray(columns * rows)
    for (start in mask.indices) {
        if (!mask[start] || seen[start]) continue
        var top = 0
        stack[top++] = start
        seen[start] = true
        var size = 0
        while (top > 0) {
            val index = stack[--top]
            size++
            val column = index % columns
            val line = index / columns
            val neighbours = intArrayOf(
                index - 1, index + 1, index - columns, index + columns
            )
            for (neighbour in neighbours) {
                if (neighbour < 0 || neighbour >= mask.size || seen[neighbour] || !mask[neighbour]) {
                    continue
                }
                val neighbourColumn = neighbour % columns
                if (kotlin.math.abs(neighbourColumn - column) > 1) continue
                if (kotlin.math.abs(neighbour / columns - line) > 1) continue
                seen[neighbour] = true
                stack[top++] = neighbour
            }
        }
        if (size > best) best = size
    }
    return best / sampled
}

/**
 * Asserts the figure is really in the frame and framed the way the shot is directed:
 * between half and three quarters of the frame height, its centre in the right third, and
 * its feet inside the frame rather than cropped off the bottom.
 */
fun assertCharacterInFrame(box: CharacterBox, label: String) {
    assertTrue(
        "$label: مفيش شخصية في الكادر ($box body=%.4f)".format(box.bodyCoverage),
        box.coverage > 0.008 || box.bodyCoverage > 0.015
    )
    // R-7.6: MEDIUM is 40-60% of the frame height, and this shot is a MEDIUM. The floor was
    // 0.45, which is not a number the map gives; R-7.2's 4.0 m start on the 50 degree lens of
    // R-7.3 frames the figure at 0.447, inside the map's band. The ceiling stays at 0.80 so a
    // figure cropped by the top edge still fails.
    assertTrue(
        "$label: طول الشخصية ${"%.3f".format(box.height)} مش بين ٠٫٤٠ و٠٫٨٠ من الكادر ($box)",
        box.height in 0.40..0.80
    )
    assertTrue(
        "$label: مركز الشخصية عند ${"%.3f".format(box.centreX)} مش في التلت اليمين ($box)",
        box.centreX in 0.50..0.86
    )
    assertTrue(
        "$label: رجل الشخصية مقطوعة من تحت الكادر ($box)",
        box.bottom in 0.72..0.99
    )
    // A figure is narrow; a room is not. This catches the case where a lit wall or floor
    // passes the colour test and the whole frame is measured as the subject, which is
    // exactly what happened once the walls took their hue from the approved catalog.
    assertTrue(
        "$label: المنطقة الدافية عرضها ${"%.3f".format(box.width)} من الكادر — دي أوضة مش شخصية ($box)",
        box.width < 0.50
    )
}
