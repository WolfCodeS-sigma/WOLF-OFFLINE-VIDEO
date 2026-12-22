package com.wolfcodes.offline

import org.json.JSONObject

/**
 * The asset pack manifest (item 9.13).
 *
 * Not every change can ship as a small patch: a Kotlin change needs a new APK, and an asset change
 * can ship as a data pack only if the pack says which app it belongs to and proves its own bytes.
 * This reads that manifest and refuses a pack that names another app version, another schema, or a
 * file whose size and hash do not match what the manifest declares - so an incompatible pack is
 * rejected before it is installed instead of after it breaks the film.
 */
internal object WolfAssetPackManifest {

    const val SCHEMA = "wolf-asset-pack-v1"

    data class FileEntry(val path: String, val bytes: Long, val sha256: String)

    data class Pack(
        val schema: String,
        val packId: String,
        val version: Int,
        val appVersionName: String,
        val minimumAppVersionCode: Int,
        val files: List<FileEntry>,
        val rollbackTo: Int?
    )

    data class Decision(val accepted: Boolean, val reason: String)

    fun parse(json: String): Pack {
        val root = JSONObject(json)
        val files = root.getJSONArray("files")
        return Pack(
            schema = root.getString("schema"),
            packId = root.getString("packId"),
            version = root.getInt("version"),
            appVersionName = root.getString("appVersionName"),
            minimumAppVersionCode = root.getInt("minimumAppVersionCode"),
            files = (0 until files.length()).map { index ->
                val record = files.getJSONObject(index)
                FileEntry(
                    path = record.getString("path"),
                    bytes = record.getLong("bytes"),
                    sha256 = record.getString("sha256")
                )
            },
            rollbackTo = if (root.has("rollbackTo")) root.getInt("rollbackTo") else null
        )
    }

    /**
     * Accepts a pack only when it is this app's schema, this app version, new enough for the
     * installed build, and every file it declares is present with the declared size and hash.
     */
    fun accept(
        pack: Pack,
        installedAppVersionName: String,
        installedVersionCode: Int,
        actual: Map<String, Pair<Long, String>>
    ): Decision {
        if (pack.schema != SCHEMA) return Decision(false, "مخطط الحزمة غير معروف: " + pack.schema)
        if (pack.appVersionName != installedAppVersionName) {
            return Decision(false, "الحزمة لتطبيق ${pack.appVersionName} والمثبّت $installedAppVersionName")
        }
        if (pack.minimumAppVersionCode > installedVersionCode) {
            return Decision(
                false,
                "الحزمة تحتاج بناء ${pack.minimumAppVersionCode} والمثبّت $installedVersionCode"
            )
        }
        if (pack.files.isEmpty()) return Decision(false, "الحزمة مفيهاش أي ملف")
        pack.files.forEach { file ->
            val found = actual[file.path] ?: return Decision(false, "الملف مش موجود: " + file.path)
            if (found.first != file.bytes) {
                return Decision(false, "حجم ${file.path} مش مطابق: ${found.first} بدل ${file.bytes}")
            }
            if (!found.second.equals(file.sha256, ignoreCase = true)) {
                return Decision(false, "بصمة ${file.path} مش مطابقة")
            }
        }
        return Decision(true, "الحزمة متوافقة")
    }
}
