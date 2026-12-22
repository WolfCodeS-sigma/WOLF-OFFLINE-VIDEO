package com.wolfcodes.offline

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The animation clips a GLB actually carries (item 9.6).
 *
 * A plan can ask for any motion it likes; whether the asset can play it is a property of the file.
 * This reads the JSON chunk of a binary glTF and returns the clip names, so a requested motion is
 * checked against the asset instead of being assumed to exist and silently rendering as a still
 * figure - which is exactly what an idle request against a walk-only model looks like.
 */
internal object WolfGlbAnimations {

    private const val MAGIC = 0x46546C67 // "glTF"
    private const val JSON_CHUNK = 0x4E4F534A

    fun clips(bytes: ByteArray): List<String> {
        if (bytes.size < 20) return emptyList()
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (buffer.int != MAGIC) return emptyList()
        buffer.int // version
        buffer.int // total length
        while (buffer.remaining() >= 8) {
            val length = buffer.int
            val type = buffer.int
            if (length < 0 || length > buffer.remaining()) return emptyList()
            if (type == JSON_CHUNK) {
                val json = ByteArray(length)
                buffer.get(json)
                return names(json.toString(Charsets.UTF_8))
            }
            buffer.position(buffer.position() + length)
        }
        return emptyList()
    }

    fun clipsOf(file: File): List<String> =
        if (file.isFile) runCatching { clips(file.readBytes()) }.getOrDefault(emptyList()) else emptyList()

    /** Reads only the animation names, without a full JSON parser: the file is not ours to trust. */
    private fun names(json: String): List<String> {
        val start = json.indexOf("\"animations\"")
        if (start < 0) return emptyList()
        val arrayStart = json.indexOf('[', start)
        if (arrayStart < 0) return emptyList()
        var depth = 0
        var end = arrayStart
        for (index in arrayStart until json.length) {
            when (json[index]) {
                '[' -> depth += 1
                ']' -> {
                    depth -= 1
                    if (depth == 0) {
                        end = index
                        break
                    }
                }
            }
        }
        val block = json.substring(arrayStart, (end + 1).coerceAtMost(json.length))
        return NAME.findAll(block).map { it.groupValues[1] }.toList()
    }

    private val NAME = Regex("\"name\"\\s*:\\s*\"([^\"]+)\"")
}
