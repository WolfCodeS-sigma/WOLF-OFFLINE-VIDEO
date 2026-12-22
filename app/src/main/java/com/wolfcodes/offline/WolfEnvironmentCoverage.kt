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
        Family("field", "حقول ومزارع وقرى وحظائر", listOf("حقل", "مزرعة", "قرية", "ريف", "غيط", "جرن", "بيدر", "حظيرة", "زريبة")),
        Family("desert", "صحاري وطرق وممرات جبلية ومركبات على الطريق", listOf("صحراء", "طريق", "جبل", "نائي", "أتوبيس", "ميكروباص", "قطار", "سيارة", "عربية")),
        Family("cemetery", "مقابر ومدافن", listOf("مقبرة", "مدفن", "جبانة")),
        Family("ruins", "مناطق أثرية ومعابد وأطلال", listOf("أثر", "معبد", "أطلال", "خرابة")),
        Family("abandoned", "مبانٍ مهجورة ومصانع", listOf("مهجور", "مصنع", "منشأة", "متروك")),
        Family("house", "بيوت من الداخل", listOf("بيت", "أوضة", "غرفة", "مطبخ", "حمام", "صالة", "ممر", "سلم", "قبو", "سطح", "مدخل", "حوش", "بلكونة", "جراج", "شقة", "عمارة", "أسانسير", "مصعد")),
        Family("hospital", "مستشفيات", listOf("مستشفى", "عيادة", "مشرحة", "مريض", "عمليات", "طوارئ")),
        Family("cave", "كهوف وأنفاق", listOf("كهف", "نفق", "سرداب", "حفرة")),
        Family("tomb", "مواقع جنائزية أثرية", listOf("جنائزية", "سراديب", "تابوت")),
        Family("school", "مدارس ومؤسسات ومكاتب", listOf("مدرسة", "مؤسسة", "مكتب", "فصل")),
        Family("prison", "سجون ومراكز شرطة", listOf("سجن", "شرطة", "زنزانة")),
        Family("hotel", "فنادق ومبانٍ عامة ودور عبادة وأسواق ومحطات", listOf("فندق", "عام", "جامع", "مسجد", "كنيسة", "سوق", "محطة", "مبنى")),
        Family("store", "مخازن وأقبية تخزين", listOf("مخزن", "مستودع"))
    )

    /**
     * Which engine draws a family (item 9.5).
     *
     * A family with at least one place in the catalogue is built by Filament: it has a room, a
     * radius, a floor and a ceiling, and the 3D shot path can frame a figure in it. A family with
     * no place at all has nothing to build from, and building it out of procedural boxes is what
     * the owner ruled out - so it is drawn by the app's own 2.5D engine instead, from a licensed
     * still, with its own light and fog, until real 3D scenes exist for it.
     */
    enum class Route { FILAMENT_3D, TWO_AND_HALF_D }

    fun route(coverage: Coverage): Map<String, Route> = FAMILIES.associate { family ->
        val places = coverage.perFamily[family.id].orEmpty()
        family.id to if (places.isEmpty()) Route.TWO_AND_HALF_D else Route.FILAMENT_3D
    }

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
