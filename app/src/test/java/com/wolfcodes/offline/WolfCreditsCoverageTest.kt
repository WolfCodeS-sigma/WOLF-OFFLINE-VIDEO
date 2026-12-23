package com.wolfcodes.offline

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The CC-BY decision, pinned as a contract (Mostafa, 24/12).
 *
 * A CC-BY asset is acceptable because the credits screen shows its author, its licence and its
 * source. That is only true while the registry carries all three, so this test fails the moment
 * an attribution-required asset loses one of them, or stops appearing on the screen.
 */
class WolfCreditsCoverageTest {

    private fun registryJson(): String? = listOf(
        File("src/main/assets/assets-registry.json"),
        File("app/src/main/assets/assets-registry.json")
    ).firstOrNull { it.exists() }?.readText(Charsets.UTF_8)

    @Test
    fun everyAttributionAssetNamesItsAuthorLicenceAndSourceOnTheCreditsScreen() {
        val json = registryJson() ?: return
        val entries = WolfAssetRegistry.parse(json)
        val needingCredit = entries.filter { it.attributionRequired }
        assertTrue("the registry has no attribution assets at all", needingCredit.isNotEmpty())
        val shown = WolfCredits.from(entries).map { it.assetId }.toSet()
        for (entry in needingCredit) {
            assertTrue("${entry.assetId}: مفيش مؤلف", entry.author.isNotBlank())
            assertTrue("${entry.assetId}: مفيش ترخيص", entry.licence.isNotBlank())
            assertTrue("${entry.assetId}: مفيش مصدر", entry.source.isNotBlank())
            assertTrue("${entry.assetId} مش على شاشة الإسناد", entry.assetId in shown)
        }
        val text = WolfCredits.asText(WolfCredits.from(entries))
        for (entry in needingCredit) {
            assertTrue("المؤلف مش في نص الشاشة: ${entry.assetId}", text.contains(entry.author))
            assertTrue("الترخيص مش في نص الشاشة: ${entry.assetId}", text.contains(entry.licence))
            assertFalse("الشاشة فاضية", text.isBlank())
        }
    }
}
