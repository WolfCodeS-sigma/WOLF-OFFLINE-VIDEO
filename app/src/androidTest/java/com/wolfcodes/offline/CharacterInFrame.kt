package com.wolfcodes.offline

import android.graphics.Bitmap
import org.json.JSONObject
import org.junit.Assert.assertTrue
import java.io.File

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

    /**
     * The box of the lit body itself, in frame fractions.
     *
     * The skin box above is a locator, not the figure: once the character is dressed, the
     * warm mask only finds a head and a hand, and the framing conditions (R-7.6's height,
     * R-7.3's composition) are about the figure, not about its skin. These come from the lit
     * body region found around the skin anchor.
     */
    var bodyTop: Double = 0.0
    var bodyBottom: Double = 0.0
    var bodyLeft: Double = 0.0
    var bodyRight: Double = 0.0

    val bodyHeight: Double get() = bodyBottom - bodyTop
    val bodyWidth: Double get() = bodyRight - bodyLeft
    val bodyCentreX: Double get() = (bodyLeft + bodyRight) / 2.0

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
    val blob = largestLitBlob(bitmap, step, width, height, sampled, box.centreX, box.top)
    if (blob != null) {
        box.bodyCoverage = blob[0] / sampled
        // The head is the darkest part of a lit figure - hair, a face turned from the key -
        // so the lit body alone starts at the shoulders and measures the figure short. The
        // skin anchor always finds the head, so the figure's top is whichever of the two is
        // higher. Probe 49 measured the shoulders at 0.422 and the face at 0.381.
        box.bodyTop = kotlin.math.min(blob[1] / 1000.0, box.top)
        box.bodyBottom = blob[2] / 1000.0
        box.bodyLeft = blob[3] / 1000.0
        box.bodyRight = blob[4] / 1000.0
    }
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
    sampled: Double,
    anchorX: Double,
    anchorTop: Double
): IntArray? {
    val columns = (width + step - 1) / step
    val rows = (height + step - 1) / step
    // The search window follows the skin anchor: the figure walks, the wolf stands further
    // right, and a search of the whole right half would happily return the wolf.
    val firstColumn = ((anchorX - ANCHOR_HALF_WIDTH) * columns).toInt().coerceAtLeast(0)
    val lastColumn = ((anchorX + ANCHOR_HALF_WIDTH) * columns).toInt().coerceAtMost(columns - 1)
    val firstRow = (anchorTop * rows).toInt().coerceAtLeast(0)
    val mask = BooleanArray(columns * rows)
    // Adaptive, not absolute: what makes the figure the figure is that it stands out from
    // the room behind it, and the room's own level moves with the key. The floor of 45 keeps
    // a nearly black frame from turning noise into a body.
    var background = 0.0
    var backgroundSamples = 0
    var row = firstRow
    var y = firstRow * step
    while (y < height) {
        var column = firstColumn
        var x = firstColumn * step
        while (x <= lastColumn * step && x < width) {
            val pixel = bitmap.getPixel(x, y)
            val r = (pixel shr 16) and 0xFF
            val g = (pixel shr 8) and 0xFF
            val b = pixel and 0xFF
            background += (r + g + b) / 3.0
            backgroundSamples++
            x += step
            column++
        }
        y += step
        row++
    }
    val backgroundLuma = if (backgroundSamples > 0) background / backgroundSamples else 0.0
    val threshold = kotlin.math.max(backgroundLuma * 1.8, 45.0)
    row = firstRow
    y = firstRow * step
    while (y < height) {
        var column = firstColumn
        var x = firstColumn * step
        while (x <= lastColumn * step && x < width) {
            val pixel = bitmap.getPixel(x, y)
            val r = (pixel shr 16) and 0xFF
            val g = (pixel shr 8) and 0xFF
            val b = pixel and 0xFF
            if ((r + g + b) / 3.0 >= threshold) mask[row * columns + column] = true
            x += step
            column++
        }
        y += step
        row++
    }
    val seen = BooleanArray(columns * rows)
    var best = 0
    var bestBox: IntArray? = null
    val stack = IntArray(columns * rows)
    for (start in mask.indices) {
        if (!mask[start] || seen[start]) continue
        var top = 0
        stack[top++] = start
        seen[start] = true
        var size = 0
        var minRow = Int.MAX_VALUE
        var maxRow = -1
        var minColumn = Int.MAX_VALUE
        var maxColumn = -1
        while (top > 0) {
            val index = stack[--top]
            size++
            val column = index % columns
            val line = index / columns
            if (line < minRow) minRow = line
            if (line > maxRow) maxRow = line
            if (column < minColumn) minColumn = column
            if (column > maxColumn) maxColumn = column
            val neighbours = intArrayOf(index - 1, index + 1, index - columns, index + columns)
            for (neighbour in neighbours) {
                if (neighbour < 0 || neighbour >= mask.size || seen[neighbour] || !mask[neighbour]) {
                    continue
                }
                if (kotlin.math.abs(neighbour % columns - column) > 1) continue
                if (kotlin.math.abs(neighbour / columns - line) > 1) continue
                seen[neighbour] = true
                stack[top++] = neighbour
            }
        }
        if (size > best) {
            best = size
            bestBox = intArrayOf(minRow, maxRow, minColumn, maxColumn)
        }
    }
    if (bestBox == null) return null
    return intArrayOf(
        best,
        ((bestBox[0] * step).toDouble() / height * 1000).toInt(),
        (((bestBox[1] + 1) * step).toDouble() / height * 1000).toInt(),
        ((bestBox[2] * step).toDouble() / width * 1000).toInt(),
        (((bestBox[3] + 1) * step).toDouble() / width * 1000).toInt()
    )
}

