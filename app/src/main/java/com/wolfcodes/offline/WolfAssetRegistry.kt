package com.wolfcodes.offline

import android.content.Context
import org.json.JSONObject

/**
 * The asset registry and its gate (item 9.8).
 *
 * Every asset the film can reach is listed with its path, its author, its licence, whether the
 * licence allows commercial use, and the SHA-256 of the bytes that are actually in the app. The
 * gate refuses an asset whose licence or source is not established, because an asset with no
 * licence cannot be shipped: a tool being free does not make what it produced free.
 *
 * The list is data, not code, so it can be reviewed in the pull request that adds an asset.
 */
internal object WolfAssetRegistry {

    const val ASSET = "assets-registry.json"
    const val VERSION = "asset-registry-v1"

    data class Entry(
        val assetId: String,
        val path: String,
        val kind: String,
        val source: String,
        val licence: String,
        val commercialUse: Boolean,
        val modificationAllowed: Boolean,
        /** Who made it, and the exact line a credits screen has to show when the licence asks. */
        val author: String = "",
        val attributionRequired: Boolean = false,
        val attribution: String = "",
        val sha256: String,
        val bytes: Long
    )

    /** What the gate found: what may ship, what is blocked, and why. */
    data class Report(
        val total: Int,
        val shippable: List<Entry>,
        val blocked: List<Entry>,
        val reasons: Map<String, String>
    ) {
        val allShippable: Boolean get() = blocked.isEmpty()
    }

    fun read(context: Context): List<Entry> = runCatching {
        context.assets.open(ASSET).use { it.readBytes() }.toString(Charsets.UTF_8)
    }.getOrNull()?.let { parse(it) } ?: emptyList()

    fun parse(json: String): List<Entry> {
        val root = JSONObject(json)
        require(root.optString("registryVersion") == VERSION) {
            "إصدار سجل الأصول غير معروف: " + root.optString("registryVersion")
        }
        val entries = root.getJSONArray("entries")
        return (0 until entries.length()).map { index ->
            val record = entries.getJSONObject(index)
            Entry(
                assetId = record.getString("assetId"),
                path = record.getString("path"),
                kind = record.getString("kind"),
                source = record.optString("source", ""),
                licence = record.optString("licence", ""),
                commercialUse = record.optBoolean("commercialUse", false),
                modificationAllowed = record.optBoolean("modificationAllowed", false),
                author = record.optString("author", ""),
                attributionRequired = record.optBoolean("attributionRequired", false),
                attribution = record.optString("attribution", ""),
                sha256 = record.optString("sha256", ""),
                bytes = record.optLong("bytes", 0L)
            )
        }
    }

    /**
     * The gate: an asset ships only when its source is named, its licence is a known licence
     * rather than an assumption, the licence allows commercial use, and its bytes are hashed.
     */
    fun gate(entries: List<Entry>): Report {
        val shippable = mutableListOf<Entry>()
        val blocked = mutableListOf<Entry>()
        val reasons = mutableMapOf<String, String>()
        entries.forEach { entry ->
            val reason = when {
                entry.source.isBlank() -> "المصدر مش مذكور"
                entry.licence.isBlank() -> "الترخيص مش مذكور"
                entry.licence in UNVERIFIED_LICENCES -> "الترخيص غير موثّق"
                !entry.commercialUse -> "الترخيص ما بيسمحش بالاستخدام التجاري"
                entry.sha256.length != 64 -> "بصمة SHA-256 ناقصة أو غير صالحة"
                entry.bytes <= 0L -> "الأصل فاضي"
                else -> ""
            }
            if (reason.isEmpty()) {
                shippable += entry
            } else {
                blocked += entry
                reasons[entry.assetId] = reason
            }
        }
        return Report(entries.size, shippable, blocked, reasons)
    }

    /** Licences that mean "we do not know", as opposed to a licence that was read and recorded. */
    private val UNVERIFIED_LICENCES = setOf("unverified", "unknown", "tbd", "none", "-")
}
