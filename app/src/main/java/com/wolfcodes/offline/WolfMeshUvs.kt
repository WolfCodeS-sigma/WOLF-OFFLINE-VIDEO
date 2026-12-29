package com.wolfcodes.offline

/**
 * The texture coordinates of a box face, in metres (R-21.5).
 *
 * The room is built from boxes and the boxes carried no UV at all, so a PBR texture had nothing
 * to land on. A box face is a rectangle of known size, so the mapping is physical rather than
 * guessed: one texture tile covers [TILE_METRES] of wall, which is how a 2 m door and a 6 m wall
 * read at the same grain instead of the door carrying a stretched copy of the wall.
 *
 * Pure arithmetic: the mapping is checked in a JVM test, not by looking at a render.
 */
internal object WolfMeshUvs {

    /** How many metres of surface one texture tile covers. */
    const val TILE_METRES = 1.5f

    /**
     * The two dimensions of a box face, given its unit normal and the box's half extents.
     *
     * A face turned along X is [height] tall and [depth] wide, one turned along Y is width by
     * depth, and one turned along Z is width by height.
     */
    fun faceSize(normal: FloatArray, halfX: Float, halfY: Float, halfZ: Float): FloatArray =
        when {
            kotlin.math.abs(normal[0]) > 0.5f -> floatArrayOf(halfZ * 2f, halfY * 2f)
            kotlin.math.abs(normal[1]) > 0.5f -> floatArrayOf(halfX * 2f, halfZ * 2f)
            else -> floatArrayOf(halfX * 2f, halfY * 2f)
        }

    /**
     * The four corner UVs of one face, in the same order [WolfFilamentShotRenderer]'s corners
     * come back: bottom-left, bottom-right, top-right, top-left.
     */
    fun faceUvs(widthMetres: Float, heightMetres: Float, tileMetres: Float = TILE_METRES): FloatArray {
        val tiles = if (tileMetres > 0f) tileMetres else TILE_METRES
        val u = (widthMetres / tiles).coerceAtLeast(0f)
        val v = (heightMetres / tiles).coerceAtLeast(0f)
        return floatArrayOf(
            0f, 0f,
            u, 0f,
            u, v,
            0f, v
        )
    }
}
