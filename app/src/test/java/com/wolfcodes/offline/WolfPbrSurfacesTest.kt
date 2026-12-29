package com.wolfcodes.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * R-21.5: each surface wears the material that belongs to it.
 *
 * A wall of clay plaster, a floor of dry mud and a door of weathered planks - not one texture
 * stretched over the whole room, which is what a single material would give.
 */
class WolfPbrSurfacesTest {

    @Test
    fun `the floor and the door wear their own materials`() {
        assertEquals(
            WolfPbrSurfaces.FLOOR,
            WolfPbrSurfaces.materialFor("own:${WolfPbrSurfaces.FLOOR_GROUP}", roomSurface = false)
        )
        assertEquals(
            WolfPbrSurfaces.DOOR,
            WolfPbrSurfaces.materialFor("own:door-leaf", roomSurface = false)
        )
    }

    @Test
    fun `a room surface wears the clay plaster`() {
        assertEquals(
            WolfPbrSurfaces.WALL,
            WolfPbrSurfaces.materialFor("0.02,0.02,0.02|0.8|0.0|2", roomSurface = true)
        )
    }

    @Test
    fun `a prop is left with its own colour`() {
        assertNull(WolfPbrSurfaces.materialFor("0.03,0.02,0.01|0.95|0.0|0", roomSurface = false))
    }

    @Test
    fun `every material names its three maps`() {
        listOf(WolfPbrSurfaces.WALL, WolfPbrSurfaces.FLOOR, WolfPbrSurfaces.DOOR).forEach { material ->
            val maps = WolfPbrSurfaces.maps(material)
            assertEquals(3, maps.size)
            assertEquals("materials/pbr/$material/${material}_diff_1k.jpg", maps[0])
            assertEquals("materials/pbr/$material/${material}_rough_1k.jpg", maps[1])
            assertEquals("materials/pbr/$material/${material}_ao_1k.jpg", maps[2])
        }
    }
}
