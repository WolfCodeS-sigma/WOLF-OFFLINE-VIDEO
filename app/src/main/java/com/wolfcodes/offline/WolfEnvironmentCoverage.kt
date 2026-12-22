package com.wolfcodes.offline

import org.json.JSONObject

/**
 * The environment coverage matrix (item 9.5).
 *
 * The catalog holds fifty-five places, but a count is not coverage: the question the plan asks is
 * whether the families a story can need are served at all. This reads the approved catalog, puts
 * every place in one family, and reports the families that no place serves - the gaps a story
 * about a forest, a cave or a prison would fall into - instead of letting the film quietly stand
 * the character in a room that is not the place the story named.
 *
 * It also checks the continuity fields the catalog must carry for every place (R-3.15 radius by
 * category, R-3.31 architecture): a place without its floor, ceiling and wall colour cannot be
 * kept continuous from shot to shot.
 */
internal object WolfEnvironmentCoverage {

    const val ASSET = "story/places.json"

    /** One family of the plan's environment list, with the words that place a location in it. */
    data class Family(val id: String, val arabic: String, val words: List<String>)

    data class Coverage(
        val totalPlaces: Int,
        val perFamily: Map<String, List<String>>,
        val unclassified: List<String>,
        val violations: List<String>
    ) {
        val uncovered: List<String>
            get() = perFamily.filterValues { it.isEmpty() }.keys.toList()
    }

    val FAMILIES: List<Family> = listOf(
        Family("sea", "بحار وشواطئ وسواحل وجزر", listOf("بحر", "شاطئ", "ساحل", "جزيرة")),
        Family("forest", "غابات وأحراش", listOf("غابة", "أحراش", "حرش", "شجر")),
        Family("canal", "ترع وقنوات وأنهار وبحيرات", listOf("ترعة", "قناة", "نهر", "بحيرة", "مصرف")),
        Family("field", "حقول ومزارع وقرى", listOf("حقل", "مزرعة", "قرية", "ريف", "غيط", "جرن", "بيدر")),
        Family("desert", "صحاري وطرق وممرات جبلية", listOf("صحراء", "طريق", "جبل", "نائي")),
        Family("cemetery", "مقابر ومدافن", listOf("مقبرة", "مدفن", "جبانة")),
        Family("ruins", "مناطق أثرية ومعابد وأطلال", listOf("أثر", "معبد", "أطلال", "خرابة")),
        Family("abandoned", "مبانٍ مهجورة ومصانع", listOf("مهجور", "مصنع", "منشأة", "متروك")),
        Family("house", "بيوت من الداخل", listOf("بيت", "أوضة", "غرفة", "مطبخ", "حمام", "صالة", "ممر", "سلم", "قبو", "سطح", "مدخل", "حوش")),
        Family("hospital", "مستشفيات", listOf("مستشفى", "عيادة", "مشرحة", "مريض", "عمليات", "طوارئ")),
        Family("cave", "كهوف وأنفاق", listOf("كهف", "نفق", "سرداب", "حفرة")),
        Family("tomb", "مواقع جنائزية أثرية", listOf("جنائزية", "سراديب", "تابوت")),
        Family("school", "مدارس ومؤسسات ومكاتب", listOf("مدرسة", "مؤسسة", "مكتب", "فصل")),
        Family("prison", "سجون ومراكز شرطة", listOf("سجن", "شرطة", "زنزانة")),
        Family("hotel", "فنادق ومبانٍ عامة", listOf("فندق", "عام")),
        Family("store", "مخازن وأقبية تخزين", listOf("مخزن", "مستودع"))
    )

    fun read(context: android.content.Context): Coverage? = runCatching {
        context.assets.open(ASSET).use { it.readBytes() }.toString(Charsets.UTF_8)
    }.getOrNull()?.let { analyse(it) }

    fun analyse(placesJson: String): Coverage {
        val places = JSONObject(placesJson).getJSONArray("places")
        val perFamily = FAMILIES.associate { it.id to mutableListOf<String>() }
        val unclassified = mutableListOf<String>()
        val violations = mutableListOf<String>()
        for (index in 0 until places.length()) {
            val place = places.getJSONObject(index)
            val id = place.getString("id")
            val category = place.getString("category")
            val radius = place.getDouble("radiusMeters")
            val range = CATEGORY_RADIUS[category]
            if (range == null) {
                violations += "$id: فئة غير معروفة ($category)"
            } else if (radius < range.first - 1e-9 || radius > range.second + 1e-9) {
                violations += "$id: نصف القطر $radius خارج نطاق $category (${range.first}..${range.second})"
            }
            CONTINUITY_FIELDS.forEach { field ->
                if (!place.has(field) || place.optString(field).isBlank()) {
                    violations += "$id: حقل الاستمرارية $field ناقص"
                }
            }
            val text = place.optString("ar") + " " + place.optString("heightBasis")
            val family = FAMILIES.firstOrNull { candidate -> candidate.words.any { text.contains(it) } }
            if (family == null) unclassified += id else perFamily.getValue(family.id).add(id)
        }
        return Coverage(places.length(), perFamily, unclassified, violations)
    }

    /** The radius range R-3.15 allows each category, in metres. */
    private val CATEGORY_RADIUS = mapOf(
        "narrow-closed" to (1.5 to 2.0),
        "wide-closed" to (3.0 to 5.0),
        "open-agri-water" to (6.0 to 8.0),
        "abandoned-dark" to (1.8 to 5.0)
    )

    /** What R-3.31 needs on every place so a scene can stay continuous from shot to shot. */
    private val CONTINUITY_FIELDS = listOf(
        "ar", "category", "radiusMeters", "ceilingMeters", "floorKind", "wallHex", "fogDensity"
    )
}
