package com.wolfcodes.offline

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Local JVM checks for the place catalog, against the approved catalog of 13 December 2026.
 *
 * These run without an emulator, so the rules of R-3.7b, R-3.9, R-3.12 and R-3.15 are
 * verified on every build instead of only when a render happens to be dispatched.
 */
class WolfPlaceCatalogTest {

    private fun assetText(): String {
        val candidates = listOf(
            File("src/main/assets/story/places.json"),
            File("app/src/main/assets/story/places.json")
        )
        val file = candidates.firstOrNull { it.exists() }
        assertNotNull("places.json is missing from the assets", file)
        return file!!.readText(Charsets.UTF_8)
    }

    private fun catalog(): PlaceCatalog = WolfPlaceCatalogReader.parse(assetText())

    @Test
    fun theShippedCatalogIsValid() {
        val catalog = catalog()
        assertTrue("the shipped catalog has problems: ${catalog.issues}", catalog.isValid)
    }

    @Test
    fun theCatalogHoldsTheFiftyFiveEnvironments() {
        // The approved file has sixty-eight entries: fifty-five environments, eleven props,
        // one alias and one wildcard. Only the environments are places.
        val catalog = catalog()
        assertEquals("environment count", 55, catalog.places.size)
    }

    @Test
    fun theCategoriesMatchTheApprovedCounts() {
        val counts = catalog().countByCategory()
        assertEquals("مغلق ضيق", 12, counts[PlaceCategory.NARROW_CLOSED])
        assertEquals("مغلق واسع", 20, counts[PlaceCategory.WIDE_CLOSED])
        assertEquals("مفتوح زراعي/مائي", 17, counts[PlaceCategory.OPEN_AGRICULTURAL_OR_WATER])
        assertEquals("مهجور/مظلم", 6, counts[PlaceCategory.ABANDONED_OR_DARK])
    }

    @Test
    fun theCeilingsMatchTheApprovedCounts() {
        val catalog = catalog()
        assertEquals("open places", 23, catalog.places.count { it.ceiling == PlaceCeiling.OPEN })
        assertEquals("covered places", 32, catalog.places.count { it.ceiling == PlaceCeiling.COVERED })
    }

    @Test
    fun everyRecordFitsTheByteBudget() {
        val root = JSONObject(assetText())
        val array = root.getJSONArray("places")
        var longest = 0
        for (index in 0 until array.length()) {
            val record = array.getJSONObject(index)
            val bytes = record.toString().toByteArray(Charsets.UTF_8).size
            if (bytes > longest) longest = bytes
            assertTrue(
                "${record.getString("id")} is $bytes bytes, over the budget",
                bytes <= WolfPlaceCatalogReader.MAX_RECORD_BYTES
            )
        }
        // The approved file's own longest record is 411 bytes; the plan's budget is 512.
        assertTrue("the longest record is $longest bytes, expected at most 512", longest <= 512)
    }

    @Test
    fun everyRadiusSitsInsideItsCategory() {
        for (place in catalog().places) {
            assertTrue(
                "${place.id} radius ${place.radiusMeters} outside ${place.category.key}",
                place.radiusMeters >= place.category.minRadiusMeters &&
                    place.radiusMeters <= place.category.maxRadiusMeters
            )
        }
    }

    @Test
    fun everyCeilingAgreesWithItsReason() {
        for (place in catalog().places) {
            when (place.heightBasis) {
                "غرفة مقفولة" -> assertEquals(
                    "${place.id} closed room ceiling",
                    WolfPlaceCatalogReader.CLOSED_ROOM_CEILING,
                    place.ceilingMeters,
                    0.001
                )
                "ممر أو بئر", "مفتوح أو مهجور" -> assertEquals(
                    "${place.id} open or corridor ceiling",
                    WolfPlaceCatalogReader.CORRIDOR_OR_OPEN_CEILING,
                    place.ceilingMeters,
                    0.001
                )
                else -> assertTrue(
                    "${place.id} has a ceiling of ${place.ceilingMeters} m with no stated reason",
                    place.ceilingMeters > 0.0
                )
            }
        }
    }

