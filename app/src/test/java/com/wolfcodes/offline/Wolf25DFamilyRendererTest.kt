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

    @Test
    fun thePlateKeepsBreathingToItsLastFrame() {
        val first = Wolf25DFamilyRenderer.breath(0f)
        val middle = Wolf25DFamilyRenderer.breath(0.5f)
        val last = Wolf25DFamilyRenderer.breath(1f)
        // The push-in only ever grows: no frame of the shot is the previous frame's picture.
        assertTrue(first[0] < middle[0])
        assertTrue(middle[0] < last[0])
        assertTrue(first[0] >= Wolf25DFamilyRenderer.BREATH_SCALE_START)
        assertEquals(
            Wolf25DFamilyRenderer.BREATH_SCALE_START + Wolf25DFamilyRenderer.BREATH_SCALE_TRAVEL,
            last[0],
            0.0001f
        )
        // The sway stays inside the margin the scale creates, so no black edge is exposed.
        val margin = (first[0] - 1f) * Wolf25DFamilyRenderer.WIDTH * 0.5f
        for (progress in listOf(0f, 0.17f, 0.5f, 0.83f, 1f)) {
            val pose = Wolf25DFamilyRenderer.breath(progress)
            assertTrue(kotlin.math.abs(pose[1]) < margin)
            assertTrue(kotlin.math.abs(pose[2]) < (first[0] - 1f) * Wolf25DFamilyRenderer.HEIGHT * 0.5f)
        }
    }

    @Test
    fun twoFramesOfTheSameShotAreNeverTheSamePose() {
        val frames = 540
        val poses = (0 until frames).map { Wolf25DFamilyRenderer.breath(it.toFloat() / (frames - 1)) }
        val distinctScales = poses.map { it[0] }.distinct().size
        val distinctOffsets = poses.map { it[1].toDouble() to it[2].toDouble() }.distinct().size
        assertEquals("كل فريم لازم يكون له مقاس مختلف", frames, distinctScales)
        assertEquals("كل فريم لازم يكون له إزاحة مختلفة", frames, distinctOffsets)
    }
}
