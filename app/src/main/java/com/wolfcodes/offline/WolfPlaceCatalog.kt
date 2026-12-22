package com.wolfcodes.offline

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * The place catalog: every environment the film can stand a character in, as parameters
 * rather than code.
 *
 * The approved catalog is `docs/data/places-68.json` - sixty-eight entries, of which
 * fifty-five are environments, eleven are props, one is an alias and one is a wildcard.
 * `scripts/build-places-asset.py` reshapes those fifty-five into the asset this reader
 * loads; the props, the alias and the wildcard are not environments and stay in the
 * approved file.
 *
 * The plan fixes one builder for every place (R-3.7a) and describes each place as values
 * only (R-3.7b), so this file's job is to hold those values and refuse anything the plan
 * would refuse.
 */

/** The four environment categories of R-3.15, with the radius range each one allows. */
enum class PlaceCategory(
    val key: String,
    val arabic: String,
    val minRadiusMeters: Double,
    val maxRadiusMeters: Double
) {
    /** حصار وتوتر: a room, a corridor, a well shaft. */
    NARROW_CLOSED("narrow-closed", "مغلق ضيق", 1.5, 2.0),

    /** Ordinary interiors: a hall, a kitchen, a basement. */
    WIDE_CLOSED("wide-closed", "مغلق واسع", 3.0, 5.0),

    /** Fields, water, open ground: dense fog hides the cylinder's edge (R-3.13). */
    OPEN_AGRICULTURAL_OR_WATER("open-agri-water", "مفتوح زراعي/مائي", 6.0, 8.0),

    /**
     * Abandoned or dark places. The approved catalog gives this category the radius of the
     * place's own base category (1.8 to 5.0 in the data), and darkness comes from its
     * lighting and fog instead of from its size.
     */
    ABANDONED_OR_DARK("abandoned-dark", "مهجور/مظلم", 1.8, 5.0);

    companion object {
        fun fromKey(key: String): PlaceCategory? =
            entries.firstOrNull { it.key.equals(key.trim(), ignoreCase = true) }
    }
}

/** How the floor reads in the shot, from the catalog's own floor enum. */
enum class PlaceFloorKind(val key: String, val arabic: String) {
    EARTH("earth", "ترابي"),
    CLAY("clay", "طيني"),
    STONE("stone", "حجري"),
    CONCRETE("concrete", "خرسانة"),
    WOOD("wood", "خشب"),
    TILE("tile", "بلاط"),
    SAND("sand", "رمل"),
    WATER("water", "ماء"),
    ASPHALT("asphalt", "أسفلت"),
    MARBLE("marble", "رخام"),
    METAL("metal", "معدني"),
    GRAVEL("gravel", "حصى");

    companion object {
        fun fromKey(key: String): PlaceFloorKind? =
            entries.firstOrNull { it.key.equals(key.trim(), ignoreCase = true) }
    }
}

/** Whether the place has a lid over it. The catalog states this per place. */
enum class PlaceCeiling(val key: String) {
    COVERED("covered"),
    OPEN("open");

    companion object {
        fun fromKey(key: String): PlaceCeiling? =
            entries.firstOrNull { it.key.equals(key.trim(), ignoreCase = true) }
    }
}

/**
 * One environment, as parameters.
 *
 * Every value comes from the approved catalog. [wallAlbedo] is the one derived value: the
 * catalog gives a display colour, and the shot is graded at a wall albedo near 0.012, so the
 * hue is kept and the brightness is scaled - see the asset builder for the arithmetic.
 */
data class PlaceParameters(
    val id: String,
    val displayName: String,
    val category: PlaceCategory,
    val radiusMeters: Double,
    val ceilingMeters: Double,
    /** The catalog's own reason for the ceiling: a closed room, a corridor or well, open. */
    val heightBasis: String,
    val ceiling: PlaceCeiling,
    val floorKind: PlaceFloorKind,
    val wallHex: String,
    val wallAlbedo: Triple<Double, Double, Double>,
    val fogDensity: Double,
    val furnitureCount: Int,
    val light: String
)

