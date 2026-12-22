package com.wolfcodes.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The credits screen (9.8): it lists what the registry says needs crediting, and nothing it does
 * not say, so a CC-BY asset cannot ship without its author on the screen.
 */
class WolfCreditsTest {

    private fun entry(
        id: String,
        licence: String,
        author: String = "",
        attributionRequired: Boolean = false,
        attribution: String = ""
    ) = WolfAssetRegistry.Entry(
        assetId = id,
        path = "story/$id.glb",
        kind = "model",
        source = "https://example.test/$id",
        licence = licence,
        commercialUse = true,
        modificationAllowed = true,
        author = author,
        attributionRequired = attributionRequired,
        attribution = attribution,
        sha256 = "0".repeat(64),
        bytes = 10L
    )

    @Test
    fun aCcByAssetIsCreditedWithItsAuthor() {
        val credits = WolfCredits.from(
            listOf(entry("fox", "CC-BY-4.0", author = "PixelMannen", attributionRequired = true))
        )
        assertEquals(1, credits.size)
        assertEquals("PixelMannen", credits.first().author)
        assertEquals("CC-BY-4.0", credits.first().licence)
    }

    @Test
    fun aCc0AssetWithNoAttributionRequirementIsNotListed() {
        val credits = WolfCredits.from(listOf(entry("forest", "CC0-1.0")))
        assertTrue(credits.isEmpty())
    }

    @Test
    fun anUnverifiedAssetIsListedAsUnverified() {
        val credits = WolfCredits.from(listOf(entry("old", "unverified")))
        assertEquals(1, credits.size)
        assertEquals("unverified", credits.first().licence)
    }

    @Test
    fun theScreenTextCarriesTheLicenceAndTheSource() {
        val text = WolfCredits.asText(
            WolfCredits.from(listOf(entry("fox", "CC-BY-4.0", author = "PixelMannen", attributionRequired = true)))
        )
        assertTrue(text.contains("PixelMannen"))
        assertTrue(text.contains("CC-BY-4.0"))
        assertTrue(text.contains("https://example.test/fox"))
    }
}
