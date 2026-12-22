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
            7,
            coverage.uncovered.size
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
}
