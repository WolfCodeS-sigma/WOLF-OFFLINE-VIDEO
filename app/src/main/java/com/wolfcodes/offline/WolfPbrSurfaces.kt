package com.wolfcodes.offline

/**
 * Which Poly Haven material dresses which surface (R-21.5).
 *
 * The room is one merged mesh per colour, so the surface is decided by the group a box lands in.
 * Keeping that mapping here, as plain strings, is what makes it checkable in a JVM test: the
 * renderer only asks "what texture does this group wear", and the answer is data.
 */
internal object WolfPbrSurfaces {

    /** The walls and the ceiling: clay plaster, which is what an Egyptian back-alley house is. */
    const val WALL = "clay_plaster"

    /** The floor: dry mud, not a polished board. */
    const val FLOOR = "brown_mud_dry"

    /** The door leaf: weathered planks. */
    const val DOOR = "brown_planks_09"

    /** The group key the floor is built under, so it can wear its own texture. */
    const val FLOOR_GROUP = "floor"

    /** The asset folder a texture comes from, or null when the group wears no texture. */
    fun materialFor(groupKey: String, roomSurface: Boolean): String? = when {
        groupKey == "own:$FLOOR_GROUP" -> FLOOR
        groupKey == "own:door-leaf" -> DOOR
        roomSurface -> WALL
        else -> null
    }

    /** The three maps of one material, as asset paths. */
    fun maps(material: String): List<String> = listOf("diff", "rough", "ao").map { map ->
        "materials/pbr/$material/${material}_${map}_1k.jpg"
    }
}
