package com.wolfcodes.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The film's character is a man, not a grey solid.
 *
 * `character/mpfb-human-mixamo.glb` shipped with one material at (0.8, 0.8, 0.8) and no texture,
 * and the demo film's frames showed a grey-blue statue instead of a person (the frame kept at
 * /downloads/film9f/f_20.png, and the frames of run 52461041256). `scripts/bake-human-material.py`
 * separates the mesh's own parts and gives each one the recipe the project already uses on its
 * rigged character asset. This test holds that result, so a rebuild that puts the single grey
 * material back fails here instead of on a render that costs an hour.
 */
class WolfCharacterMaterialTest {

    private val glb = listOf(
        File("src/main/assets/character/mpfb-human-mixamo.glb"),
        File("app/src/main/assets/character/mpfb-human-mixamo.glb"),
    ).firstOrNull { it.exists() } ?: error("the character GLB is not in the tree")

    private fun json(): String {
        val bytes = glb.readBytes()
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("glTF", 0x46546C67, buffer.int)
        buffer.int
        val length = buffer.int
        var offset = 12
        while (offset < length) {
            val size = buffer.getInt(offset)
            val kind = buffer.getInt(offset + 4)
            if (kind == 0x4E4F534A) {
                val chunk = ByteArray(size)
                System.arraycopy(bytes, offset + 8, chunk, 0, size)
                return String(chunk, Charsets.UTF_8)
            }
            offset += 8 + size + ((4 - size % 4) % 4)
        }
        error("the GLB has no JSON chunk")
    }

    /** Every accessor, as its own JSON object, in accessor order. */
    private fun accessorEntries(doc: String): List<String> {
        val start = doc.indexOf("\"accessors\":[")
        assertTrue("the GLB has no accessors", start >= 0)
        val array = doc.substring(start + "\"accessors\":[".length)
        val entries = mutableListOf<String>()
        var depth = 0
        var from = -1
        for (index in array.indices) {
            when (array[index]) {
                '{' -> {
                    if (depth == 0) from = index
                    depth++
                }
                '}' -> {
                    depth--
                    if (depth == 0) {
                        entries += array.substring(from, index + 1)
                        if (index + 1 < array.length && array[index + 1] == ']') break
                    }
                }
            }
        }
        return entries
    }

    /** The `count` of every accessor, in accessor order. */
    private fun accessorCounts(doc: String): List<Int> =
        accessorEntries(doc).map { entry ->
            Regex("\"count\":(\\d+)").find(entry)?.groupValues?.get(1)?.toInt()
                ?: error("an accessor has no count: $entry")
        }

    private fun meshJson(doc: String): String {
        val start = doc.indexOf("\"meshes\":[")
        assertTrue("the GLB has no meshes", start >= 0)
        return doc.substring(start)
    }

    @Test
    fun theCharacterCarriesSkinClothShoeAndEyeMaterials() {
        val doc = json()
        val expected = linkedMapOf(
            "human_skin" to floatArrayOf(0.52f, 0.36f, 0.29f),
            "human_cloth" to floatArrayOf(0.075f, 0.070f, 0.064f),
            "human_shoe" to floatArrayOf(0.020f, 0.018f, 0.016f),
            "human_eye" to floatArrayOf(0.006f, 0.006f, 0.007f),
        )
        for ((name, colour) in expected) {
            val at = doc.indexOf("\"name\":\"$name\"")
            assertTrue("$name is missing from the GLB", at >= 0)
            val factorAt = doc.indexOf("\"baseColorFactor\":[", at)
            assertTrue("$name has no base colour", factorAt >= 0)
            val numbers = doc.substring(factorAt + "\"baseColorFactor\":[".length, doc.indexOf(']', factorAt))
                .split(',')
                .map { it.trim().toFloat() }
            assertEquals("$name red", colour[0], numbers[0], 0.0005f)
            assertEquals("$name green", colour[1], numbers[1], 0.0005f)
            assertEquals("$name blue", colour[2], numbers[2], 0.0005f)
            // The grey solid this replaced was 0.8 on all three channels at roughness 0.5.
            assertTrue(
                "$name is still the grey solid (${numbers[0]}, ${numbers[1]}, ${numbers[2]})",
                numbers[0] < 0.6f && numbers[1] < 0.6f && numbers[2] < 0.6f,
            )
        }
    }

    @Test
    fun everyPartOfTheBodyIsDrawnByOneOfThoseMaterials() {
        val mesh = meshJson(json())
        val materials = Regex("\"material\":(\\d+)").findAll(mesh).map { it.groupValues[1].toInt() }.toList()
        assertEquals("the mesh should be cut into four parts", 4, materials.size)
        assertEquals(setOf(0, 1, 2, 3), materials.toSet())
        // Ten morph targets per part: the shape keys travel with the cut, not only with the
        // part the baker happened to write first.
        assertEquals(4, Regex("\"targets\":\\[").findAll(mesh).count())
    }

    @Test
    fun theShippedCharacterIsAsTallAsTheRendererAssumes() {
        // WolfFilamentShotRenderer scales the figure to WolfPlaceFraming.FIGURE_HEIGHT = 1.666
        // using the height WolfGlbGeometry reads out of the asset, so the asset's own rest height
        // is what every framing number lands on. The body is cut into one primitive per material,
        // so the height is the union of all of them: the re-rigged export (PR #167) puts the head
        // and the boots in different primitives, and the first one alone measures 0.73 m.
        val doc = json()
        val mesh = meshJson(doc)
        val accessors = accessorEntries(doc)
        val positions = Regex("\"POSITION\":(\\d+)").findAll(mesh).map { it.groupValues[1].toInt() }.toList()
        assertTrue("the mesh has no POSITION attribute", positions.isNotEmpty())
        var lowY = Float.MAX_VALUE
        var highY = -Float.MAX_VALUE
        for (index in positions) {
            val entry = accessors[index]
            val min = Regex("\"min\":\\[([^\\]]+)\\]").find(entry)?.groupValues?.get(1)
                ?: error("the POSITION accessor has no min: $entry")
            val max = Regex("\"max\":\\[([^\\]]+)\\]").find(entry)?.groupValues?.get(1)
                ?: error("the POSITION accessor has no max: $entry")
            lowY = minOf(lowY, min.split(',').map { it.trim().toFloat() }[1])
            highY = maxOf(highY, max.split(',').map { it.trim().toFloat() }[1])
        }
        assertEquals("the character's height in metres", 1.695f, highY - lowY, 0.02f)
    }

    @Test
    fun theCutKeepsEveryTriangleOfTheOriginalMesh() {
        val doc = json()
        val counts = accessorCounts(doc)
        val used = Regex("\"indices\":(\\d+)").findAll(meshJson(doc)).map { it.groupValues[1].toInt() }.toList()
        assertEquals(4, used.size)
        // 36,972 triangles in the shipped mesh; the four parts must add back up to it.
        assertEquals("the cut dropped or duplicated triangles", 110916, used.sumOf { counts[it] })
    }
}
