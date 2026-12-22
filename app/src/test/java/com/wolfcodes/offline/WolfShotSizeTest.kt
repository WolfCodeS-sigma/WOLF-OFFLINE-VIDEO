package com.wolfcodes.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Frame size is a composition choice, not a number in a comment (item 9.7).
 *
 * The wide shot stands further back than the medium, the close shot steps in, and every one of
 * them stays inside the place's own geometry: a close shot is not a licence to put the camera
 * through a wall.
 */
class WolfShotSizeTest {

    private fun catalog(): PlaceCatalog {
        val candidates = listOf(
            File("src/main/assets/story/places.json"),
            File("app/src/main/assets/story/places.json")
        )
        val file = candidates.firstOrNull { it.exists() }
        assertNotNull("places.json is missing from the assets", file)
        return WolfPlaceCatalogReader.parse(file!!.readText(Charsets.UTF_8))
    }

    @Test
    fun wideStandsFurtherBackThanMediumAndCloseStepsIn() {
        val room = catalog().places.first { it.radiusMeters >= 4.0 }
        val wide = WolfPlaceFraming.cameraFor(room, 0.0, shotSize = WolfPlaceFraming.SHOT_WIDE)
        val medium = WolfPlaceFraming.cameraFor(room, 0.0, shotSize = WolfPlaceFraming.SHOT_MEDIUM)
        val close = WolfPlaceFraming.cameraFor(room, 0.0, shotSize = WolfPlaceFraming.SHOT_CLOSE)
        assertTrue(
            "wide ${wide.distanceToFigure} > medium ${medium.distanceToFigure}",
            wide.distanceToFigure > medium.distanceToFigure
        )
        assertTrue(
            "medium ${medium.distanceToFigure} > close ${close.distanceToFigure}",
            medium.distanceToFigure > close.distanceToFigure
        )
    }

    @Test
    fun everySizeStaysInsideEveryRoom() {
        val places = catalog().places
        val sizes = listOf(
            WolfPlaceFraming.SHOT_WIDE,
            WolfPlaceFraming.SHOT_MEDIUM,
            WolfPlaceFraming.SHOT_CLOSE
        )
        places.forEach { place ->
            val furthest = WolfPlaceFraming.maxDistanceFor(place.radiusMeters)
            sizes.forEach { size ->
                val camera = WolfPlaceFraming.cameraFor(place, 0.0, shotSize = size)
                assertTrue(
                    "${place.id}: $size stands at ${camera.distanceToFigure} in a " +
                        "${place.radiusMeters} m room, past $furthest",
                    camera.distanceToFigure <= furthest + 1e-9
                )
            }
        }
    }

    @Test
    fun anUnknownSizeFallsBackToMedium() {
        assertEquals(1.0, WolfPlaceFraming.shotSizeScale("SOMETHING"), 1e-9)
        assertEquals(1.0, WolfPlaceFraming.shotSizeScale(WolfPlaceFraming.SHOT_MEDIUM), 1e-9)
        assertTrue(WolfPlaceFraming.shotSizeScale(WolfPlaceFraming.SHOT_WIDE) > 1.0)
        assertTrue(WolfPlaceFraming.shotSizeScale(WolfPlaceFraming.SHOT_CLOSE) < 1.0)
    }
}
