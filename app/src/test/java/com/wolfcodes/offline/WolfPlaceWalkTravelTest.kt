package com.wolfcodes.offline

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * How much room every place in the approved catalogue leaves the figure to walk.
 *
 * A place's radius decides where the figure starts and where its travel has to end, so the
 * travel is arithmetic and does not need a render: `startX` is half a radius to the left of
 * the middle, and the mark is [WolfPlaceFraming.FIGURE_STOP_METRES] unless the wall is nearer
 * than that. A room whose radius is small enough gives the figure nowhere to walk - the first
 * sequence run measured a 2.0 m bedroom reaching its mark on frame 6 and a 1.5 m corridor with
 * no travel at all - and those shots have to be directed as standing shots instead of walking
 * shots.
 *
 * Mostafa's decision (19/12): the catalogue's sizes are closed and are not changed for the
 * renderer's convenience. The shot is what adapts, so this test exists to name, on the record,
 * which places cannot carry a walking shot.
 */
class WolfPlaceWalkTravelTest {

    private fun catalog(): PlaceCatalog {
        val candidates = listOf(
            File("src/main/assets/story/places.json"),
            File("app/src/main/assets/story/places.json")
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("places.json is missing from the assets")
        return WolfPlaceCatalogReader.parse(file.readText(Charsets.UTF_8))
    }

    /** The travel the renderer gives a place, in metres, from the same arithmetic. */
    private fun travelMetres(place: PlaceParameters): Double {
        val startX = WolfPlaceFraming.figureXFor(place, 0.0)
        val stopX = WolfWalkTimeline.stopMark(
            startX = startX,
            wallLimit = WolfPlaceFraming.maxTravelFor(place),
            preferredMark = WolfPlaceFraming.FIGURE_STOP_METRES
        )
        return stopX - startX
    }

    @Test
    fun everyPlaceIsClassifiedByTheTravelItGivesTheFigure() {
        val places = catalog().places
        assertTrue("the catalogue is empty", places.isNotEmpty())

        // One walking cycle of the baked clip covers 0.79 m, so half of it is the shortest
        // travel that can carry a step rather than a shuffle.
        val noWalk = mutableListOf<String>()
        val shortWalk = mutableListOf<String>()
        val report = StringBuilder()
        for (place in places.sortedBy { it.radiusMeters }) {
            val travel = travelMetres(place)
            val line = "%-10s %-6s r=%.2f travel=%.3f m".format(
                place.id,
                place.category.key,
                place.radiusMeters,
                travel
            )
            report.appendLine(line)
            when {
                travel <= 0.05 -> noWalk += place.id
                travel < 0.40 -> shortWalk += place.id
            }
        }
        println("places and the travel they give the figure:")
        println(report.toString())
        println("no walking shot possible (travel <= 0.05 m): ${noWalk.size} -> $noWalk")
        println("too short for a step (0.05..0.40 m): ${shortWalk.size} -> $shortWalk")

        // The reference place the milestone was graded on has to keep its full approach.
        val hall = places.first { it.id == "place-04" }
        assertTrue("place-04 lost its walk", travelMetres(hall) > 0.9)
    }
}
