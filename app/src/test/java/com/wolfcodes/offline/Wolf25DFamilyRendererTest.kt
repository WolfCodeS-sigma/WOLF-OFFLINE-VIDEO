package com.wolfcodes.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * The 2.5D families, pinned to the assets that draw them (item 9.5).
 *
 * A family is only "covered" when a frame can actually come out of it, so this test holds the
 * three things a frame needs: a still that ships inside the APK, a registry entry whose licence
 * allows it in a commercial film, and a hash that matches the bytes on disk. A path that exists
 * in a list but not in the APK is exactly the state the owner ruled out.
 */
class Wolf25DFamilyRendererTest {

    /** The families the owner named, in his order: forest, ruins, cave, cemetery, prison, hotel, store. */
    private val expected = listOf("forest", "ruins", "cave", "cemetery", "prison", "hotel", "store", "tomb")

    private fun assetFile(path: String): File? = listOf(
        File("src/main/assets/$path"),
        File("app/src/main/assets/$path")
    ).firstOrNull { it.exists() }

    private fun registryJson(): String? = listOf(
        File("src/main/assets/assets-registry.json"),
        File("app/src/main/assets/assets-registry.json")
    ).firstOrNull { it.exists() }?.readText(Charsets.UTF_8)

    @Test
    fun theOwnerSevenFamiliesAreTheOnesTheRendererDraws() {
        assertEquals(expected, Wolf25DFamilyRenderer.FAMILIES.map { it.id })
        assertEquals(8, Wolf25DFamilyRenderer.FAMILIES.map { it.background }.distinct().size)
        assertTrue(Wolf25DFamilyRenderer.handles("forest"))
        assertNull(Wolf25DFamilyRenderer.family("sea"))
        assertNull(Wolf25DFamilyRenderer.backgroundPath("sea"))
    }

    @Test
    fun everyFamilyHasAStillThatShipsAndMatchesItsRecordedHash() {
        val json = registryJson() ?: return
        val entries = WolfAssetRegistry.parse(json)
        for (family in Wolf25DFamilyRenderer.FAMILIES) {
            val file = assetFile(family.background)
            assertNotNull("خلفية ${family.id} مش موجودة في الـAPK: ${family.background}", file)
            val bytes = file!!.readBytes()
            val found = entries.firstOrNull { it.path == family.background }
            assertNotNull("خلفية ${family.id} مش مسجّلة في assets-registry.json", found)
            val entry = found!!
            assertTrue(
                "ترخيص ${family.id} لازم يسمح بالاستخدام التجاري: ${entry.licence}",
                entry.commercialUse
            )
            assertTrue(
                "خلفية ${family.id} لازم تكون CC0: ${entry.licence}",
                entry.licence.startsWith("CC0")
            )
            assertEquals(
                "بصمة ${family.id} مش مطابقة للملف اللي بيتشحن",
                entry.sha256.lowercase(),
                MessageDigest.getInstance("SHA-256").digest(bytes)
                    .joinToString("") { "%02x".format(it) }
            )
        }
    }

    @Test
    fun theFamiliesTheCatalogLeavesEmptyAreAllDrawnHere() {
        val places = listOf(
            File("src/test/resources/places.json"),
            File("app/src/test/resources/places.json")
        ).firstOrNull { it.exists() }?.readText(Charsets.UTF_8) ?: return
        val coverage = WolfEnvironmentCoverage.analyse(places)
        val routed = WolfEnvironmentCoverage.route(coverage)
        val empty = routed.filterValues { it == WolfEnvironmentCoverage.Route.TWO_AND_HALF_D }.keys
        val drawn = Wolf25DFamilyRenderer.FAMILIES.map { it.id }.toSet()
        // An empty family either has a still that draws it or is named here with the reason.
        // Naming the gap is the point: a family that silently loses its still would otherwise
        // read as covered because a path in a list is not a frame.
        // Every family the catalog leaves empty now has a still that draws it: the tomb's
        // arrived last (Poly Haven's Scythian Tombs, CC0), so there is no named gap left.
        val namedGaps = emptySet<String>()
        assertEquals(
            "عائلات مفيهاش مكان ومش متغطية: " + (empty - drawn - namedGaps).joinToString(),
            empty,
            (empty intersect drawn) + (empty intersect namedGaps)
        )
        // The catalog serves cemetery and hotel through places, but the owner asked for those
        // two through this path as well, so the renderer holds more than the empty families.
        assertTrue(drawn.containsAll(empty - namedGaps))
        assertTrue(empty.isNotEmpty())
    }
}
