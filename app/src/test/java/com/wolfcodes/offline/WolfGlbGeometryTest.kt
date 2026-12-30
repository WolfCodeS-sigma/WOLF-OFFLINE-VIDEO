package com.wolfcodes.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The figure's height comes from the asset the plan named (R-4.3-هـ).
 *
 * The renderer scales the character to [WolfPlaceFraming.FIGURE_HEIGHT] using the height it reads
 * out of the GLB. When that height was the demo asset's 1.115 written into the code, the full
 * film's `wolf-character-walk.glb` was drawn 1.494x its size and the framing gate caught the
 * figure at 0.834 of the frame (run 52682868926). This test holds the two numbers the renderer
 * depends on, so an asset swap that changes the height fails here instead of in a render that
 * costs an hour.
 */
class WolfGlbGeometryTest {

    private fun asset(name: String): File =
        listOf(
            File("src/main/assets/character/$name"),
            File("app/src/main/assets/character/$name"),
        ).firstOrNull { it.exists() } ?: error("$name is not in the tree")

    @Test
    fun theDemoCharacterMeasuresTheHeightTheFramingWasSolvedFor() {
        val extent = WolfGlbGeometry.extent(asset("mpfb-human-mixamo.glb").readBytes())
            ?: error("the demo character's geometry has no extent")
        assertEquals("the demo character's height", 1.695f, extent.height, 0.02f)
        // The renderer draws it 1.494x its own size, which is the scale the demo film's frames
        // were accepted at.
        assertEquals(
            "the demo character's scale",
            0.983f,
            (WolfPlaceFraming.FIGURE_HEIGHT / extent.height).toFloat(),
            0.02f
        )
    }

    @Test
    fun theFullFilmCharacterIsAlreadyItsOwnHeight() {
        val extent = WolfGlbGeometry.extent(asset("wolf-character-walk.glb").readBytes())
            ?: error("the walk character's geometry has no extent")
        assertEquals("the walk character's height", 1.678f, extent.height, 0.02f)
        assertEquals(
            "the walk character's scale",
            0.993f,
            (WolfPlaceFraming.FIGURE_HEIGHT / extent.height).toFloat(),
            0.01f
        )
    }

    @Test
    fun aFileThatIsNotAGlbHasNoExtent() {
        assertTrue(WolfGlbGeometry.height(ByteArray(0)) == null)
        assertTrue(WolfGlbGeometry.height("not a glb at all".toByteArray()) == null)
    }
}
