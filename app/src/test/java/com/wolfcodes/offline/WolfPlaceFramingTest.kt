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
        // The framing the map names: R-7.2 puts PUSH_IN at 3.6 m down to 3.0 m (Mostafa,
        // 22/12), and R-7.3 puts the reference lens at 50 degrees. صالة (place-04, 3.6 m
        // radius) is deep enough for both ends, so it takes the distances exactly.
        //
        // At 4 m the 50 degree lens framed the rendered walking figure at 0.382, under
        // R-7.6's 0.40 floor; the fix chosen on 22/12 is the shorter opening with the lens
        // kept, which frames the model at 0.496 and measures about 0.424 on the silhouette.
        val hall = catalog().byId("place-04") ?: error("place-04 (صالة) is missing")
        val start = WolfPlaceFraming.cameraFor(hall, 0.0)
        val end = WolfPlaceFraming.cameraFor(hall, 1.0)
        assertEquals(3.6, start.distanceToFigure, 0.05)
        assertEquals(3.0, end.distanceToFigure, 0.05)
        assertEquals(50.0, start.verticalFovDegrees, 0.2)
        // 1.666 m of figure in a 2 * 3.6 * tan(25) = 3.36 m frame, then a 2.80 m frame.
        assertEquals(0.496, start.figureFraction, 0.01)
        assertEquals(0.595, end.figureFraction, 0.01)
        assertEquals(start.verticalFovDegrees, end.verticalFovDegrees, 0.001)
    }

    @Test
    fun theFigureLandsOnTheRightThirdInEveryPlace() {
        for (place in catalog().places) {
            for (progress in listOf(0.0, 0.25)) {
                // Before the peak the look-at is exactly a third of the frame width off the
                // figure: this is the composition the pushed and trucked shots both pass with.
                val camera = WolfPlaceFraming.cameraFor(place, progress)
                assertTrue(
                    "${place.id}: the look-at is not left of the figure at $progress",
                    camera.lookAtX < 0.0
                )
                assertEquals(
                    "${place.id} at $progress: the figure is not a third off centre",
                    WolfPlaceFraming.LOOK_AT_LEFT_FRACTION,
                    offsetFraction(camera),
                    0.001
                )
            }
            for (progress in listOf(0.5, 1.0)) {
                // Past the peak the shot carries the deliberate held-camera shake, so the same
                // composition is asserted with the shake's own amplitude as the tolerance: the
                // figure stays on the right third instead of being pinned to the millimetre.
                val camera = WolfPlaceFraming.cameraFor(place, progress)
                assertTrue(
                    "${place.id}: the look-at is not left of the figure at $progress",
                    camera.lookAtX < 0.0
                )
                assertEquals(
                    "${place.id} at $progress: the shake moved the figure off the right third",
                    WolfPlaceFraming.LOOK_AT_LEFT_FRACTION,
                    offsetFraction(camera),
                    0.03
                )
            }
        }
    }

    /** How far the look-at sits off the figure, as a fraction of the frame's half width. */
    private fun offsetFraction(camera: WolfPlaceFraming.Camera): Double {
        val halfWidth = WolfPlaceFraming.frameWidthAt(
            camera.distanceToFigure,
            camera.verticalFovDegrees
        ) / 2.0
        return (-camera.lookAtX) / halfWidth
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
        // R-7.7 makes the lens the place's. Since 22/12 the shot opens at 3.6 m, where the 50
        // degree lens keeps the figure at 0.496 and clears R-7.6 - so the deep rooms use the
        // reference lens and only a shaft too shallow to stand back in widens past it.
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
