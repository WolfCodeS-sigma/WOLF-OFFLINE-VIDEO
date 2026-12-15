package com.wolfcodes.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Local JVM checks for the place catalog. They run without an emulator, so the parameter
 * rules of R-3.7b, R-3.9, R-3.12, R-3.13 and R-3.15 are verified on every build instead of
 * only when a render happens to be dispatched.
 */
class WolfPlaceCatalogTest {

    private fun catalogJson(): String {
        val candidates = listOf(
            File("src/main/assets/story/places.json"),
            File("app/src/main/assets/story/places.json")
        )
        val file = candidates.firstOrNull { it.exists() }
        assertNotNull("places.json is missing from the assets", file)
        return file!!.readText(Charsets.UTF_8)
    }

    @Test
    fun theShippedCatalogIsValid() {
        val catalog = WolfPlaceCatalogReader.parse(catalogJson())
        assertTrue(
            "the shipped catalog has problems: ${catalog.issues}",
            catalog.isValid
        )
        assertTrue("the catalog is empty", catalog.places.isNotEmpty())
    }

    @Test
    fun everyPlaceSitsInOneOfTheFourCategories() {
        val catalog = WolfPlaceCatalogReader.parse(catalogJson())
        val categories = catalog.places.map { it.category }.toSet()
        assertTrue("no place is in a category", categories.isNotEmpty())
        for (place in catalog.places) {
            assertTrue(
                "${place.id} radius ${place.radiusMeters} outside ${place.category.key}",
                place.radiusMeters >= place.category.minRadiusMeters &&
                    place.radiusMeters <= place.category.maxRadiusMeters
            )
        }
    }

    @Test
    fun aNarrowPlaceDeclaresItsCeiling() {
        val catalog = WolfPlaceCatalogReader.parse(catalogJson())
        for (place in catalog.places.filter { it.category == PlaceCategory.NARROW_CLOSED }) {
            assertTrue("${place.id} has no narrow kind", place.narrowKind != PlaceParameters.NarrowKind.NONE)
            val expected = when (place.narrowKind) {
                PlaceParameters.NarrowKind.CORRIDOR_OR_WELL ->
                    WolfPlaceCatalogReader.NARROW_CORRIDOR_CEILING
                PlaceParameters.NarrowKind.CLOSED_ROOM ->
                    WolfPlaceCatalogReader.NARROW_ROOM_CEILING
                PlaceParameters.NarrowKind.NONE -> -1.0
            }
            assertEquals("${place.id} ceiling", expected, place.ceilingMeters, 0.001)
        }
    }

    @Test
    fun aRadiusOutsideTheCategoryIsRejected() {
        val json = """
            {"places": [{
              "id": "bad-radius",
              "displayName": "x",
              "category": "narrow-closed",
              "narrowKind": "closed-room",
              "radiusMeters": 7.0,
              "ceilingMeters": 3.0,
              "wallColor": [0.01, 0.01, 0.01],
              "floorKind": "earth",
              "plankCount": 0,
              "fogDensity": 0.02,
              "furnitureCount": 0
            }]}
        """.trimIndent()
        val catalog = WolfPlaceCatalogReader.parse(json)
        assertFalse("a 7 m narrow place was accepted", catalog.isValid)
        assertTrue(
            "the reason does not name the radius: ${catalog.issues}",
            catalog.issues.any { it.message.contains("outside narrow-closed") }
        )
    }

    @Test
    fun aPlaceOutsideTheFourCategoriesIsRejected() {
        val json = """
            {"places": [{
              "id": "bad-category",
              "displayName": "x",
              "category": "space-station",
              "radiusMeters": 3.0,
              "ceilingMeters": 3.0,
              "wallColor": [0.01, 0.01, 0.01],
              "floorKind": "earth",
              "plankCount": 0,
              "fogDensity": 0.02,
              "furnitureCount": 0
            }]}
        """.trimIndent()
        val catalog = WolfPlaceCatalogReader.parse(json)
        assertFalse("an unknown category was accepted", catalog.isValid)
        assertTrue(catalog.issues.any { it.message.contains("not one of the four") })
    }

    @Test
    fun fogAboveTheCeilingIsRejected() {
        val json = """
            {"places": [{
              "id": "too-foggy",
              "displayName": "x",
              "category": "open-agri-water",
              "radiusMeters": 7.0,
              "ceilingMeters": 9.0,
              "wallColor": [0.01, 0.01, 0.01],
              "floorKind": "earth",
              "plankCount": 0,
              "fogDensity": 0.30,
              "furnitureCount": 0
            }]}
        """.trimIndent()
        val catalog = WolfPlaceCatalogReader.parse(json)
        assertFalse("fog above 0.12 was accepted", catalog.isValid)
        assertTrue(catalog.issues.any { it.message.contains("above the 0.12 ceiling") })
    }

    @Test
    fun aRecordOverTheByteBudgetIsRejected() {
        val longName = "x".repeat(WolfPlaceCatalogReader.MAX_RECORD_BYTES)
        val json = """
            {"places": [{
              "id": "too-long",
              "displayName": "$longName",
              "category": "wide-closed",
              "radiusMeters": 4.0,
              "ceilingMeters": 3.0,
              "wallColor": [0.01, 0.01, 0.01],
              "floorKind": "earth",
              "plankCount": 0,
              "fogDensity": 0.02,
              "furnitureCount": 0
            }]}
        """.trimIndent()
        val catalog = WolfPlaceCatalogReader.parse(json)
        assertFalse("an oversized record was accepted", catalog.isValid)
        assertTrue(
            "the reason does not mention the budget: ${catalog.issues}",
            catalog.issues.any { it.message.contains("over the 512-byte budget") }
        )
    }

    @Test
    fun fogCoversPartOfTheWallAndNotAllOfIt() {
        // R-3.13's correction: at the maximum density the fog hides roughly half to two
        // thirds of the side edge at 6 to 8 metres, never the whole thing.
        val atSix = WolfPlaceCatalogReader.fogSideCoverage(6.0, 0.12)
        val atEight = WolfPlaceCatalogReader.fogSideCoverage(8.0, 0.12)
        assertTrue("fog covers $atSix of the wall at 6 m, expected at least half", atSix >= 0.50)
        assertTrue("fog covers $atEight of the wall at 8 m, expected at most two thirds", atEight <= 0.67)
    }

    @Test
    fun aPlaceCanBeFoundByIdAndAMissingOneIsReported() {
        val catalog = WolfPlaceCatalogReader.parse(catalogJson())
        val first = catalog.places.first()
        assertNotNull("the catalog cannot find its own first place", catalog.byId(first.id))
        assertEquals(null, catalog.byId("place-that-does-not-exist"))
        val thrown = runCatching { catalog.require("place-that-does-not-exist") }.exceptionOrNull()
        assertTrue(
            "a missing place did not raise",
            thrown is IllegalArgumentException && thrown.message!!.contains("no place")
        )
    }
}