/** One problem found while loading the catalog. */
data class PlaceCatalogIssue(val placeId: String, val message: String)

/** The catalog plus everything wrong with it, so a caller can refuse the whole file. */
data class PlaceCatalog(
    val places: List<PlaceParameters>,
    val issues: List<PlaceCatalogIssue>
) {
    val isValid: Boolean get() = issues.isEmpty()

    fun byId(id: String): PlaceParameters? = places.firstOrNull { it.id == id }

    /** The place a story scene asked for, or null when the catalog has no such record. */
    fun require(id: String): PlaceParameters =
        byId(id) ?: throw IllegalArgumentException("no place '$id' in the catalog")

    /** How many places each category holds, for the report. */
    fun countByCategory(): Map<PlaceCategory, Int> =
        PlaceCategory.entries.associateWith { category -> places.count { it.category == category } }
}

/**
 * Reads and validates the place catalog.
 *
 * The checks follow the plan's rules rather than being defensive for their own sake: a
 * radius outside its category's range, a ceiling that disagrees with the reason the catalog
 * gives for it, an unknown floor, or a record longer than the 512-byte budget of R-3.7b is a
 * place the renderer must not accept.
 */
object WolfPlaceCatalogReader {

    /** R-3.7b: one place record may not exceed this many bytes of JSON. */
    const val MAX_RECORD_BYTES = 512

    /** R-3.12 and the catalog's height rule: a closed room is 3.0 m, the rest are 4.0 m. */
    const val CLOSED_ROOM_CEILING = 3.0
    const val CORRIDOR_OR_OPEN_CEILING = 4.0

    /** The catalog's own wording for each ceiling reason. */
    private const val BASIS_CLOSED_ROOM = "غرفة مقفولة"
    private const val BASIS_CORRIDOR_OR_WELL = "ممر أو بئر"
    private const val BASIS_OPEN_OR_ABANDONED = "مفتوح أو مهجور"
    private const val BASIS_JUDGEMENT = "اجتهاد"

