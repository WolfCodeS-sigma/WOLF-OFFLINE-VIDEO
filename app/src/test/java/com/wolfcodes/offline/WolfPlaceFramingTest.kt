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
        // The framing the map names: R-7.2 puts PUSH_IN at 4.0 m down to 3.0 m, and R-7.3
        // puts the reference lens at 50 degrees. صالة (place-04, 3.6 m radius) is deep enough
        // for both ends, so it takes the distances exactly rather than a solved one.
        //
        // The lens is the one number that moved, and the map's 21/12 entry records why: at 4 m
        // the 50 degree lens framed the model at 0.447 of the frame, but the *rendered* walking
        // figure measured 0.382 of it (segment 1, the run clip, measured 0.382 to 0.399) and
        // R-7.6's floor is 0.40. The lens is now solved so the model is framed at
        // MIN_FRAMED_FIGURE_FRACTION, which measures about 0.44 on the rendered silhouette.
        val hall = catalog().byId("place-04") ?: error("place-04 (صالة) is missing")
        val start = WolfPlaceFraming.cameraFor(hall, 0.0)
        val end = WolfPlaceFraming.cameraFor(hall, 1.0)
        assertEquals(4.0, start.distanceToFigure, 0.05)
        assertEquals(3.0, end.distanceToFigure, 0.05)
        assertEquals(43.6, start.verticalFovDegrees, 0.2)
        // 1.666 m of figure in a 2 * 4 * tan(21.8) = 3.20 m frame, then a 2.40 m frame.
        assertEquals(0.520, start.figureFraction, 0.01)
        assertEquals(0.693, end.figureFraction, 0.01)
        assertEquals(start.verticalFovDegrees, end.verticalFovDegrees, 0.001)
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
                val halfWidth = WolfPlaceFraming.frameWidthAt(
                    camera.distanceToFigure,
                    camera.verticalFovDegrees
                ) / 2.0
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
    fun everyPlaceFramesTheWholeFigureInsideTheDirectedRange() {
        // The rule the render itself is held to: the same range the instrumentation check
        // measures on real frames. Its floor is R-7.6's MEDIUM band, 40% of the frame height;
        // it used to be 0.45, which is not a number the map gives, and R-7.2's 4.0 m start on
        // the 50 degree lens (R-7.3) lands at 0.447 - inside the map's band, outside the old
        // floor. The ceiling stays at 0.80 so a cropped head still fails.
        // A place whose radius cannot hold the camera far enough back is solved with a wider
        // lens instead of a cropped figure - the first full story run shipped six corridor
        // segments with the narrator's head above the top edge because the camera was the
        // only thing being solved.
        for (place in catalog().places) {
            for (progress in listOf(0.0, 0.5, 1.0)) {
                val figure = WolfPlaceFraming.cameraFor(place, progress).figureFraction
                assertTrue(
                    "${place.id} (${place.radiusMeters} m) at $progress fills $figure of the " +
                        "frame, outside 0.40-0.80 (R-7.6 MEDIUM floor)",
                    figure in 0.40..0.80
                )
            }
        }
    }

    @Test
    fun theLensIsSolvedForTheShotAndOnlyWidensWhereTheRoomIsTooSmall() {
        // R-7.7 makes the lens the place's, and the map's 21/12 entry widened what it may do:
        // a room deep enough to hold the 4 m start no longer keeps 50 degrees, because at 4 m
        // that lens framed the rendered figure at 0.382 - under R-7.6's floor. So the lens is
        // solved for the shot: never wider than 60, never so wide that the figure falls under
        // MIN_FRAMED_FIGURE_FRACTION, and still wider than the reference lens in a shaft.
        for (place in catalog().places) {
            val lens = WolfPlaceFraming.cameraFor(place, 1.0).verticalFovDegrees
            assertTrue(
                "${place.id} is shot at $lens degrees, outside the allowed range",
                lens >= 40.0 && lens <= WolfPlaceFraming.WIDEST_VERTICAL_FOV_DEGREES + 0.001
            )
            val framed = WolfPlaceFraming.cameraFor(place, 0.0).figureFraction
            assertTrue(
                "${place.id} frames the figure at $framed where the shot opens, under " +
                    WolfPlaceFraming.MIN_FRAMED_FIGURE_FRACTION.toString(),
                framed >= WolfPlaceFraming.MIN_FRAMED_FIGURE_FRACTION - 0.001
            )
        }
        val shaft = catalog().byId("place-07") ?: error("place-07 (طرقة) is missing")
        assertTrue(
            "the 1.5 m shaft kept the reference lens, so its figure must be cropped",
            WolfPlaceFraming.cameraFor(shaft, 1.0).verticalFovDegrees >
                WolfPlaceFraming.VERTICAL_FOV_DEGREES
        )
    }

    @Test
    fun aNarrowPlaceFillsTheFrameTighterThanAWideOne() {
        // R-3.12 is about being hemmed in: a narrow place still frames the figure larger
        // than any wide place does, it just does it with a wider lens instead of a crop.
        val narrow = catalog().places.filter { it.category == PlaceCategory.NARROW_CLOSED }
        val wide = catalog().places.filter { it.category == PlaceCategory.WIDE_CLOSED }
        assertTrue("the catalog has no narrow place", narrow.isNotEmpty())
        assertTrue("the catalog has no wide place", wide.isNotEmpty())
        val tightestWide = wide.minOf { WolfPlaceFraming.cameraFor(it, 1.0).figureFraction }
        for (place in narrow) {
            val figure = WolfPlaceFraming.cameraFor(place, 1.0).figureFraction
            assertTrue(
                "${place.id} fills $figure of the frame, looser than the tightest wide " +
                    "place at $tightestWide",
                figure >= tightestWide - 0.005
            )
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