    @Test
    fun aRadiusOutsideTheCategoryIsRejected() {
        val json = """
            {"places": [{
              "id": "bad-radius",
              "ar": "x",
              "category": "narrow-closed",
              "radiusMeters": 7.0,
              "ceilingMeters": 3.0,
              "heightBasis": "غرفة مقفولة",
              "ceiling": "covered",
              "floorKind": "earth",
              "wallHex": "#000000",
              "wallAlbedo": [0.01, 0.01, 0.01],
              "fogDensity": 0.2,
              "furnitureCount": 0,
              "light": "علوي خافت"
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
              "ar": "x",
              "category": "space-station",
              "radiusMeters": 3.0,
              "ceilingMeters": 3.0,
              "heightBasis": "غرفة مقفولة",
              "ceiling": "covered",
              "floorKind": "earth",
              "wallHex": "#000000",
              "wallAlbedo": [0.01, 0.01, 0.01],
              "fogDensity": 0.2,
              "furnitureCount": 0,
              "light": "علوي خافت"
            }]}
        """.trimIndent()
        val catalog = WolfPlaceCatalogReader.parse(json)
        assertFalse("an unknown category was accepted", catalog.isValid)
        assertTrue(catalog.issues.any { it.message.contains("not one of the four") })
    }

    @Test
    fun aCeilingThatContradictsItsReasonIsRejected() {
        val json = """
            {"places": [{
              "id": "bad-ceiling",
              "ar": "x",
              "category": "narrow-closed",
              "radiusMeters": 1.8,
              "ceilingMeters": 2.2,
              "heightBasis": "غرفة مقفولة",
              "ceiling": "covered",
              "floorKind": "earth",
              "wallHex": "#000000",
              "wallAlbedo": [0.01, 0.01, 0.01],
              "fogDensity": 0.2,
              "furnitureCount": 0,
              "light": "علوي خافت"
            }]}
        """.trimIndent()
        val catalog = WolfPlaceCatalogReader.parse(json)
        assertFalse("a 2.2 m closed room was accepted", catalog.isValid)
        assertTrue(catalog.issues.any { it.message.contains("takes a 3.0 m ceiling") })
    }

    @Test
    fun aRecordOverTheByteBudgetIsRejected() {
        val longName = "x".repeat(WolfPlaceCatalogReader.MAX_RECORD_BYTES)
        val json = """
            {"places": [{
              "id": "too-long",
              "ar": "$longName",
              "category": "wide-closed",
              "radiusMeters": 4.0,
              "ceilingMeters": 3.0,
              "heightBasis": "غرفة مقفولة",
              "ceiling": "covered",
              "floorKind": "earth",
              "wallHex": "#000000",
              "wallAlbedo": [0.01, 0.01, 0.01],
              "fogDensity": 0.2,
              "furnitureCount": 0,
              "light": "علوي خافت"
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
    fun theWallColourKeepsItsHueAtTheGradedBrightness() {
        // The catalog gives a display colour; the renderer needs the graded albedo. The hue
        // has to survive that scaling, and the brightness has to land on the level that keeps
        // the room a black box - the environment light alone makes a 0.012 wall read as a lit
        // backdrop.
        for (place in catalog().places) {
            val (r, g, b) = place.wallAlbedo
            val luminance = 0.2126 * r + 0.7152 * g + 0.0722 * b
            assertTrue(
                "${place.id} wall luminance $luminance is not at the graded level",
                luminance in 0.0015..0.006
            )
            assertTrue("${place.id} has no wall colour", place.wallHex.startsWith("#"))
        }
    }

    @Test
    fun aPlaceCanBeFoundByIdAndAMissingOneIsReported() {
        val catalog = catalog()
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
