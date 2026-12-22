package com.wolfcodes.offline

import com.google.android.filament.Engine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The backend contract (9.9 + 9.12): a phone asks for hardware, an emulator does not, and the
 * emulator is recognised from the device strings rather than from a build flag.
 */
class WolfFilamentBackendTest {

    @Test
    fun recognisesTheEmulator() {
        assertTrue(
            WolfFilamentBackend.isEmulator(
                "google/sdk_gphone64_x86_64/emulator64_x86_64_arm64:12/SE1A.220826.008/10564458:userdebug/dev-keys",
                "ranchu",
                "sdk_gphone64_x86_64",
                "sdk_gphone64_x86_64"
            )
        )
    }

    @Test
    fun doesNotMistakeAPhoneForAnEmulator() {
        assertFalse(
            WolfFilamentBackend.isEmulator(
                "Realme/RMX2001L1/Realme7:11/RKQ1.200903.002/1616399095:user/release-keys",
                "qcom",
                "RMX2001",
                "RMX2001L1"
            )
        )
    }

    @Test
    fun aPhoneAsksForHardwareFirst() {
        val order = WolfFilamentBackend.candidates(emulator = false)
        assertEquals(Engine.Backend.VULKAN, order.first())
        assertTrue(order.contains(Engine.Backend.OPENGL))
    }

    @Test
    fun anEmulatorNeverAsksForVulkan() {
        val order = WolfFilamentBackend.candidates(emulator = true)
        assertEquals(listOf(Engine.Backend.DEFAULT), order)
        assertFalse(order.contains(Engine.Backend.VULKAN))
    }
}
