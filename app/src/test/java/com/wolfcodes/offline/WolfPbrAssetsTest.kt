package com.wolfcodes.offline

import java.io.File
import java.security.MessageDigest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R-21.5: the PBR textures are real, licensed, and the registry tells the truth about them.
 *
 * The owner's rule (R-3.32) is that no asset ships without a recorded licence. Poly Haven is CC0,
 * which is why these were chosen, and the record has to carry the bytes and the hash of the file
 * that is actually in the app - a registry that says CC0 about a file nobody checked is a claim,
 * not a licence.
 */
class WolfPbrAssetsTest {

    private val root = File("src/main/assets")
    private val registry = JSONObject(File(root, "assets-registry.json").readText(Charsets.UTF_8))
        .getJSONArray("entries")

    private fun entries(): List<JSONObject> =
        (0 until registry.length()).map { registry.getJSONObject(it) }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(file.readBytes()).joinToString("") { "%02x".format(it) }
    }

    @Test
    fun `every PBR texture is registered as CC0 with its real bytes and hash`() {
        val textures = entries().filter { it.getString("category") == "pbr-material" }
        assertEquals("four maps for each of three materials", 12, textures.size)
        textures.forEach { entry ->
            val file = File(root, entry.getString("path"))
            assertTrue("${entry.getString("path")} is missing", file.isFile)
            assertEquals("CC0-1.0", entry.getString("licence"))
            assertTrue("CC0 is commercial-use", entry.getBoolean("commercialUse"))
            assertEquals(
                "${entry.getString("path")} bytes",
                entry.getLong("bytes"),
                file.length()
            )
            assertEquals(
                "${entry.getString("path")} sha256",
                entry.getString("sha256"),
                sha256(file)
            )
            assertTrue(
                "${entry.getString("path")} records its Poly Haven source",
                entry.getString("source").startsWith("https://polyhaven.com/")
            )
        }
    }

    @Test
    fun `the PBR material is registered and present`() {
        val material = entries().single { it.getString("category") == "renderer-material" }
        val file = File(root, material.getString("path"))
        assertTrue("the compiled material is missing", file.isFile && file.length() > 0L)
        assertEquals(material.getLong("bytes"), file.length())
        assertEquals(material.getString("sha256"), sha256(file))
    }
}
