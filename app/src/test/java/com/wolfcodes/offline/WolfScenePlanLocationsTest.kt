package com.wolfcodes.offline

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Local JVM checks that every scene renders in a place the approved catalog actually has.
 *
 * A scene that names a place the catalog does not contain would fail at render time, on the
 * emulator, after the segment's whole job had run. This catches it in a second.
 */
class WolfScenePlanLocationsTest {

    private fun asset(name: String): String {
        val candidates = listOf(File("src/main/assets/story/$name"), File("app/src/main/assets/story/$name"))
        val file = candidates.firstOrNull { it.exists() } ?: error("$name is missing")
        return file.readText(Charsets.UTF_8)
    }

    @Test
    fun everySceneNamesAPlaceTheCatalogHas() {
        val catalog = WolfPlaceCatalogReader.parse(asset("places.json"))
        assertTrue("the catalog is invalid: ${catalog.issues}", catalog.isValid)
        val plan = JSONObject(asset("scene-plan.json"))
        val segments = plan.getJSONArray("segments")
        for (index in 0 until segments.length()) {
            val segment = segments.getJSONObject(index)
            val placeId = segment.optString("locationId")
            assertTrue(
                "segment ${segment.getInt("index")} names no place",
                placeId.isNotEmpty()
            )
            assertTrue(
                "segment ${segment.getInt("index")} names '$placeId', which is not in the catalog",
                catalog.byId(placeId) != null
            )
        }
    }

    @Test
    fun everySceneSaysWhyItHappensThere() {
        val plan = JSONObject(asset("scene-plan.json"))
        val segments = plan.getJSONArray("segments")
        for (index in 0 until segments.length()) {
            val segment = segments.getJSONObject(index)
            assertTrue(
                "segment ${segment.getInt("index")} has no reason for its place",
                segment.optString("locationReason").isNotBlank()
            )
        }
    }

    @Test
    fun theScenesOfOneSceneNumberShareOnePlace() {
        // A scene is one paragraph and one place; its segments are only slices of it, so they
        // must not jump between rooms mid-scene.
        val plan = JSONObject(asset("scene-plan.json"))
        val segments = plan.getJSONArray("segments")
        val byScene = linkedMapOf<Int, String>()
        for (index in 0 until segments.length()) {
            val segment = segments.getJSONObject(index)
            val scene = segment.getInt("scene")
            val place = segment.getString("locationId")
            val existing = byScene[scene]
            if (existing == null) {
                byScene[scene] = place
            } else {
                assertEquals("scene $scene jumps between places", existing, place)
            }
        }
    }
}
