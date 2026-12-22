package com.wolfcodes.offline

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A pack that names another version, or lies about its bytes, is refused before it installs. */
class WolfAssetPackManifestTest {

    private val manifest = """
        {"schema":"wolf-asset-pack-v1","packId":"places","version":3,"appVersionName":"1.0.0",
         "minimumAppVersionCode":7,"rollbackTo":2,
         "files":[{"path":"story/places.json","bytes":10,"sha256":"$HASH"}]}
    """.trimIndent()

    @Test
    fun aMatchingPackIsAccepted() {
        val pack = WolfAssetPackManifest.parse(manifest)
        val decision = WolfAssetPackManifest.accept(
            pack, "1.0.0", 7, mapOf("story/places.json" to (10L to HASH))
        )
        assertTrue(decision.reason, decision.accepted)
    }

    @Test
    fun aPackForAnotherAppVersionIsRefused() {
        val pack = WolfAssetPackManifest.parse(manifest)
        val decision = WolfAssetPackManifest.accept(
            pack, "1.0.1", 7, mapOf("story/places.json" to (10L to HASH))
        )
        assertFalse(decision.accepted)
        assertTrue(decision.reason.contains("1.0.1"))
    }

    @Test
    fun aPackThatNeedsANewerBuildIsRefused() {
        val pack = WolfAssetPackManifest.parse(manifest)
        val decision = WolfAssetPackManifest.accept(
            pack, "1.0.0", 6, mapOf("story/places.json" to (10L to HASH))
        )
        assertFalse(decision.accepted)
    }

    @Test
    fun aFileWhoseBytesDoNotMatchIsRefused() {
        val pack = WolfAssetPackManifest.parse(manifest)
        val wrongSize = WolfAssetPackManifest.accept(
            pack, "1.0.0", 7, mapOf("story/places.json" to (11L to HASH))
        )
        assertFalse(wrongSize.accepted)
        val wrongHash = WolfAssetPackManifest.accept(
            pack, "1.0.0", 7, mapOf("story/places.json" to (10L to "f".repeat(64)))
        )
        assertFalse(wrongHash.accepted)
    }

    @Test
    fun aPackWithAnUnknownSchemaIsRefused() {
        val pack = WolfAssetPackManifest.parse(manifest.replace("wolf-asset-pack-v1", "wolf-asset-pack-v0"))
        val decision = WolfAssetPackManifest.accept(
            pack, "1.0.0", 7, mapOf("story/places.json" to (10L to HASH))
        )
        assertFalse(decision.accepted)
    }

    private companion object {
        const val HASH = "a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90"
    }
}
