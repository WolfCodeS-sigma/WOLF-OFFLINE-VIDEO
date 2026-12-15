package com.wolfcodes.offline

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * The place catalog: every location the film can stand a character in, as parameters
 * rather than code.
 *
 * The plan fixes one builder for every place (R-3.7a) and describes each place as values
 * only (R-3.7b): wall colour, floor kind, plank count, fog and ceiling. The categories are
 * the four in R-3.15, and a place that falls outside all four is rejected - so this file's
 * job is to hold the parameters and refuse anything the plan would refuse.
 *
 * The 55 environment records themselves live in `assets/story/places.json`. Nothing here
 * invents a place: a missing record is a missing place, reported as such.
 */

/** The four environment categories of R-3.15, with the radius range each one allows. */
enum class PlaceCategory(
    val key: String,
    val minRadiusMeters: Double,
    val maxRadiusMeters: Double
) {
    /** حصار وتوتر: a corridor, a well shaft, a closed room. */
    NARROW_CLOSED("narrow-closed", 1.5, 2.0),

    /** Ordinary interiors: a hall, a hospital ward, a basement. */
    WIDE_CLOSED("wide-closed", 3.0, 5.0),

    /** Fields, water, open ground: dense fog hides the cylinder's edge (R-3.13). */
    OPEN_AGRICULTURAL_OR_WATER("open-agri-water", 6.0, 8.0),

    /**
     * Abandoned or dark places. R-3.15 gives this category no fixed range - its radius
     * follows the size of the place itself - so it accepts any positive radius and the
     * darkness comes from its lighting and fog values instead.
     */
    ABANDONED_OR_DARK("abandoned-dark", 0.5, 12.0);

    companion object {
        fun fromKey(key: String): PlaceCategory? =
            entries.firstOrNull { it.key.equals(key.trim(), ignoreCase = true) }
    }
}

/** How the floor reads in the shot. */
enum class PlaceFloorKind(val key: String) {
    CONCRETE("concrete"),
    EARTH("earth"),
    SAND("sand"),
    WATER("water"),
    WOOD("wood"),
    TILE("tile"),
    STONE("stone");

    companion object {
        fun fromKey(key: String): PlaceFloorKind? =
            entries.firstOrNull { it.key.equals(key.trim(), ignoreCase = true) }
    }
}

/**
 * One place, as parameters.
 *
 * [ceilingMeters] is per place and never derived from the category: R-3.15 says the wide
 * closed category holds both roofed and unroofed places, so the ceiling has to be stated.
 */
data class PlaceParameters(
    val id: String,
    val displayName: String,
    val category: PlaceCategory,
    val radiusMeters: Double,
    val ceilingMeters: Double,
    val wallColor: Triple<Double, Double, Double>,
    val floorKind: PlaceFloorKind,
    val plankCount: Int,
    val fogDensity: Double,
    val furnitureCount: Int,
    /**
     * Corridors and wells take a 4.0 m ceiling while closed rooms take 3.0 m (R-3.12).
     * A narrow place has to say which of the two it is; the other categories ignore this.
     */
    val narrowKind: NarrowKind = NarrowKind.NONE
) {
    enum class NarrowKind(val key: String) {
        /** ممر أو بئر: 4.0 m ceiling. */
        CORRIDOR_OR_WELL("corridor-well"),

        /** غرفة مغلقة: 3.0 m ceiling. */
        CLOSED_ROOM("closed-room"),
        NONE("none");

        companion object {
            fun fromKey(key: String): NarrowKind? =
                entries.firstOrNull { it.key.equals(key.trim(), ignoreCase = true) }
        }
    }
}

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
}

/**
 * Reads and validates the place catalog.
 *
 * Validation follows the plan's rules rather than being defensive for its own sake: a
 * radius outside its category's range, a narrow place that does not say whether it is a
 * corridor or a room, a fog density above the 0.12 ceiling of R-9.3, or a record longer
 * than the 512-byte budget of R-3.7b is a place the renderer must not accept.
 */
object WolfPlaceCatalogReader {

