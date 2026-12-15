package com.wolfcodes.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Local JVM checks that every place frames the figure the way the shot is directed.
 *
 * This is the part of multi-location work that does not need an emulator: the room and the
 * camera are arithmetic, so a place whose radius is too small to hold the figure at the
 * intended size is caught here instead of in a render.
 */
class WolfPlaceFramingTest {

    private fun catalog(): PlaceCatalog {
        val candidates = listOf(
            File("src/main/assets/story/places.json"),
            File("app/src/main/assets/story/places.json")
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("places.json is missing from the assets")
        return WolfPlaceCatalogReader.parse(file.readText(Charsets.UTF_8))
    }

    @Test
    fun theReferenceShotKeepsItsCamera() {
        // The framing that was verified on the emulator: صالة (place-04, 3.6 m radius) is big
        // enough for the preferred distance, so it keeps the camera 3.75 m from the figure at
        // the start and 3.05 m at the end.
        val hall = catalog().byId("place-04") ?: error("place-04 (صالة) is missing")
        val start = WolfPlaceFraming.cameraFor(hall, 0.0)
        val end = WolfPlaceFraming.cameraFor(hall, 1.0)
        assertEquals(3.75, start.distanceToFigure, 0.05)
        assertEquals(3.05, end.distanceToFigure, 0.05)
        assertEquals(0.54, start.figureFraction, 0.02)
        assertEquals(0.66, end.figureFraction, 0.02)
    }

    @Test
    fun theFigureLandsOnTheRightThirdInEveryPlace() {
        for (place in catalog().places) {
            for (progress in listOf(0.0, 0.5, 1.0)) {
                val camera = WolfPlaceFraming.cameraFor(place, progress)
                assertTrue(
                    "${place.id}: the look-at is not left of the figure at $progress",
                    camera.lookAtX < 0.0
                )
                val halfWidth = WolfPlaceFraming.frameWidthAt(camera.distanceToFigure) / 2.0
                val figureOffset = (-camera.lookAtX) / halfWidth
                assertEquals(
                    "${place.id} at $progress: the figure is not a third off centre",
                    WolfPlaceFraming.LOOK_AT_LEFT_FRACTION,
                    figureOffset,
                    0.001
                )
            }
        }
    }

    @Test
    fun theCameraStaysInsideTheRoom() {
        for (place in catalog().places) {
            for (progress in listOf(0.0, 0.5, 1.0)) {
                val room = WolfPlaceFraming.roomFor(place)
                val camera = WolfPlaceFraming.cameraFor(place, progress)
                assertTrue(
                    "${place.id}: the eye at z=${camera.eyeZ} is outside a ${place.radiusMeters} m room",
                    camera.eyeZ < place.radiusMeters - WolfPlaceFraming.CAMERA_WALL_MARGIN + 0.001
                )
                assertTrue(
                    "${place.id}: the figure at z=${room.figureZ} is behind the back wall",
                    room.figureZ > -place.radiusMeters
                )
            }
        }
    }

    @Test
    fun placesBigEnoughForThePreferredDistanceFillTheFrameAsDirected() {
        // A place only gets the directed half-to-two-thirds framing if its radius leaves room
        // for the preferred distance. An abandoned place can be as small as 1.8 m - the
        // catalog gives that category the radius of its own base place - and there the shot
        // is tight by necessity, not by mistake.
        var checked = 0
        for (place in catalog().places) {
            if (place.radiusMeters < 3.0) continue
            for (progress in listOf(0.0, 1.0)) {
                val figure = WolfPlaceFraming.cameraFor(place, progress).figureFraction
                assertTrue(
                    "${place.id} at $progress fills $figure of the frame, outside 0.45-0.80",
                    figure in 0.45..0.80
                )
                checked++
            }
        }
        assertTrue("no place was checked", checked > 0)
    }

    @Test
    fun aPlaceTooSmallForThePreferredDistanceGetsATighterShot() {
        for (place in catalog().places) {
            if (place.radiusMeters >= 3.0) continue
            val figure = WolfPlaceFraming.cameraFor(place, 1.0).figureFraction
            assertTrue(
                "${place.id} (${place.radiusMeters} m) fills only $figure of the frame",
                figure >= 0.70
            )
        }
    }

    @Test
    fun aNarrowPlaceFillsTheFrameTighterThanAWideOne() {
        // R-3.12 is about being hemmed in. The two narrow ceilings give different results:
        // a 2.0 m room still fits the figure at about 77% of the frame, while a 1.5 m shaft
        // cannot hold the camera far enough back and the figure overflows the frame. Both
        // are tighter than any wide place, and that is what the check holds.
        val narrow = catalog().places.filter { it.category == PlaceCategory.NARROW_CLOSED }
        val wide = catalog().places.filter { it.category == PlaceCategory.WIDE_CLOSED }
        assertTrue("the catalog has no narrow place", narrow.isNotEmpty())
        assertTrue("the catalog has no wide place", wide.isNotEmpty())
        val tightestWide = wide.minOf { WolfPlaceFraming.cameraFor(it, 1.0).figureFraction }
        for (place in narrow) {
            val figure = WolfPlaceFraming.cameraFor(place, 1.0).figureFraction
            assertTrue(
                "${place.id} fills only $figure of the frame, looser than the tightest wide " +
                    "place at $tightestWide",
                figure >= tightestWide
            )
            assertTrue("${place.id} is looser than 0.70", figure >= 0.70)
        }
    }

    @Test
    fun theCatalogFogIsMappedOntoTheRenderersScale() {
        // The catalog's 0.12-0.70 must land inside 0.02-0.12 for the renderer, in the same
        // order the catalog put it: a denser place stays denser.
        assertEquals(0.02, WolfPlaceFraming.filamentFogDensity(0.12).toDouble(), 0.001)
        assertEquals(0.12, WolfPlaceFraming.filamentFogDensity(0.70).toDouble(), 0.001)
        val narrow = WolfPlaceFraming.filamentFogDensity(0.20)
        val open = WolfPlaceFraming.filamentFogDensity(0.60)
        assertTrue("a denser place did not stay denser", open > narrow)
        for (place in catalog().places) {
            val mapped = WolfPlaceFraming.filamentFogDensity(place.fogDensity)
            assertTrue(
                "${place.id} maps to $mapped, outside the plan's 0.02-0.12 window",
                mapped in 0.02f..0.12f
            )
        }
    }

    @Test
    fun theCeilingOfTheRoomFollowsThePlace() {
        for (place in catalog().places) {
            assertEquals(
                "${place.id} ceiling",
                place.ceilingMeters,
                WolfPlaceFraming.roomFor(place).ceilingMeters,
                0.001
            )
        }
    }

    @Test
    fun theFloorKindChangesTheFloorMaterial() {
        val catalog = catalog()
        val earth = catalog.places.first { it.floorKind == PlaceFloorKind.EARTH }
        val water = catalog.places.firstOrNull { it.floorKind == PlaceFloorKind.WATER }
        assertTrue(
            "earth and water floors look the same",
            WolfPlaceFraming.roomFor(earth).floorColor !=
                (water?.let { WolfPlaceFraming.roomFor(it).floorColor } ?: Triple(0.0, 0.0, 0.0))
        )
        if (water != null) {
            assertTrue(
                "a water floor is not smoother than an earth floor",
                WolfPlaceFraming.roomFor(water).floorRoughness <
                    WolfPlaceFraming.roomFor(earth).floorRoughness
            )
        }
    }
}
