package com.wolfcodes.offline

import android.content.Context

/**
 * The credits screen's data (item 9.8).
 *
 * A licence that requires attribution is only satisfied when the attribution is actually shown,
 * so this reads the asset registry - the same file the shipping gate reads - and lists every asset
 * whose licence requires it, with its author, its licence and where it came from. Nothing here is
 * written in code: adding an asset to the registry is what puts it on this screen, and removing it
 * from the registry removes it here too.
 */
internal object WolfCredits {

    /** One line on the credits screen. */
    data class Credit(
        val assetId: String,
        val title: String,
        val author: String,
        val licence: String,
        val source: String,
        val attribution: String
    )

    /**
     * Every asset whose licence asks to be credited, in registry order.
     *
     * An asset with an unknown licence is listed too: it is not shippable, and the screen showing
     * it is a reminder rather than a claim that it is licensed.
     */
    fun from(entries: List<WolfAssetRegistry.Entry>): List<Credit> = entries
        .filter { it.attributionRequired || it.licence in UNKNOWN_LICENCES }
        .map { entry ->
            Credit(
                assetId = entry.assetId,
                title = entry.path.substringAfterLast('/'),
                author = entry.author.ifBlank { "غير مذكور" },
                licence = entry.licence.ifBlank { "غير موثّق" },
                source = entry.source,
                attribution = entry.attribution.ifBlank {
                    "${entry.path.substringAfterLast('/')} — ${entry.author} — ${entry.licence}"
                }
            )
        }

    /** Reads the registry the app ships and returns what the screen must show. */
    fun read(context: Context): List<Credit> = from(WolfAssetRegistry.read(context))

    /** The whole screen as one block of text, for a screen that only shows text. */
    fun asText(credits: List<Credit>): String = buildString {
        appendLine("حقوق الأصول")
        appendLine()
        if (credits.isEmpty()) {
            appendLine("مفيش أصل محتاج إسناد في النسخة دي.")
            return@buildString
        }
        credits.forEach { credit ->
            appendLine(credit.title)
            appendLine("  المؤلف: ${credit.author}")
            appendLine("  الترخيص: ${credit.licence}")
            appendLine("  المصدر: ${credit.source}")
            appendLine("  الإسناد: ${credit.attribution}")
            appendLine()
        }
    }

    private val UNKNOWN_LICENCES = setOf("unverified", "unknown", "tbd", "none", "-", "")
}
