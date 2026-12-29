package com.wolfcodes.offline

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * R-21.5: a box face is mapped in metres, so the texture keeps one grain over the room.
 *
 * A wall six metres wide must not carry the same single tile as a half-metre sill, and the door
 * leaf must not read as a stretched wall.
 */
class WolfMeshUvsTest {

    @Test
    fun `a face is measured in metres over the tile size`() {
        val uv = WolfMeshUvs.faceUvs(widthMetres = 3f, heightMetres = 1.5f, tileMetres = 1.5f)
        assertEquals(0f, uv[0], 1e-6f)
        assertEquals(0f, uv[1], 1e-6f)
        assertEquals(2f, uv[2], 1e-6f)
        assertEquals(0f, uv[3], 1e-6f)
        assertEquals(2f, uv[4], 1e-6f)
        assertEquals(1f, uv[5], 1e-6f)
        assertEquals(0f, uv[6], 1e-6f)
        assertEquals(1f, uv[7], 1e-6f)
    }

    @Test
    fun `a bigger face carries more tiles than a smaller one`() {
        val wall = WolfMeshUvs.faceUvs(6f, 3f)
        val leaf = WolfMeshUvs.faceUvs(0.95f, 2.05f)
        assertEquals("the wall runs four tiles across", 4f, wall[2], 1e-5f)
        assertEquals("the leaf is under one tile across", 0.95f / 1.5f, leaf[2], 1e-5f)
    }

    @Test
    fun `the face's two dimensions follow the normal`() {
        val halfX = 3f
        val halfY = 1.5f
        val halfZ = 2f
        // Turned along Z: width by height.
        val front = WolfMeshUvs.faceSize(floatArrayOf(0f, 0f, 1f), halfX, halfY, halfZ)
        assertEquals(6f, front[0], 1e-5f)
        assertEquals(3f, front[1], 1e-5f)
        // Turned along Y (a ceiling): width by depth.
        val lid = WolfMeshUvs.faceSize(floatArrayOf(0f, 1f, 0f), halfX, halfY, halfZ)
        assertEquals(6f, lid[0], 1e-5f)
        assertEquals(4f, lid[1], 1e-5f)
        // Turned along X (a side wall): depth by height.
        val side = WolfMeshUvs.faceSize(floatArrayOf(1f, 0f, 0f), halfX, halfY, halfZ)
        assertEquals(4f, side[0], 1e-5f)
        assertEquals(3f, side[1], 1e-5f)
    }
}
