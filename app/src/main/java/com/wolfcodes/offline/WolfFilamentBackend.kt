package com.wolfcodes.offline

import android.os.Build
import android.util.Log
import com.google.android.filament.Engine

/**
 * Which Filament backend the shot runs on (items 9.9 and 9.12).
 *
 * On a phone the film must run on the hardware GPU. Filament's default backend is not something
 * to leave to chance: the engine has to ask for Vulkan, fall back to OpenGL ES, and say in the log
 * which one actually served the frame. On the emulator the same request is wrong - Vulkan was
 * tried there and its device was created and torn down inside the same second, then the process
 * crashed - so the emulator keeps the engine's own default, which is the software GL stack that
 * renders in CI.
 *
 * The detection and the order of attempts are plain functions so they can be tested on the JVM
 * without an emulator or a phone.
 */
internal object WolfFilamentBackend {

    private const val TAG = "WolfFilamentBackend"

    /** The emulator's own markers: the AVD's hardware names and the SDK fingerprints. */
    private val EMULATOR_MARKERS = listOf(
        "goldfish", "ranchu", "emulator", "sdk_gphone", "vbox", "android sdk built for"
    )

    /** True when the device is an emulator rather than a phone. */
    fun isEmulator(
        fingerprint: String,
        hardware: String,
        model: String,
        product: String
    ): Boolean {
        val haystack = "$fingerprint|$hardware|$model|$product".lowercase()
        return EMULATOR_MARKERS.any { haystack.contains(it) }
    }

    /**
     * The backends to try, in order.
     *
     * A phone gets Vulkan first, then OpenGL ES. An emulator gets the engine's default only,
     * because asking for Vulkan there is what crashed the process.
     */
    fun candidates(emulator: Boolean): List<Engine.Backend> =
        if (emulator) {
            listOf(Engine.Backend.DEFAULT)
        } else {
            listOf(Engine.Backend.VULKAN, Engine.Backend.OPENGL)
        }

    /**
     * Builds the engine on the first backend that answers, and returns it with the backend's
     * name for the log and the report.
     */
    fun create(): Pair<Engine, String> {
        val emulator = isEmulator(
            Build.FINGERPRINT.orEmpty(),
            Build.HARDWARE.orEmpty(),
            Build.MODEL.orEmpty(),
            Build.PRODUCT.orEmpty()
        )
        val order = candidates(emulator)
        var lastError: Throwable? = null
        for (backend in order) {
            try {
                val engine = if (backend == Engine.Backend.DEFAULT) {
                    Engine.create()
                } else {
                    Engine.Builder().backend(backend).build()
                }
                val served = if (backend == Engine.Backend.DEFAULT) "DEFAULT" else backend.name
                Log.i(
                    TAG,
                    "stage: filament backend $served (emulator=$emulator, order=${order.joinToString { it.name }})"
                )
                return engine to served
            } catch (error: Throwable) {
                lastError = error
                Log.w(TAG, "stage: filament backend ${backend.name} failed: ${error.message}")
            }
        }
        throw IllegalStateException(
            "لم ينجح أي backend لفلمنت على هذا الجهاز: " + (lastError?.message ?: "بلا سبب"),
            lastError
        )
    }
}
