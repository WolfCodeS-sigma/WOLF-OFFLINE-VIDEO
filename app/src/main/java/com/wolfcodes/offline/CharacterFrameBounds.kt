package com.wolfcodes.offline

/**
 * The acceptance bounds for where a character sits in a rendered frame.
 *
 * These are the bounds already in force before the measurement changed (R-7.6's 40-80% of the
 * frame height, R-7.3's right third, the feet inside the frame). They live here, away from the
 * instrument that measures, so the numbers cannot drift while the measurement is replaced:
 * the projected-bounds check and the unit tests read the same constants.
 */
object CharacterFrameBounds {

    /** R-7.6: the figure occupies 40-80% of the frame height. */
    const val MIN_HEIGHT = 0.40
    const val MAX_HEIGHT = 0.80

    /** R-7.3: the figure's centre lands in the right third. */
    const val MIN_CENTRE_X = 0.50
    const val MAX_CENTRE_X = 0.86

    /** The feet are inside the frame, not cropped off the bottom. */
    const val MIN_BOTTOM = 0.72
    const val MAX_BOTTOM = 0.99

    /** Wider than this is a room, not a figure. */
    const val MAX_WIDTH = 0.50

    /**
     * Every way [top], [bottom], [left], [right] break the acceptance bounds.
     *
     * Empty means the figure is framed the way the shot is directed. Each entry is a readable
     * reason so a failure names the number that broke it. The last two checks are the ones that
     * keep the instrument honest: a figure whose own bounds leave the frame is a failure even
     * when the four measurements above happen to land inside their ranges.
     */
    fun violations(top: Double, bottom: Double, left: Double, right: Double): List<String> {
        val reasons = mutableListOf<String>()
        val height = bottom - top
        val width = right - left
        val centreX = (left + right) / 2.0
        if (height !in MIN_HEIGHT..MAX_HEIGHT) {
            reasons.add("طول الشخصية %.3f مش بين %.2f و%.2f".format(height, MIN_HEIGHT, MAX_HEIGHT))
        }
        if (centreX !in MIN_CENTRE_X..MAX_CENTRE_X) {
            reasons.add("مركز الشخصية %.3f مش بين %.2f و%.2f".format(centreX, MIN_CENTRE_X, MAX_CENTRE_X))
        }
        if (bottom !in MIN_BOTTOM..MAX_BOTTOM) {
            reasons.add("رجل الشخصية مقطوعة (bottom %.3f مش بين %.2f و%.2f)"
                .format(bottom, MIN_BOTTOM, MAX_BOTTOM))
        }
        if (width >= MAX_WIDTH) {
            reasons.add("عرض الشخصية %.3f مش أقل من %.2f".format(width, MAX_WIDTH))
        }
        if (left < 0.0 || right > 1.0 || top < 0.0 || bottom > 1.0) {
            reasons.add("حدود الشخصية نفسها خارجة من الكادر (left=%.3f right=%.3f top=%.3f bottom=%.3f)"
                .format(left, right, top, bottom))
        }
        return reasons
    }
}

/**
 * Projects a world-space box through a camera into frame fractions.
 *
 * Kept apart from the renderer so it can be tested without a GL context. Both matrices are
 * column-major, the way Filament hands them out. Corners behind the camera are skipped rather
 * than clamped: clamping would invent a frame position the geometry does not have.
 */
object CharacterFrameProjection {

    /** A 4x4 identity, column-major, for callers that already hold world coordinates. */
    fun identity(): DoubleArray = DoubleArray(16).also { it[0] = 1.0; it[5] = 1.0; it[10] = 1.0; it[15] = 1.0 }

    /** [top, bottom, left, right] as frame fractions, or null when nothing projects. */
    fun project(
        minX: Double, minY: Double, minZ: Double,
        maxX: Double, maxY: Double, maxZ: Double,
        view: DoubleArray,
        projection: DoubleArray,
        model: DoubleArray = identity()
    ): FloatArray? {
        val clip = DoubleArray(16)
        for (column in 0 until 4) {
            for (row in 0 until 4) {
                var sum = 0.0
                for (k in 0 until 4) {
                    sum += projection[k * 4 + row] * view[column * 4 + k]
                }
                clip[column * 4 + row] = sum
            }
        }
        var top = Double.MAX_VALUE
        var bottom = -Double.MAX_VALUE
        var left = Double.MAX_VALUE
        var right = -Double.MAX_VALUE
        var projected = 0
        for (corner in 0 until 8) {
            // The box arrives in the model's own space; the model matrix puts it in the world
            // before the camera sees it.
            val lx = if (corner and 1 == 0) minX else maxX
            val ly = if (corner and 2 == 0) minY else maxY
            val lz = if (corner and 4 == 0) minZ else maxZ
            val x = model[0] * lx + model[4] * ly + model[8] * lz + model[12]
            val y = model[1] * lx + model[5] * ly + model[9] * lz + model[13]
            val z = model[2] * lx + model[6] * ly + model[10] * lz + model[14]
            val w = clip[3] * x + clip[7] * y + clip[11] * z + clip[15]
            if (w <= 0.0) continue
            val ndcX = (clip[0] * x + clip[4] * y + clip[8] * z + clip[12]) / w
            val ndcY = (clip[1] * x + clip[5] * y + clip[9] * z + clip[13]) / w
            val screenX = (ndcX + 1.0) / 2.0
            // NDC +1 is the top of the frame; the box counts 0 at the top.
            val screenY = (1.0 - ndcY) / 2.0
            top = minOf(top, screenY)
            bottom = maxOf(bottom, screenY)
            left = minOf(left, screenX)
            right = maxOf(right, screenX)
            projected++
        }
        if (projected == 0) return null
        return floatArrayOf(top.toFloat(), bottom.toFloat(), left.toFloat(), right.toFloat())
    }
}