    /** R-3.7b: one place record may not exceed this many bytes of JSON. */
    const val MAX_RECORD_BYTES = 512

    /** R-9.3: the highest fog density the scene may ask for. */
    const val MAX_FOG_DENSITY = 0.12

    /** R-3.12: the two ceiling heights a narrow place may declare. */
    const val NARROW_CORRIDOR_CEILING = 4.0
    const val NARROW_ROOM_CEILING = 3.0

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
            val ceiling = record.optDouble("ceilingMeters", Double.NaN)
            if (ceiling.isNaN() || ceiling <= 0.0) {
                issues += PlaceCatalogIssue(id, "the ceiling is missing or not positive")
                continue
            }
            val narrowKind = PlaceParameters.NarrowKind
                .fromKey(record.optString("narrowKind", "none"))
                ?: PlaceParameters.NarrowKind.NONE
            if (category == PlaceCategory.NARROW_CLOSED) {
                val expected = when (narrowKind) {
                    PlaceParameters.NarrowKind.CORRIDOR_OR_WELL -> NARROW_CORRIDOR_CEILING
                    PlaceParameters.NarrowKind.CLOSED_ROOM -> NARROW_ROOM_CEILING
                    PlaceParameters.NarrowKind.NONE -> null
                }
                if (expected == null) {
                    issues += PlaceCatalogIssue(
                        id,
                        "a narrow place must say whether it is a corridor/well or a closed room"
                    )
                } else if (kotlin.math.abs(ceiling - expected) > 0.001) {
                    issues += PlaceCatalogIssue(
                        id,
                        "a ${narrowKind.key} takes a $expected m ceiling, not $ceiling m"
                    )
                }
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
            if (fog.isNaN() || fog < 0.0) {
                issues += PlaceCatalogIssue(id, "the fog density is missing or negative")
            } else if (fog > MAX_FOG_DENSITY) {
                issues += PlaceCatalogIssue(
                    id,
                    "fog density $fog is above the $MAX_FOG_DENSITY ceiling"
                )
            }
            val color = record.optJSONArray("wallColor")
            if (color == null || color.length() != 3) {
                issues += PlaceCatalogIssue(id, "wallColor must be three numbers")
                continue
            }
            places += PlaceParameters(
                id = id,
                displayName = record.optString("displayName", id),
                category = category,
                radiusMeters = radius,
                ceilingMeters = ceiling,
                wallColor = Triple(
                    color.optDouble(0, 0.0),
                    color.optDouble(1, 0.0),
                    color.optDouble(2, 0.0)
                ),
                floorKind = floor,
                plankCount = record.optInt("plankCount", 0).coerceAtLeast(0),
                fogDensity = if (fog.isNaN()) 0.0 else fog,
                furnitureCount = record.optInt("furnitureCount", 0).coerceAtLeast(0),
                narrowKind = narrowKind
            )
        }
        return PlaceCatalog(places, issues)
    }

    /**
     * How much of the side wall the fog can hide at this place's radius, as a fraction.
     *
     * R-3.13 corrects the plan's own first claim: at the maximum allowed density the fog
     * covers roughly half to two thirds of the side edge, not all of it, and the rest of
     * the hiding comes from the black gradient at the top of the wall. This is the number
     * the report prints so nobody re-learns it from a render.
     */
    fun fogSideCoverage(radiusMeters: Double, fogDensity: Double): Double {
        if (radiusMeters <= 0.0) return 0.0
        val clamped = fogDensity.coerceIn(0.0, MAX_FOG_DENSITY)
        return 1.0 - Math.exp(-clamped * radiusMeters)
    }

    /** A stable, human-readable summary line for the manifest and the test report. */
    fun describe(place: PlaceParameters): String = String.format(
        Locale.ROOT,
        "place=%s category=%s radius=%.2f ceiling=%.2f floor=%s fog=%.3f furniture=%d",
        place.id,
        place.category.key,
        place.radiusMeters,
        place.ceilingMeters,
        place.floorKind.key,
        place.fogDensity,
        place.furnitureCount
    )
}
