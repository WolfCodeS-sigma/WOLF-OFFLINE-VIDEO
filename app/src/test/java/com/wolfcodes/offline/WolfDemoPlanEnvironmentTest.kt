package com.wolfcodes.offline

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R-3.33: the forest segment is an Egyptian place from the catalog, not a cube-built forest.
 *
 * Mostafa's decision of 26/12: a forest built from cubes and cylinders is rejected, and the
 * forest segment is replaced with one of the fifty-five catalog places that serves the Egyptian
 * setting of «حارة الست سعاد» - an abandoned plot or a night rural road.
 */
class WolfDemoPlanEnvironmentTest {

    private val plan = JSONObject(
        File("src/main/assets/story/demo-90s-plan.json").readText(Charsets.UTF_8)
    )

    private val places = JSONObject(
        File("src/main/assets/story/places.json").readText(Charsets.UTF_8)
    ).getJSONArray("places")

    private fun placeRecord(id: String): JSONObject? {
        for (index in 0 until places.length()) {
            val record = places.getJSONObject(index)
            if (record.getString("id") == id) return record
        }
        return null
    }

    @Test
    fun `the second scene is a catalog place, not a built family`() {
        val segment = plan.getJSONArray("segments").getJSONObject(1)
        assertEquals("the second scene is the rural road", "place-31", segment.getString("locationId"))
        assertTrue(
            "a catalog place carries no 2.5D family",
            !segment.has("environmentFamily") || segment.optString("environmentFamily").isBlank()
        )
        val place = placeRecord(segment.getString("locationId"))
        assertTrue("place-31 is in the approved fifty-five-place catalog", place != null)
        assertEquals("طريق ريفي", place!!.getString("ar"))
    }

    @Test
    fun `no segment builds a forest`() {
        val segments = plan.getJSONArray("segments")
        for (index in 0 until segments.length()) {
            val segment = segments.getJSONObject(index)
            assertTrue(
                "segment ${segment.optInt("index")} still builds a forest",
                segment.optString("environmentFamily") != "forest"
            )
        }
    }
}
