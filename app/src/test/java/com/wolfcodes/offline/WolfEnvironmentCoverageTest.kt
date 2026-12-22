package com.wolfcodes.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The coverage matrix over the approved catalog.
 *
 * The ratchet: the catalog serves seven families fewer than the plan's list needs, and this test
 * pins that number. Adding places for a family lowers it; a change that loses a family raises it
 * and fails here instead of being discovered by a story that needs the missing place.
 */
class WolfEnvironmentCoverageTest {

    private val placesJson: String by lazy {
        javaClass.classLoader!!.getResource("places.json")?.readText(Charsets.UTF_8) ?: ""
    }

    @Test
    fun theCatalogIsContinuousAndEveryPlaceFitsItsCategoryRadius() {
        val coverage = WolfEnvironmentCoverage.analyse(placesJson)
        assertEquals(55, coverage.totalPlaces)
        assertTrue(
            "violations: " + coverage.violations.joinToString("; "),
            coverage.violations.isEmpty()
        )
    }

    @Test
    fun theMatrixNamesTheFamiliesNoPlaceServes() {
        val coverage = WolfEnvironmentCoverage.analyse(placesJson)
        assertEquals(16, coverage.perFamily.size)
        assertEquals(
            "the number of families with no place must fall as places are added",
            6,
            coverage.uncovered.size
        )
        // The 13 places that had no family are classified now, not left aside (9.5).
        assertEquals(
            "every place must belong to a family: " + coverage.unclassified.joinToString(),
            0,
            coverage.unclassified.size
        )
        assertTrue("forest has no place", coverage.uncovered.contains("forest"))
        assertTrue("caves have no place", coverage.uncovered.contains("cave"))
        assertEquals(
            "every place is either in a family or explicitly unclassified",
            coverage.totalPlaces,
            coverage.perFamily.values.sumOf { it.size } + coverage.unclassified.size
        )
    }

    @Test
    fun aPlaceOutsideItsCategoryRadiusIsAViolationNotANote() {
        val json = """
            {"places":[{"id":"place-99","ar":"أوضة","category":"narrow-closed","radiusMeters":4.2,
            "ceilingMeters":3.0,"floorKind":"tile","wallHex":"#101010","fogDensity":0.2}]}
        """.trimIndent()
        val coverage = WolfEnvironmentCoverage.analyse(json)
        assertEquals(1, coverage.violations.size)
        assertTrue(coverage.violations.first().contains("place-99"))
    }

    @Test
    fun everyFamilyIsRoutedToTheEngineThatCanDrawIt() {
        val coverage = WolfEnvironmentCoverage.analyse(placesJson)
        val routes = WolfEnvironmentCoverage.route(coverage)
        assertEquals(WolfEnvironmentCoverage.FAMILIES.size, routes.size)
        // The families with no place are the ones the 2.5D engine draws; the rest are 3D.
        val twoD = routes.filterValues { it == WolfEnvironmentCoverage.Route.TWO_AND_HALF_D }.keys
        assertEquals(coverage.uncovered.toSet(), twoD)
        assertEquals(
            WolfEnvironmentCoverage.FAMILIES.size - coverage.uncovered.size,
            routes.count { it.value == WolfEnvironmentCoverage.Route.FILAMENT_3D }
        )
    }
}