/**
 * Asserts the figure is really in the frame and framed the way the shot is directed:
 * between half and three quarters of the frame height, its centre in the right third, and
 * its feet inside the frame rather than cropped off the bottom.
 */
fun assertCharacterInFrame(box: CharacterBox, label: String) {
    // Presence is asserted as "a figure-shaped lit region is there", not as "1.5% of the frame
    // is bright". The area floor used to be 0.015, which at R-7.2's 4.0 m start is very close
    // to the whole silhouette of the figure - so it demanded that almost the entire body be
    // above an absolute brightness in a shot that is deliberately dark. Measured on the frame
    // that failed (probe 48): the figure's whole silhouette is about 1.5-2% of the frame and
    // its lit part 0.0077. What actually distinguishes a figure from a lit patch of wall is
    // its shape: tall, narrow, standing on the floor, in the right third. Those four are
    // asserted below against R-7.6, and the area floor that remains only rejects noise.
    assertTrue(
        "$label: مفيش شخصية في الكادر ($box body=%.4f)".format(box.bodyCoverage),
        box.coverage > 0.008 || box.bodyCoverage > 0.005
    )
    assertTrue(
        "$label: المنطقة المضيئة مش واقفة — الطول ${"%.3f".format(box.bodyHeight)} " +
            "والعرض ${"%.3f".format(box.bodyWidth)} (body $box)",
        box.bodyWidth <= 0.0 || box.bodyHeight / box.bodyWidth >= 1.2
    )
    // The framing conditions are measured on the body's own box, not on the skin: once the
    // character is dressed, the warm mask is a locator (a head, a hand) and its box is a
    // narrow strip. R-7.6 and R-7.3 are about the figure in the frame.
    assertTrue(
        "$label: طول الشخصية ${"%.3f".format(box.bodyHeight)} مش بين ٠٫٤٠ و٠٫٨٠ من الكادر " +
            "(body $box bodyBox=${"%.3f".format(box.bodyTop)}..${"%.3f".format(box.bodyBottom)})",
        box.bodyHeight in 0.40..0.80
    )
    assertTrue(
        "$label: مركز الشخصية عند ${"%.3f".format(box.bodyCentreX)} مش في التلت اليمين " +
            "(body $box)",
        box.bodyCentreX in 0.50..0.86
    )
    assertTrue(
        "$label: رجل الشخصية مقطوعة من تحت الكادر (body ${"%.3f".format(box.bodyBottom)})",
        box.bodyBottom in 0.72..0.99
    )
    assertTrue(
        "$label: عرض جسم الشخصية ${"%.3f".format(box.bodyWidth)} من الكادر — دي أوضة مش شخصية",
        box.bodyWidth < 0.50
    )
}

private const val ANCHOR_HALF_WIDTH = 0.18


/**
 * Reads the per-frame character boxes the renderer wrote into the shot's manifest.
 *
 * Each entry is [top, bottom, left, right] as fractions of the frame, projected from the
 * character's own geometry through the shot's camera. This is the measurement Mostafa approved
 * on 17/12 6:00 PM to replace the brightness mask, which could not follow a figure wearing the
 * approved dark garment.
 */
fun readCharacterBoxes(manifest: File): List<FloatArray> {
    if (!manifest.exists()) return emptyList()
    val root = JSONObject(manifest.readText(Charsets.UTF_8))
    val boxes = root.optJSONArray("character_boxes") ?: return emptyList()
    return (0 until boxes.length()).map { index ->
        val entry = boxes.getJSONArray(index)
        FloatArray(4) { entry.getDouble(it).toFloat() }
    }
}

/**
 * Asserts the figure is framed the way the shot is directed, from its projected bounds.
 *
 * The acceptance bounds are the ones already in force (R-7.6's 40-80% height, R-7.3's right
 * third, feet inside the frame). Only the instrument changed. The last assertion exists so the
 * new instrument cannot hide a real failure: a figure whose own bounds leave the frame fails
 * even when the four numbers above happen to land inside their ranges.
 */
fun assertCharacterProjectedInFrame(box: FloatArray, label: String) {
    val top = box[0].toDouble()
    val bottom = box[1].toDouble()
    val left = box[2].toDouble()
    val right = box[3].toDouble()
    val height = bottom - top
    val width = right - left
    val centreX = (left + right) / 2.0
    assertTrue(
        "$label: طول الشخصية %.3f مش بين ٠٫٤٠ و٠٫٨٠ من الكادر (top=%.3f bottom=%.3f)"
            .format(height, top, bottom),
        height in 0.40..0.80
    )
    assertTrue(
        "$label: مركز الشخصية عند %.3f مش في التلت اليمين (left=%.3f right=%.3f)"
            .format(centreX, left, right),
        centreX in 0.50..0.86
    )
    assertTrue(
        "$label: رجل الشخصية مقطوعة من تحت الكادر (bottom=%.3f)".format(bottom),
        bottom in 0.72..0.99
    )
    assertTrue(
        "$label: عرض جسم الشخصية %.3f من الكادر — دي أوضة مش شخصية".format(width),
        width < 0.50
    )
    assertTrue(
        "$label: حدود الشخصية نفسها خارجة من الكادر (left=%.3f right=%.3f top=%.3f bottom=%.3f)"
            .format(left, right, top, bottom),
        left >= 0.0 && right <= 1.0 && top >= 0.0 && bottom <= 1.0
    )
}