    fun parse(json: String): PlaceCatalog {
        val issues = mutableListOf<PlaceCatalogIssue>()
        val places = mutableListOf<PlaceParameters>()
        val root = JSONObject(json)
        val array = root.optJSONArray("places") ?: JSONArray()
        if (array.length() == 0) {
            issues += PlaceCatalogIssue("", "the catalog has no places")
        }
        for (index in 0 until array.length()) {
            val record = array.optJSONObject(index) ?: continue
            val id = record.optString("id").trim()
            if (id.isEmpty()) {
                issues += PlaceCatalogIssue("#$index", "a place record has no id")
                continue
            }
            if (places.any { it.id == id }) {
                issues += PlaceCatalogIssue(id, "the id appears more than once")
                continue
            }
            val bytes = record.toString().toByteArray(Charsets.UTF_8).size
            if (bytes > MAX_RECORD_BYTES) {
                issues += PlaceCatalogIssue(
                    id,
                    "the record is $bytes bytes, over the $MAX_RECORD_BYTES-byte budget"
                )
            }
            val category = PlaceCategory.fromKey(record.optString("category"))
            if (category == null) {
                issues += PlaceCatalogIssue(
                    id,
                    "category '${record.optString("category")}' is not one of the four"
                )
                continue
            }
            val radius = record.optDouble("radiusMeters", Double.NaN)
            if (radius.isNaN()) {
                issues += PlaceCatalogIssue(id, "the radius is missing")
                continue
            }
            if (radius < category.minRadiusMeters || radius > category.maxRadiusMeters) {
                issues += PlaceCatalogIssue(
                    id,
                    "radius $radius is outside ${category.key} " +
                        "(${category.minRadiusMeters}-${category.maxRadiusMeters})"
                )
            }
            val ceilingMeters = record.optDouble("ceilingMeters", Double.NaN)
            if (ceilingMeters.isNaN() || ceilingMeters <= 0.0) {
                issues += PlaceCatalogIssue(id, "the ceiling is missing or not positive")
                continue
            }
            val basis = record.optString("heightBasis").trim()
            val expected = when (basis) {
                BASIS_CLOSED_ROOM -> CLOSED_ROOM_CEILING
                BASIS_CORRIDOR_OR_WELL, BASIS_OPEN_OR_ABANDONED -> CORRIDOR_OR_OPEN_CEILING
                // The catalog marks some ceilings as its author's judgement rather than a
                // rule, so those are accepted as stated instead of forced to a constant.
                BASIS_JUDGEMENT -> null
                else -> null
            }
            if (expected != null && kotlin.math.abs(ceilingMeters - expected) > 0.001) {
                issues += PlaceCatalogIssue(
                    id,
                    "a '$basis' takes a $expected m ceiling, not $ceilingMeters m"
                )
            }
            val ceiling = PlaceCeiling.fromKey(record.optString("ceiling"))
            if (ceiling == null) {
                issues += PlaceCatalogIssue(
                    id,
                    "ceiling '${record.optString("ceiling")}' is neither covered nor open"
                )
            }
            val floor = PlaceFloorKind.fromKey(record.optString("floorKind"))
            if (floor == null) {
                issues += PlaceCatalogIssue(
                    id,
                    "floorKind '${record.optString("floorKind")}' is not a known floor"
                )
                continue
            }
            val fog = record.optDouble("fogDensity", Double.NaN)
            if (fog.isNaN() || fog < 0.0 || fog > 1.0) {
                issues += PlaceCatalogIssue(id, "the fog density $fog is outside 0.0-1.0")
            }
            val albedo = record.optJSONArray("wallAlbedo")
            if (albedo == null || albedo.length() != 3) {
                issues += PlaceCatalogIssue(id, "wallAlbedo must be three numbers")
                continue
            }
            places += PlaceParameters(
                id = id,
                displayName = record.optString("ar", id),
                category = category,
                radiusMeters = radius,
                ceilingMeters = ceilingMeters,
                heightBasis = basis,
                ceiling = ceiling ?: PlaceCeiling.COVERED,
                floorKind = floor,
                wallHex = record.optString("wallHex", ""),
                wallAlbedo = Triple(
                    albedo.optDouble(0, 0.0),
                    albedo.optDouble(1, 0.0),
                    albedo.optDouble(2, 0.0)
                ),
                fogDensity = if (fog.isNaN()) 0.0 else fog,
                furnitureCount = record.optInt("furnitureCount", 0).coerceAtLeast(0),
                light = record.optString("light", "")
            )
        }
        return PlaceCatalog(places, issues)
    }

    /**
     * How much of the side wall the fog can hide at this place's radius, as a fraction.
     *
     * R-3.13 corrects the plan's own first claim: the fog never hides the whole side edge,
     * and the rest of the hiding comes from the black gradient at the top of the wall. This
     * is the number the report prints so nobody re-learns it from a render.
     */
    fun fogSideCoverage(radiusMeters: Double, fogDensity: Double): Double {
        if (radiusMeters <= 0.0) return 0.0
        val clamped = fogDensity.coerceIn(0.0, 1.0)
        return 1.0 - Math.exp(-clamped * radiusMeters)
    }

    /** A stable, human-readable summary line for the manifest and the test report. */
    fun describe(place: PlaceParameters): String = String.format(
        Locale.ROOT,
        "place=%s name=%s category=%s radius=%.2f ceiling=%.2f(%s) floor=%s fog=%.3f furniture=%d",
        place.id,
        place.displayName,
        place.category.key,
        place.radiusMeters,
        place.ceilingMeters,
        place.ceiling.key,
        place.floorKind.key,
        place.fogDensity,
        place.furnitureCount
    )
}
