package com.wolfcodes.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The registry gate: what ships and what is refused, with the reason named. */
class WolfAssetRegistryTest {

    @Test
    fun anAssetWithNoLicenceIsRefusedWithItsReason() {
        val entry = entry(id = "wolf-entity", licence = "unverified", commercialUse = false)
        val report = WolfAssetRegistry.gate(listOf(entry))
        assertFalse(report.allShippable)
        assertEquals(1, report.blocked.size)
        assertEquals("الترخيص غير موثّق", report.reasons["wolf-entity"])
    }

    @Test
    fun anAssetWhoseLicenceForbidsCommercialUseIsRefused() {
        val entry = entry(id = "borrowed-model", licence = "cc-by-nc-4.0", commercialUse = false)
        val report = WolfAssetRegistry.gate(listOf(entry))
        assertFalse(report.allShippable)
        assertEquals("الترخيص ما بيسمحش بالاستخدام التجاري", report.reasons["borrowed-model"])
    }

    @Test
    fun anAuthoredAssetWithAFullHashShips() {
        val entry = entry(id = "scene-plan", licence = "project-own", commercialUse = true)
        val report = WolfAssetRegistry.gate(listOf(entry))
        assertTrue(report.allShippable)
        assertEquals(1, report.shippable.size)
        assertEquals(0, report.blocked.size)
    }

    @Test
    fun theShippedRegistryParsesAndReportsItsBlockedAssets() {
        // The file in the app is the real one: the models in it carry no licence yet, so the gate
        // must report them blocked instead of quietly shipping them.
        val json = javaClass.classLoader!!
            .getResource("assets-registry.json")
            ?.readText(Charsets.UTF_8)
            ?: return
        val entries = WolfAssetRegistry.parse(json)
        assertTrue(entries.isNotEmpty())
        val report = WolfAssetRegistry.gate(entries)
        assertEquals(entries.size, report.shippable.size + report.blocked.size)
        assertTrue(
            "the model assets must be reported blocked until their licence is recorded",
            report.blocked.any { it.kind == "model" }
        )
    }

    private fun entry(id: String, licence: String, commercialUse: Boolean) = WolfAssetRegistry.Entry(
        assetId = id,
        path = "story/$id.json",
        kind = "data",
        source = "authored-in-repo",
        licence = licence,
        commercialUse = commercialUse,
        modificationAllowed = true,
        sha256 = "0".repeat(64),
        bytes = 128L
    )
}
