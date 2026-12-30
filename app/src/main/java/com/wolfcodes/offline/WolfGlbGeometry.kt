package com.wolfcodes.offline

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * How tall a GLB's own geometry is, and where its lowest point sits (R-4.3-هـ).
 *
 * The renderer used to draw every character at a scale derived from one asset's number written
 * into the code - `CHARACTER_ASSET_HEIGHT_METRES = 1.115f`, the demo character's height - on the
 * assumption that the asset named by the plan was that same asset. `scene-plan.json` names
 * `character/wolf-character-walk.glb` instead, and that file measures 1.666 m from its own
 * POSITION accessors, so the figure was drawn 1.494x its size: run 52682868926's framing gate
 * measured the figure at 0.834 of the frame where the acceptance band stops at 0.80.
 *
 * The number belongs to the file, so it is read from the file: the JSON chunk's mesh primitives
 * point at POSITION accessors, and glTF requires those accessors to carry `min` and `max`. That
 * is the only pair of numbers in the document that describes the geometry's extent, so it needs
 * no full glTF parser and no dependency the unit tests cannot run.
 */
internal object WolfGlbGeometry {

    private const val MAGIC = 0x46546C67 // "glTF"
    private const val JSON_CHUNK = 0x4E4F534A

    /** Lowest and highest point of the figure's own part, in the asset's own units. */
    data class Extent(val lowest: Float, val highest: Float) {
        val height: Float get() = highest - lowest
    }

    /**
     * The extent of the whole mesh: the lowest and highest point of every part together.
     *
     * The figure's height is what the renderer has to scale to 1.666 m, and a character is not
     * one primitive: the export splits the body by material, so the tallest single part is a
     * slice of the body and not the body. Run 52682868926 measured the consequence of guessing
     * (`height 0.834` against a band that stops at 0.80); the union is the number the framing
     * gate itself uses.
     */
    fun extent(bytes: ByteArray): Extent? {
        val doc = jsonChunk(bytes) ?: return null
        val positions = positionAccessors(doc)
        if (positions.isEmpty()) return null
        val accessors = accessorEntries(doc)
        var lowest = Float.MAX_VALUE
        var highest = -Float.MAX_VALUE
        for (index in positions) {
            val entry = accessors.getOrNull(index) ?: continue
            val min = vector(entry, "min") ?: continue
            val max = vector(entry, "max") ?: continue
            lowest = minOf(lowest, min[1])
            highest = maxOf(highest, max[1])
        }
        if (lowest == Float.MAX_VALUE || highest == -Float.MAX_VALUE) return null
        if (highest <= lowest) return null
        return Extent(lowest, highest)
    }

    /** The height alone, or null when the document does not say. */
    fun height(bytes: ByteArray): Float? = extent(bytes)?.height

    private fun jsonChunk(bytes: ByteArray): String? {
        if (bytes.size < 20) return null
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (buffer.int != MAGIC) return null
        buffer.int // version
        buffer.int // total length
        while (buffer.remaining() >= 8) {
            val length = buffer.int
            val type = buffer.int
            if (length < 0 || length > buffer.remaining()) return null
            if (type == JSON_CHUNK) {
                val json = ByteArray(length)
                buffer.get(json)
                return String(json, Charsets.UTF_8)
            }
            buffer.position(buffer.position() + length)
        }
        return null
    }

    /**
     * The accessor index each mesh primitive uses for POSITION.
     *
     * Only `primitives[].attributes` counts: the same document also names POSITION inside every
     * morph target's `targets[]`, and those accessors hold deltas around zero, not geometry. A
     * plain search for the word measured the demo asset at 1.869 m and failed its own test.
     */
    private fun positionAccessors(doc: String): List<Int> {
        val found = mutableListOf<Int>()
        var cursor = 0
        while (true) {
            val at = doc.indexOf("\"attributes\"", cursor)
            if (at < 0) break
            val open = doc.indexOf('{', at)
            if (open < 0) break
            var depth = 0
            var end = open
            for (index in open until doc.length) {
                when (doc[index]) {
                    '{' -> depth += 1
                    '}' -> {
                        depth -= 1
                        if (depth == 0) {
                            end = index
                            break
                        }
                    }
                }
            }
            val block = doc.substring(open, (end + 1).coerceAtMost(doc.length))
            Regex("\"POSITION\"\\s*:\\s*(\\d+)").find(block)?.let {
                found += it.groupValues[1].toInt()
            }
            cursor = end + 1
        }
        return found
    }

    /** Every accessor object, in accessor order. */
    private fun accessorEntries(doc: String): List<String> {
        val start = doc.indexOf("\"accessors\":[")
        if (start < 0) return emptyList()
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
                    if (depth == 0 && from >= 0) {
                        entries += array.substring(from, index + 1)
                        if (index + 1 < array.length && array[index + 1] == ']') break
                    }
                }
            }
        }
        return entries
    }

    private fun vector(entry: String, key: String): FloatArray? {
        val match = Regex("\"$key\"\\s*:\\s*\\[([^\\]]+)\\]").find(entry) ?: return null
        val parts = match.groupValues[1].split(',')
        if (parts.size < 3) return null
        val values = FloatArray(3)
        for (index in 0 until 3) {
            values[index] = parts[index].trim().toFloatOrNull() ?: return null
        }
        return values
    }
}
